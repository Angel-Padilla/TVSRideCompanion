package dev.tvsopen.transport

import dev.tvsopen.protocol.FrameCodec
import dev.tvsopen.protocol.VehicleModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/**
 * A manual clock and run queue standing in for the service's coroutine scope.
 *
 * Models what the controller relies on from `scope.launch` on a pool:
 *  - a launched task does not run inside the call that launched it; it runs at
 *    the next [runCurrent] (the caller's assignment of the returned handle has
 *    happened by then, as it practically always has on Dispatchers.IO);
 *  - `delay` is measured from when the task starts;
 *  - cancelling before start means it never runs; cancelling during a delay
 *    skips the rest; cancelling while running does not stop non-suspending code;
 *  - [cancelAll] is `scope.cancel()`, which spares non-cancellable work.
 */
internal class FakeLinkScheduler : LinkScheduler {
    var now = 0L
        private set

    inner class FakeTask(val nonCancellable: Boolean) : LinkTask {
        var cancelled = false
        var done = false
        override val isActive: Boolean get() = !cancelled && !done
        override fun cancel() { cancelled = true }
    }

    private class Timer(val at: Long, val seq: Long, val run: () -> Unit)

    private val ready = ArrayDeque<() -> Unit>()
    private val timers = mutableListOf<Timer>()
    private val tasks = mutableListOf<FakeTask>()
    private var seq = 0L

    /** Queue [block] to run at the next [runCurrent]. */
    fun post(block: () -> Unit) { ready.addLast(block) }

    /** A long-lived task, such as the per-link collectors: active until cancelled. */
    fun openTask(): FakeTask = FakeTask(false).also { tasks += it }

    override fun launch(nonCancellable: Boolean, block: suspend () -> Unit): LinkTask {
        val t = FakeTask(nonCancellable).also { tasks += it }
        post {
            if (t.cancelled) {
                t.done = true
            } else {
                block.startCoroutine(Continuation(EmptyCoroutineContext) { r ->
                    t.done = true
                    r.getOrThrow()
                })
            }
        }
        return t
    }

    override fun launchDelayed(delayMs: Long, onStart: (LinkTask) -> Unit, block: () -> Unit): LinkTask {
        val t = FakeTask(false).also { tasks += it }
        post {
            if (t.cancelled) return@post
            onStart(t)
            timers += Timer(now + delayMs, seq++) {
                if (!t.cancelled) {
                    block()
                    t.done = true
                }
            }
        }
        return t
    }

    /** Run everything queued, including what that work queues. */
    fun runCurrent() {
        while (ready.isNotEmpty()) ready.removeFirst()()
    }

    /** Move the clock forward by [ms], firing due timers in order. */
    fun advanceBy(ms: Long) {
        val target = now + ms
        runCurrent()
        while (true) {
            val next = timers.filter { it.at <= target }
                .minWithOrNull(compareBy<Timer>({ it.at }, { it.seq })) ?: break
            timers.remove(next)
            now = next.at
            next.run()
            runCurrent()
        }
        now = target
    }

    /** Move the clock to [at] (absolute ms since the test started). */
    fun advanceTo(at: Long) = advanceBy(at - now)

    /** Delays of timers still pending, as absolute due times. */
    fun pendingTimerDueTimes(): List<Long> = timers.map { it.at }.sorted()

    /** `scope.cancel()`: everything but non-cancellable work. */
    fun cancelAll() {
        tasks.filter { !it.nonCancellable }.forEach { it.cancel() }
    }
}

/**
 * A cluster link with [ScooterBleService]'s connect/disconnect contract and
 * none of its Bluetooth. The test drives the GATT side with [gattConnected],
 * [drop] and [connectTimeout].
 */
internal class FakeClusterTransport : ClusterTransport {
    private val _state = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val state: StateFlow<ConnectionState> = _state
    override val frames: SharedFlow<BleFrame> = MutableSharedFlow(extraBufferCapacity = 16)
    override var hasAdapter = true
    override var codec: FrameCodec = FrameCodec.Plain

    /** Next connects return false without touching the state (no adapter, bad address). */
    var refuseConnect = false
    var throwOnConnect: SecurityException? = null

    val connects = mutableListOf<String>()
    var disconnects = 0
    val written = mutableListOf<ByteArray>()

    private val listeners = mutableListOf<() -> Unit>()
    fun onStateChange(listener: () -> Unit) { listeners += listener }

