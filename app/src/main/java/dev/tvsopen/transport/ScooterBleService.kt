// BLE transport.
//
// Model-agnostic: it knows about GATT and framing, not about what any
// particular cluster's frames mean. Per-model meaning lives behind
// ProtocolDriver.

package dev.tvsopen.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.tvsopen.log.Log
import dev.tvsopen.protocol.FrameCodec
import dev.tvsopen.protocol.FrameWriter
import dev.tvsopen.protocol.Gatt
import dev.tvsopen.protocol.GattConfig
import dev.tvsopen.session.GattStage
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.UUID

enum class ConnectionState { DISCONNECTED, CONNECTING, CONNECTED }

/**
 * Human-readable label. The enum's own `name` renders as "DISCONNECTED", which
 * is shouting in a status pill.
 */
val ConnectionState.label: String
    get() = when (this) {
        ConnectionState.DISCONNECTED -> "Disconnected"
        ConnectionState.CONNECTING -> "Connecting"
        ConnectionState.CONNECTED -> "Connected"
    }

/**
 * One frame on the link. [atMillis] is wall-clock time for logs and display;
 * [atElapsedNanos] is `SystemClock.elapsedRealtimeNanos()` taken as the
 * notification arrived, before decoding, which is what trip recording aligns
 * with video. The wall clock can jump; the monotonic clock cannot.
 */
data class BleFrame(
    val direction: Direction,
    val bytes: ByteArray,
    val atMillis: Long,
    val atElapsedNanos: Long,
) {
    enum class Direction { INBOUND, OUTBOUND }
    override fun equals(other: Any?) =
        this === other || (other is BleFrame && direction == other.direction &&
            bytes.contentEquals(other.bytes) && atMillis == other.atMillis &&
            atElapsedNanos == other.atElapsedNanos)
    override fun hashCode() =
        (((direction.ordinal * 31 + bytes.contentHashCode()) * 31 + atMillis.hashCode()) * 31 +
            atElapsedNanos.hashCode())
}

/**
 * One GATT link to one cluster.
 *
 * ## Why the write mutex
 *
 * Android's BLE stack is not thread-safe. With a navigation broadcast, a
 * keepalive ping and button events all in flight, concurrent
 * `writeCharacteristic` calls produce status-133 disconnects. Every write here
 * goes through a [Mutex], serialising them into a FIFO queue.
 *
 * ## Why write-without-response
 *
 * Upstream sets `getCharacteristicsWriteType() == 2`
 * (`WRITE_TYPE_NO_RESPONSE`) and requests a 512-byte MTU on every petrol
 * model, so a full frame fits in one packet and no flow control is needed.
 */
class ScooterBleService(private val context: Context) : ClusterTransport {

    private val _state = MutableStateFlow(ConnectionState.DISCONNECTED)
    override val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _frames = MutableSharedFlow<BleFrame>(replay = 0, extraBufferCapacity = 256)
    override val frames: SharedFlow<BleFrame> = _frames.asSharedFlow()

    private val _stageEvents = MutableSharedFlow<TransportStageEvent>(replay = 1, extraBufferCapacity = 16).apply {
        tryEmit(TransportStageEvent(GattStage.DISCONNECTED))
    }
    override val stageEvents: SharedFlow<TransportStageEvent> = _stageEvents.asSharedFlow()

    @Volatile
    private var cccdFailure: String? = null

    @Volatile
    private var pendingWriteAck: CompletableDeferred<Int>? = null

    /**
     * The connected model's on-air transform. Applied here and nowhere else:
     * [write] encodes what it sends and the notify callbacks decode what
     * arrives, so [frames], the drivers and the log only ever see plain frames.
     */
    @Volatile
    override var codec: FrameCodec = FrameCodec.Plain

    private val writeLock = Mutex()
    // Written on the binder thread by the GATT callback and read on a coroutine
    // by connect/write, so the visibility guarantee is not optional: without it
    // a reconnect can read a stale non-null and refuse, which is exactly the
    // failure this class had.
    @Volatile
    private var gatt: BluetoothGatt? = null
    @Volatile
    private var writeChar: BluetoothGattCharacteristic? = null