    private fun set(s: ConnectionState) {
        _state.value = s
        listeners.toList().forEach { it() }
    }

    override fun connect(address: String): Boolean {
        connects += address
        throwOnConnect?.let { throw it }
        // ScooterBleService refuses while a client is CONNECTING or CONNECTED.
        val accepted = _state.value == ConnectionState.DISCONNECTED && !refuseConnect
        if (accepted) set(ConnectionState.CONNECTING)
        return accepted
    }

    override suspend fun disconnect() {
        disconnects++
        set(ConnectionState.DISCONNECTED)
    }

    override suspend fun write(bytes: ByteArray): Boolean {
        written += bytes
        return _state.value == ConnectionState.CONNECTED
    }

    fun gattConnected() = set(ConnectionState.CONNECTED)
    /** The cluster went away: binder STATE_DISCONNECTED. */
    fun drop() = set(ConnectionState.DISCONNECTED)
    /** ScooterBleService's 15 s connect watchdog fired. */
    fun connectTimeout() = set(ConnectionState.DISCONNECTED)
}

/**
 * Records every host effect and log line, in order, into one timeline.
 *
 * Its link sessions model the state collector as a StateFlow collector on a
 * pool: started asynchronously, receiving the current value first, conflated
 * (only the latest value is seen when it runs) and distinct.
 */
internal class FakeLinkHost(
    private val scheduler: FakeLinkScheduler,
) : LinkHost, LinkLog {
    val events = mutableListOf<String>()
    private var published = ConnectionState.DISCONNECTED
    var sessionsPrepared = 0
        private set

    /** Log lines only, as `I: text`. */
    fun logs(): List<String> = events.filter { it.length > 2 && it[1] == ':' && it[0] in "DIWE" }

    /** Publishes only, as `STATE address`. */
    fun publishes(): List<String> = events.filter { it.startsWith("publish ") }.map { it.removePrefix("publish ") }

    fun clear() {
        events.clear()
        timedLogs.clear()
    }

    /** Log lines stamped with the fake clock, as `5000 I: text`. */
    val timedLogs = mutableListOf<String>()

    private fun log(line: String) {
        events += line
        timedLogs += "${scheduler.now} $line"
    }

    override fun d(msg: String) = log("D: $msg")
    override fun i(msg: String) = log("I: $msg")
    override fun w(msg: String) = log("W: $msg")
    override fun e(msg: String) = log("E: $msg")

    override fun enterForeground() { events += "enterForeground" }
    override fun rememberConnection(address: String, model: VehicleModel) {
        events += "remember $address ${model.name}"
    }
    override fun publish(state: ConnectionState, model: VehicleModel, address: String?) {
        published = state
        events += "publish $state $address"
    }
    override fun publishedState(): ConnectionState = published
    override fun notify(text: String) { events += "notify $text" }
    override fun stopBridgeLoops() { events += "stopBridgeLoops" }
    override fun releaseWakeLock() { events += "releaseWakeLock" }
    override fun recordParked() { events += "recordParked" }
    override fun forgetDriver() { events += "forgetDriver" }
    override fun forgetBridge() { events += "forgetBridge" }

    override fun prepareLink(transport: ClusterTransport, model: VehicleModel): LinkSession {
        val n = ++sessionsPrepared
        events += "prepareLink#$n ${model.name}"
        val fake = transport as FakeClusterTransport
        return object : LinkSession {
            override fun start(onState: suspend (ConnectionState) -> Unit): LinkTask {
                events += "startLink#$n"
                val task = scheduler.openTask()
                var last: ConnectionState? = null
                var pending = false
                val deliver = {
                    pending = false
                    if (!task.cancelled) {
                        val v = fake.state.value
                        if (v != last) {
                            last = v
                            // The fake effects never suspend, so this completes here.
                            suspend { onState(v) }.startCoroutine(
                                Continuation(EmptyCoroutineContext) { it.getOrThrow() },
                            )
                        }
                    }
                }
                pending = true
                scheduler.post(deliver)
                fake.onStateChange {
                    if (!task.cancelled && !pending) {
                        pending = true
                        scheduler.post(deliver)
                    }
                }
                return task
            }

            override suspend fun onConnected() { events += "link#$n connected" }
            override fun onDisconnected() { events += "link#$n disconnected" }
        }
    }
}