    // True from service-ready until the CCCD writes finish. The first app
    // write (the rider-name greeting) used to go out while the descriptor
    // write was still pending; the stack answered busy and the frame was lost.
    // Writes wait for this the same way they wait for writeChar.
    @Volatile
    private var subscribing = false

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Set once per connection, so the MTU callback and the fallback timer
     * cannot both start discovery. */
    @Volatile
    private var discoveryStarted = false
    private var discoveryAttempts = 0

    /**
     * Fallback discovery timer, named so it can be cancelled by identity.
     * (The previous blanket `removeCallbacksAndMessages(null)` also wiped
     * unrelated pending work on this handler.)
     */
    private val discoveryFallback: Runnable = Runnable {
        gatt?.let { startDiscovery(it) }
    }

    /**
     * Connect watchdog: if the stack never answers `connectGatt`, the link
     * would sit in CONNECTING forever and the reconnect loop with it.
     */
    private val connectTimeout: Runnable = Runnable {
        val g = gatt
        if (g != null && _state.value == ConnectionState.CONNECTING) {
            Log.w(TAG, "GATT connect timed out; closing client")
            failLink(g)
        }
    }

    /**
     * Whether the current link outage has already been reported.
     *
     * Guarded by [writeLock] rather than volatile: every read and write happens
     * inside `write`, so the lock is already held and a separate field would
     * only invite a second synchronisation scheme to drift out of step.
     */
    private var dropWarned = false

    val bluetoothManager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter
    override val hasAdapter: Boolean get() = adapter != null

    // ---- lifecycle ----

    override fun connect(address: String): Boolean = connect(address, GattConfig.DEFAULT)

    @SuppressLint("MissingPermission")
    fun connect(address: String, config: GattConfig): Boolean {
        if (gatt != null) {
            if (_state.value == ConnectionState.CONNECTED ||
                _state.value == ConnectionState.CONNECTING
            ) {
                return false
            }
            // A dropped link can leave a GATT client behind. The old code
            // refused every later connect while it was held, so the UI showed
            // Connected but writes went nowhere and the user had to reconnect
            // manually. Close the stale client and carry on.
            Log.w(TAG, "closing stale GATT client before reconnect")
            gatt?.let { closeGatt(it) }
        }
        val a = adapter ?: return false
        val device: BluetoothDevice = try {
            a.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "bad address $address: ${e.message}")
            return false
        }
        _state.value = ConnectionState.CONNECTING
        emitStage(GattStage.CONNECTING)
        discoveryAttempts = 0

        try {
            gatt = device.connectGatt(context, config.autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            // Without this the transport stayed CONNECTING with a stale client
            // and refused every later connect even after permission was granted.
            Log.e(TAG, "connectGatt refused: ${e.message}")
            gatt = null
            writeChar = null
            subscribing = false
            discoveryStarted = false
            emitStage(GattStage.DISCONNECTED, "Bluetooth permission refused")
            _state.value = ConnectionState.DISCONNECTED
            return false
        }
        if (gatt == null) {
            // connectGatt returned null (stack refused silently). Treating
            // this as started left the transport in CONNECTING forever.
            Log.w(TAG, "connectGatt returned null; treating as failure")
            writeChar = null
            subscribing = false
            discoveryStarted = false
            emitStage(GattStage.DISCONNECTED, "GATT client unavailable")
            _state.value = ConnectionState.DISCONNECTED
            return false
        }
        mainHandler.postDelayed(connectTimeout, CONNECT_TIMEOUT_MS)
        return true
    }

    @SuppressLint("MissingPermission")
    override suspend fun disconnect() {
        // Suspend rather than plain fun: withLock is a suspend function, and a
        // non-suspend caller could not use it. Waiting here also guarantees no
        // write is in flight when the GATT client is closed.
        writeLock.withLock {
            gatt?.let { closeGatt(it) }
            writeChar = null
            subscribing = false
        }
        emitStage(GattStage.DISCONNECTED)
        _state.value = ConnectionState.DISCONNECTED
    }

    /**
     * Close a GATT client and drop our reference to it.
     *
     * `close()` is what releases the client registration; without it the client
     * leaks and stays in `gatt`. That matters because `connect()` treats a
     * non-null `gatt` as "already connected" and refuses — so a single dropped
     * link left the app unable to reconnect for the life of the process, and
     * the only recovery was force-stopping it. Observed on hardware: the cluster
     * dropped with status 8 after ~2 minutes, and every later Connect was
     * refused with "link already active".
     *
     * Called from the binder callback as well as from [disconnect], so the
     * identity check matters — a stale callback must not clear a newer client.
     */
    @SuppressLint("MissingPermission")
    private fun closeGatt(g: BluetoothGatt) {
        if (gatt !== g) {
            // A late callback from a previous client must not clear the new
            // link's write characteristic or cancel its discovery fallback —
            // that leaves a link that says CONNECTED but can never work.
            runCatching { g.close() }
                .onFailure { Log.w(TAG, "gatt close: ${it.message}") }
            return
        }
        writeChar = null
        subscribing = false
        pendingWriteAck?.complete(BluetoothGatt.GATT_FAILURE)
        pendingWriteAck = null
        mainHandler.removeCallbacksAndMessages(null)
        gatt = null
        discoveryStarted = false
        discoveryAttempts = 0
        runCatching { g.close() }
            .onFailure { Log.w(TAG, "gatt close: ${it.message}") }
    }

    /**
     * Close [g] and then publish DISCONNECTED, in that order: the shared ending
     * of every path that gives up on a link. The binder's own
     * `STATE_DISCONNECTED` branch publishes first and closes second, and so
     * does not use this.
     */
    private fun failLink(g: BluetoothGatt) {
        closeGatt(g)
        emitStage(GattStage.DISCONNECTED)
        _state.value = ConnectionState.DISCONNECTED
    }

    private fun emitStage(stage: GattStage, detail: String? = null) {
        _stageEvents.tryEmit(TransportStageEvent(stage, detail))
    }

    /** Service discovery or the notification subscription is still running. */
    private fun settingUp() = writeChar == null || subscribing

    /** [settingUp] on a link that is still up, so waiting for it can pay off. */
    private fun setupPending() = settingUp() && gatt != null && _state.value == ConnectionState.CONNECTED

    /**
     * Enqueue a write. Never throws; BLE failures are reported through
     * [ConnectionState] and the log, because a dropped frame is recoverable
     * and an exception in a caller coroutine is not.
     */
    override suspend fun write(bytes: ByteArray): Boolean = writeLock.withLock {
        if (!codec.supportsWrites) return@withLock false
        // CONNECTED is published at GATT connect, but writeChar is only set
        // after MTU + service discovery. Frames sent from the CONNECTED branch
        // — the rider-name greeting, the first keepalive, the first nav step —
        // were dropped as "no write characteristic" and never retried. Wait
        // briefly for setup; other writers queue on this lock anyway. Setup
        // includes the CCCD writes: a write sent while one is pending is
        // answered busy. If the subscription has not finished by the
        // deadline, the write is attempted anyway.
        if (_state.value == ConnectionState.CONNECTED && settingUp()) {
            val deadline = SystemClock.elapsedRealtime() + WRITE_READY_WAIT_MS
            while (setupPending() && SystemClock.elapsedRealtime() < deadline) {
                delay(50)
            }
        }
        val g = gatt
        val ch = writeChar
        if (g == null || ch == null || _state.value != ConnectionState.CONNECTED) {
            // Log the *first* drop of an outage, not every attempt.
            //
            // The keepalive pings every 2 s for the whole session, so with the
            // link down this line fired 30 times a minute, forever. It drowned
            // the log: a 13-hour capture was mostly one repeated message, and the
            // frames that actually explain a fault became the hard part to find.
            // The per-frame dedup in `Log.frame` cannot help here because these
            // writes never reach it — they are dropped before any frame is built.
            //
            // Reset on the first successful write, so each outage is reported
            // exactly once and a reconnect is not silent.
            if (!dropWarned) {
                dropWarned = true
                val why = when {
                    g == null -> "no gatt"
                    ch == null -> "no write characteristic"
                    else -> "state is ${_state.value}"
                }
                Log.w(TAG, "link not ready, dropping writes ($why)")
            }
            return@withLock false
        }
        // Explicit <Boolean>: the lambda's last expression is a conditional on
        // `cont.resume(...)` which returns Unit, so inference would pick the
        // wrong T and `ok` would be typed as the continuation result itself.
        // The timeout matters: a write whose stack call never returns would
        // otherwise hold writeLock forever, wedging every later writer
        // (keepalive, nav, rider name) with no disconnect ever published.
        // Observed on the simulator link at 21:57: pings simply stopped.
        val wire = codec.toWire(bytes) ?: return@withLock false
        val ok = withTimeoutOrNull(WRITE_TIMEOUT_MS) {
            // A write without response returns "busy" while the stack still
            // holds the previous one. That result used to be the frame's end:
            // nothing retried it, and the drop warning had usually been spent
            // already, so a frame written right after another (the second of
            // two alerts, the tail of a multi-frame update) vanished without a
            // trace. Seen against the ntorq-console simulator, 2026-12-15: a
            // message-count frame written 1 ms after the previous one never
            // arrived. Retry briefly instead; bytes and order are unchanged.
            var outcome = attemptWrite(g, ch, wire)
            var retries = 0
            while (outcome == WriteOutcome.BUSY && retries < WRITE_BUSY_RETRIES) {
                delay(WRITE_BUSY_BACKOFF_MS)
                retries++
                outcome = attemptWrite(g, ch, wire)
            }
            if (retries > 0) {
                Log.d(TAG, "stack busy; " + if (outcome == WriteOutcome.SENT) {
                    "write sent after $retries retries"
                } else {
                    "write dropped after $retries retries"
                })
            }
            outcome == WriteOutcome.SENT
        }
        if (ok == null) {
            // Timed out: the stack never answered. Fail the link loudly so
            // reconnect logic (not a wedged lock) owns recovery.
            Log.e(TAG, "write timed out after ${WRITE_TIMEOUT_MS}ms; closing link")
            failLink(g)
            return@withLock false
        }
        if (ok) {
            // Re-arm the outage warning: the link came back, so the next drop is
            // news again rather than a continuation of the one already reported.
            dropWarned = false
            emit(
                BleFrame(
                    BleFrame.Direction.OUTBOUND,
                    bytes,
                    System.currentTimeMillis(),
                    SystemClock.elapsedRealtimeNanos(),
                ),
            )
        }
        ok
    }

    private enum class WriteOutcome { SENT, BUSY, FAILED }

    /**
     * One `writeCharacteristic` call.
     *
     * Ntorq / Jupiter characteristics support `PROPERTY_WRITE_NO_RESPONSE`
     * (`0x4`); Ronin U368 exposes `PROPERTY_WRITE` only (`props=0x8`) and
     * requires `WRITE_TYPE_DEFAULT` (ATT Write Request `0x12`), awaiting
     * [BluetoothGattCallback.onCharacteristicWrite] before releasing [writeLock].
     */
    private suspend fun attemptWrite(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        wire: ByteArray,
    ): WriteOutcome {
        if (!prefersWriteWithResponse(ch)) {
            return submitWrite(g, ch, wire, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
        }
        val ack = CompletableDeferred<Int>()
        pendingWriteAck = ack
        return try {
            when (val submitted = submitWrite(g, ch, wire, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)) {
                WriteOutcome.SENT -> awaitWriteAck(ack)
                else -> submitted
            }
        } finally {
            if (pendingWriteAck === ack) pendingWriteAck = null
        }
    }

    private suspend fun awaitWriteAck(ack: CompletableDeferred<Int>): WriteOutcome {
        val status = ack.await()
        return if (status == BluetoothGatt.GATT_SUCCESS) {
            WriteOutcome.SENT
        } else {
            Log.w(TAG, "characteristic write failed (status=$status)")
            WriteOutcome.FAILED
        }
    }

    private fun prefersWriteWithResponse(ch: BluetoothGattCharacteristic): Boolean {
        val props = ch.properties
        val canNoResponse = (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        val canWithResponse = (props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        return !canNoResponse && canWithResponse
    }

    private suspend fun submitWrite(
        g: BluetoothGatt,
        ch: BluetoothGattCharacteristic,
        wire: ByteArray,
        writeType: Int,
    ): WriteOutcome = suspendCancellableCoroutine<WriteOutcome> { cont ->
        val result = try {
            // The 3-argument overload exists only on API 33+. Calling it on
            // an older phone throws NoSuchMethodError and takes the writer
            // down, so the legacy path sets the value and type on the
            // characteristic first — that is the only form API 26-32 has.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                when (g.writeCharacteristic(ch, wire, writeType)) {
                    BluetoothGatt.GATT_SUCCESS -> WriteOutcome.SENT
                    BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY -> WriteOutcome.BUSY
                    else -> WriteOutcome.FAILED
                }
            } else {
                @Suppress("DEPRECATION")
                ch.value = wire
                @Suppress("DEPRECATION")
                ch.writeType = writeType
                // Before API 33 false is all there is, and busy is its usual
                // cause; a genuine failure just costs the bounded retries.
                @Suppress("DEPRECATION")
                if (g.writeCharacteristic(ch)) WriteOutcome.SENT else WriteOutcome.BUSY
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "write refused: ${e.message}")
            WriteOutcome.FAILED
        }
        // resumeWith, not resume: the `resume` extension on Continuation is
        // ambiguous against CancellableContinuation's member here, and the
        // inferred type leaks into `ok`.
        cont.resumeWith(Result.success(result))
    }

    private fun inbound(bytes: ByteArray, receivedNanos: Long) =
        BleFrame(BleFrame.Direction.INBOUND, bytes, System.currentTimeMillis(), receivedNanos)

    private fun emit(frame: BleFrame) {
        _frames.tryEmit(frame)
        // Bytes go in, hex comes out inside Log.frame, which also skips the
        // formatting cost entirely when capture is disabled.
        Log.frame(
            if (frame.direction == BleFrame.Direction.INBOUND) "IN " else "OUT",
            frame.bytes,
            frame.atMillis,
        )
    }

    private val gattCallback = object : BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            // Callbacks can arrive after close/reconnect. A late disconnect
            // from the previous client must not mark the new link disconnected.
            if (g !== gatt) {
                Log.d(TAG, "ignoring connection callback from a closed client")
                closeGatt(g)
                return
            }
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        Log.w(TAG, "GATT connect failed (status=$status)")
                        failLink(g)
                        return
                    }
                    Log.i(TAG, "GATT connected (status=$status)")
                    mainHandler.removeCallbacks(connectTimeout)
                    emitStage(GattStage.GATT_CONNECTED, "awaiting MTU / discovery")
                    _state.value = ConnectionState.CONNECTED
                    try {
                        // Discovery must NOT be issued while the MTU exchange is
                        // in flight: the stack answers it with BUSY and
                        // `onServicesDiscovered` is then never called, so the
                        // link sits "connected" with no write characteristic
                        // forever. This was invisible on the Ntorq and showed up
                        // on the first peripheral that took the MTU seriously.
                        if (g.requestMtu(Gatt.REQUESTED_MTU)) {
                            mainHandler.postDelayed(discoveryFallback, DISCOVERY_FALLBACK_MS)
                        } else {
                            startDiscovery(g)
                        }
                    } catch (e: SecurityException) {
                        // Permission revoked between connect and setup: fail
                        // the link loudly instead of sitting CONNECTED with
                        // no write characteristic forever.
                        Log.e(TAG, "post-connect setup refused: ${e.message}")
                        failLink(g)
                    }
                }

                BluetoothProfile.STATE_DISCONNECTED -> {
                    Log.w(TAG, "GATT disconnected (status=$status)")
                    emitStage(GattStage.DISCONNECTED)
                    _state.value = ConnectionState.DISCONNECTED
                    // Must release the client here, not just clear the
                    // characteristic: `connect()` bails out while `gatt` is
                    // non-null, so leaving a dead client in place made every
                    // subsequent reconnect a silent no-op. See [closeGatt].
                    closeGatt(g)
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) {
                Log.d(TAG, "ignoring service callback from a closed client")
                return
            }
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "service discovery failed (status=$status)")
                discoveryStarted = false
                retryDiscovery(g)
                return
            }
            val svc = try {
                resolveVerifiedService(g)
            } catch (e: SecurityException) {
                Log.e(TAG, "service resolution refused: ${e.message}")
                failLink(g)
                return
            }
            if (svc == null) {
                // Hard failure: discovery completed and the verified service
                // is not there. Fail the link instead of sitting CONNECTED
                // with no write characteristic forever.
                Log.w(TAG, "no verified SmartXonnect service on ${g.device.address}")
                val seen = g.services.orEmpty()
                    .take(MAX_REPORTED_SERVICES)
                    .joinToString(", ") { shortUuid(it.uuid) }
                    .ifEmpty { "none" }
                emitStage(
                    GattStage.SERVICE_MISSING,
                    "service 5456534D / chars 5352+5354 missing (found: $seen)",
                )
                failLink(g)
                return
            }
            val ch = svc.getCharacteristic(UUID.fromString(Gatt.WRITE))
            if (ch == null) {
                // Unreachable after resolveVerifiedService, but the compiler
                // needs the check and an explicit refusal beats a crash.
                Log.w(TAG, "write characteristic ${Gatt.WRITE} missing")
                emitStage(GattStage.SERVICE_MISSING, "write char 5352 missing")
                failLink(g)
                return
            }
            subscribing = true
            writeChar = ch
            emitStage(GattStage.SUBSCRIBING, "service ${shortUuid(svc.uuid)}")
            Log.i(
                TAG,
                "service ready (${svc.uuid}), write char props=0x${ch.properties.toString(16)}",
            )
            // Listen before the CCCD write: the cluster can emit the 0x9A/0xF2
            // challenge the instant the descriptor is written, and anything
            // subscribed after that loses it. setCharacteristicNotification
            // only arms the local callback; the descriptor write follows.
            try {
                enableNotifications(g, svc)
            } catch (e: SecurityException) {
                Log.e(TAG, "notification enable refused: ${e.message}")
                failLink(g)
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            // Stamped first: alignment measures receipt, not decode or dispatch.
            val receivedNanos = SystemClock.elapsedRealtimeNanos()
            if (g !== gatt) return
            emit(inbound(codec.fromWire(value), receivedNanos))
        }

        @Deprecated("Superseded by the ByteArray overload on API 33+")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val receivedNanos = SystemClock.elapsedRealtimeNanos()
            if (g !== gatt) return
            @Suppress("DEPRECATION")
            val v = characteristic.value ?: return
            emit(inbound(codec.fromWire(v), receivedNanos))
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            if (g !== gatt) {
                Log.d(TAG, "ignoring MTU callback from a closed client")
                return
            }
            Log.i(TAG, "MTU=$mtu status=$status")
            // The MTU exchange is done, so discovery is safe now. Calling this
            // here rather than from onConnectionStateChange is what makes
            // onServicesDiscovered actually fire.
            startDiscovery(g)
        }

        override fun onCharacteristicWrite(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (g !== gatt) return
            pendingWriteAck?.complete(status)
        }

        override fun onDescriptorWrite(
            g: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            if (g !== gatt) {
                Log.d(TAG, "ignoring descriptor write from a closed client")
                return
            }
            Log.d(TAG, "descriptor write status=$status")
            if (status != BluetoothGatt.GATT_SUCCESS) {
                Log.w(TAG, "CCCD descriptor write failed (status=$status)")
                cccdFailure = "CCCD write failed (GATT status=$status)"
            }
            // One CCCD write at a time: firing the next while one is pending
            // makes the stack refuse it, so the queue advances here.
            writeNextCccd(g)
        }
    }

    /** Pending CCCD writes, drained one per [onDescriptorWrite]. Guarded because
     * the callback arrives on a binder thread, not the caller's. */
    private val cccdQueue = ArrayDeque<BluetoothGattDescriptor>()
    private val cccdLock = Any()

    @SuppressLint("MissingPermission")
    private fun writeNextCccd(g: BluetoothGatt) {
        val next = synchronized(cccdLock) {
            if (cccdQueue.isNotEmpty()) cccdQueue.removeFirst() else null
        }
        if (next == null) {
            // Queue drained: notifications are on and app writes may start.
            subscribing = false
            val failure = cccdFailure
            if (failure != null) {
                emitStage(GattStage.SUBSCRIBE_FAILED, failure)
            } else {
                emitStage(GattStage.SUBSCRIBED, "notify 5354 active")
            }
            return
        }
        // The two writeDescriptor overloads differ in return type: the API-33 one
        // returns an Int status code, the deprecated one a Boolean. An
        // if/else mixing them infers `Comparable & Serializable`, so
        // normalise both to Boolean here.
        val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                g.writeDescriptor(next, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ==
                    BluetoothGatt.GATT_SUCCESS
            } catch (e: SecurityException) {
                Log.e(TAG, "CCCD write refused: ${e.message}")
                false
            }
        } else {
            @Suppress("DEPRECATION")
            next.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            try {
                @Suppress("DEPRECATION")
                g.writeDescriptor(next)
            } catch (e: SecurityException) {
                Log.e(TAG, "CCCD write refused: ${e.message}")
                false
            }
        }
        if (!ok) {
            Log.w(TAG, "CCCD write refused; continuing with the rest")
            cccdFailure = "CCCD write refused by BLE stack"
            writeNextCccd(g)
        }
    }

    @SuppressLint("MissingPermission")
    private fun discoverServices(g: BluetoothGatt): Boolean {
        val ok = try {
            g.discoverServices()
        } catch (e: SecurityException) {
            Log.e(TAG, "discoverServices refused: ${e.message}")
            return false
        }
        if (!ok) Log.w(TAG, "discoverServices refused")
        return ok
    }

    /**
     * Start service discovery exactly once per connection.
     *
     * Two callers race here on purpose: [onMtuChanged] in the normal case, and
     * the fallback timer posted at connect for stacks that never report an MTU.
     * A stale `g` from a previous connection is ignored so a reconnect can
     * never inherit its predecessor's attempt.
     */
    @SuppressLint("MissingPermission")
    private fun startDiscovery(g: BluetoothGatt) {
        if (g !== gatt || discoveryStarted) return
        discoveryStarted = true
        emitStage(GattStage.DISCOVERING_SERVICES)
        mainHandler.removeCallbacks(discoveryFallback)
        if (!discoverServices(g)) {
            discoveryStarted = false
            retryDiscovery(g)
        }
    }

    /**
     * Bounded discovery retry shared by the synchronous refusal and the
     * async failure callback. Exhaustion fails the link loudly: publishing
     * CONNECTED with no write characteristic would strand every writer.
     */
    private fun retryDiscovery(g: BluetoothGatt) {
        if (g !== gatt) return
        // discoverServices() can answer BUSY transiently; retry with back-off.
        if (discoveryAttempts++ < DISCOVERY_RETRIES) {
            mainHandler.postDelayed({ startDiscovery(g) }, 500L * discoveryAttempts)
        } else {
            Log.w(TAG, "service discovery gave up after $discoveryAttempts attempts; closing link")
            failLink(g)
        }
    }

    /**
     * Resolve the service that actually carries this protocol.
     *
     * The Scoot spec calls this the "verified-open gate", and the ordering
     * matters:
     *
     *  1. The exact service UUID with both characteristics is the primary path.
     *  2. If the service UUID is present but a characteristic is missing, that
     *     is a **hard failure** — not a fallback. A cluster advertising the
     *     service without the write characteristic cannot be driven, and
     *     silently picking another service would drive the wrong one.
     *  3. Only when the service UUID is absent entirely do we fall back to any
     *     GATT service exposing both characteristic UUIDs. The characteristics
     *     are the true protocol fingerprint: a variant cluster that moves the
     *     service UUID still resolves.
     *
     * Observed on the owner's Ntorq: the cluster advertises **no service UUID**
     * at all in its advertising payload, which is why scanning must be
     * name-based. Discovery is a different question and this is where it is
     * answered.
     */
    @SuppressLint("MissingPermission")
    private fun resolveVerifiedService(g: BluetoothGatt): android.bluetooth.BluetoothGattService? {
        val serviceUuid = UUID.fromString(Gatt.SERVICE)
        val writeUuid = UUID.fromString(Gatt.WRITE)
        val readUuid = UUID.fromString(Gatt.READ)

        val exact = g.getService(serviceUuid)
        if (exact != null) {
            val hasBoth = exact.getCharacteristic(writeUuid) != null &&
                exact.getCharacteristic(readUuid) != null
            if (hasBoth) return exact
            Log.e(
                TAG,
                "service $serviceUuid present but a characteristic is missing; " +
                    "refusing the link (hard failure, no fallback)",
            )
            return null
        }

        val byCharacteristics = g.services?.firstOrNull {
            it.getCharacteristic(writeUuid) != null && it.getCharacteristic(readUuid) != null
        }
        if (byCharacteristics == null) {
            Log.e(TAG, "no service exposes both $writeUuid and $readUuid")
        } else {
            Log.w(
                TAG,
                "service UUID $serviceUuid absent; resolved by characteristics on ${byCharacteristics.uuid}",
            )
        }
        return byCharacteristics
    }

    @SuppressLint("MissingPermission")
    private fun enableNotifications(g: BluetoothGatt, svc: android.bluetooth.BluetoothGattService) {
        cccdFailure = null
        val pending = ArrayList<BluetoothGattDescriptor>()
        // DEVICE_INFO is the CCCD descriptor UUID, not a characteristic;
        // getCharacteristic() could never find it. Subscribe the notify char.
        for (uuid in listOf(Gatt.READ)) {
            val ch = svc.getCharacteristic(UUID.fromString(uuid)) ?: continue
            g.setCharacteristicNotification(ch, true)
            val cccd = ch.getDescriptor(CCCD)
            // Parentheses are required: `and` is an infix *function*, not a bitwise
            // operator, so `props and FLAG != 0` does not parse as intended.
            val canNotify = (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
            if (cccd != null && canNotify) pending += cccd
            else Log.d(TAG, "no notifiable CCCD for $uuid")
        }
        if (pending.isEmpty()) {
            subscribing = false
            val props = svc.getCharacteristic(UUID.fromString(Gatt.READ))?.properties?.toString(HEX_RADIX) ?: "missing"
            emitStage(
                GattStage.SUBSCRIBE_FAILED,
                "notify char 5354 has no notifiable CCCD (props=0x$props)",
            )
            return
        }
        synchronized(cccdLock) {
            cccdQueue.clear()
            cccdQueue.addAll(pending)
        }
        writeNextCccd(g)
    }

    companion object {
        private const val TAG = "ScooterBle"

        /**
         * How long to wait for `onMtuChanged` before starting discovery anyway.
         *
         * Long enough for a slow peripheral to answer the MTU exchange, short
         * enough that a stack which never reports it does not stall the link.
         */
        private const val DISCOVERY_FALLBACK_MS = 2500L
        private const val DISCOVERY_RETRIES = 3

        /** How long a GATT connect may stay unanswered before it is a failure. */
        private const val CONNECT_TIMEOUT_MS = 15_000L

        /** Max wait for the write characteristic after a GATT connect. */
        private const val WRITE_READY_WAIT_MS = 2_000L

        /** A single GATT write may not hold the write lock longer than this. */
        private const val WRITE_TIMEOUT_MS = 3_000L

        /** Retries of a write the stack reported busy, [WRITE_BUSY_BACKOFF_MS] apart. */
        private const val WRITE_BUSY_RETRIES = 5
        private const val WRITE_BUSY_BACKOFF_MS = 15L

        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val MAX_REPORTED_SERVICES = 6
        private const val HEX_RADIX = 16
        private const val STANDARD_UUID_PREFIX = "0000"
        private const val STANDARD_UUID_SUFFIX = "-0000-1000-8000-00805f9b34fb"
        private const val SHORT_UUID_END = 8

        private fun shortUuid(uuid: UUID): String {
            val s = uuid.toString().lowercase()
            return if (s.startsWith(STANDARD_UUID_PREFIX) && s.endsWith(STANDARD_UUID_SUFFIX)) {
                s.substring(STANDARD_UUID_PREFIX.length, SHORT_UUID_END)
            } else {
                s.substring(0, SHORT_UUID_END)
            }
        }
    }
}
