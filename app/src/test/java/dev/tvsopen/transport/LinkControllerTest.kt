package dev.tvsopen.transport

import dev.tvsopen.protocol.VehicleModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Characterisation of the link state machine as it ran inside `RideService`.
 *
 * These pin what the code *does*, including the parts that look wrong (see the
 * tests named "pinned"): wire timing and reconnect behaviour are frozen while
 * the code moves, and a test that encoded the intended behaviour instead would
 * have hidden a change. Every log string here is the device log's.
 */
class LinkControllerTest {

    private val sched = FakeLinkScheduler()
    private val transport = FakeClusterTransport()
    private val host = FakeLinkHost(sched)
    private var transportsMade = 0
    private val link = LinkController({ transportsMade++; transport }, sched, host, host)

    private val race = VehicleModel.NTORQ_125_RACE
    private val a = "70:A8:00:00:00:01"
    private val b = "70:A8:00:00:00:02"

    /** Connect to [a] and let the link reach CONNECTED, then forget the events. */
    private fun connectedLink() {
        assertTrue(link.connect(a, race))
        sched.runCurrent()
        transport.gattConnected()
        sched.runCurrent()
        host.clear()
    }

    /** A connected link that has just dropped, with retry 1 pending. */
    private fun droppedLink() {
        connectedLink()
        transport.drop()
        sched.runCurrent()
    }

    // ---- connect ----

    @Test
    fun `connect runs its side effects in order then starts the GATT connect`() {
        assertTrue(link.connect(a, race))
        assertEquals(
            listOf(
                "stopBridgeLoops",
                "enterForeground",
                "prepareLink#1 NTORQ_125_RACE",
                "remember $a NTORQ_125_RACE",
                "publish CONNECTING $a",
                "I: connecting to Ntorq 125 Race at $a",
                "notify Connecting to Ntorq 125 Race…",
                "startLink#1",
            ),
            host.events,
        )
        assertEquals(listOf(a), transport.connects)
    }

    @Test
    fun `the state collector publishes CONNECTING then CONNECTED asynchronously`() {
        link.connect(a, race)
        host.clear()
        sched.runCurrent()
        assertEquals(listOf("publish CONNECTING $a", "D: state -> CONNECTING"), host.events)
        host.clear()
        transport.gattConnected()
        assertEquals("nothing until the collector runs", emptyList<String>(), host.events)
        sched.runCurrent()
        assertEquals(
            listOf("publish CONNECTED $a", "D: state -> CONNECTED", "link#1 connected"),
            host.events,
        )
    }

    @Test
    fun `the transport is created lazily once and reused`() {
        assertNull(link.transport)
        assertEquals(0, transportsMade)
        link.connect(a, race)
        assertSame(transport, link.transport)
        link.teardown()
        sched.runCurrent()
        link.connect(a, race)
        assertEquals(1, transportsMade)
    }

    @Test
    fun `a refused connect says why, publishes DISCONNECTED and schedules nothing`() {
        transport.refuseConnect = true
        assertFalse(link.connect(a, race))
        val reason = "address rejected, or a stale GATT client is still held"
        assertEquals(
            listOf(
                "W: connect not started: $reason",
                "notify Could not start connection ($reason)",
                "publish DISCONNECTED $a",
            ),
            host.events.takeLast(3),
        )
        sched.advanceBy(3_600_000)
        assertEquals(listOf(a), transport.connects)
        assertFalse(host.events.any { it.startsWith("startLink") })
    }

    @Test
    fun `no adapter is named as the reason`() {
        transport.refuseConnect = true
        transport.hasAdapter = false
        assertFalse(link.connect(a, race))
        assertTrue(host.events.contains("W: connect not started: no Bluetooth adapter"))
    }

    @Test
    fun `a SecurityException from connect is logged and treated as not started`() {
        transport.throwOnConnect = SecurityException("denied")
        assertFalse(link.connect(a, race))
        val i = host.events.indexOf("E: connect refused (permission?): denied")
        assertTrue(i >= 0)
        assertEquals(
            "W: connect not started: address rejected, or a stale GATT client is still held",
            host.events[i + 1],
        )
    }

    @Test
    fun `pinned - already connected is never the reason because CONNECTING was just published`() {
        connectedLink()
        host.publish(ConnectionState.CONNECTED, race, a) // the UI shows a live link
        transport.drop() // the transport is down, the collector has not run yet
        transport.refuseConnect = true
        host.clear()
        assertFalse(link.connect(b, race))
        assertTrue(
            host.events.any { it == "W: connect not started: address rejected, or a stale GATT client is still held" },
        )
    }

    // ---- unexpected drop and the backoff ----

    @Test
    fun `an unexpected drop schedules retry 1 of 10 in 5000 ms`() {
        connectedLink()
        transport.drop()
        sched.runCurrent()
        assertEquals(
            listOf(
                "publish DISCONNECTED $a",
                "D: state -> DISCONNECTED",
                "link#1 disconnected",
                "I: unexpected drop; reconnect 1/10 in 5000ms",
            ),
            host.events,
        )
        sched.advanceBy(4_999)
        assertEquals(listOf(a), transport.connects)
        sched.advanceBy(1)
        assertEquals(listOf(a, a), transport.connects)
    }

    /**
     * The device log after a drop, reproduced line for line.
     *
     * Retry 1 (t=5 s) finds the link DISCONNECTED and calls `connect`, which
     * starts a GATT connect and leaves the transport CONNECTING. Because it is
     * not CONNECTED when `connect` returns, the retry restores the counter and
     * re-arms at once: "unexpected drop; reconnect 2/10" is logged with no
     * second drop. Only then does the new link's collector run and log
     * "state -> CONNECTING". Retry 2 (t=15 s) finds the transport still
     * CONNECTING (the watchdog is 15 s, so it fires at t=20 s), and `connect`
     * takes the linkActive branch: same address and model, so "already
     * active; keeping it" and no GATT call. Still not CONNECTED, so it re-arms
     * again: "reconnect 3/10 in 20000ms".
     */
    @Test
    fun `pinned - the device log sequence after a drop`() {
        droppedLink()
        sched.advanceBy(5_000)
        sched.advanceBy(10_000)
        assertEquals(
            listOf(
                "0 D: state -> DISCONNECTED",
                "0 I: unexpected drop; reconnect 1/10 in 5000ms",
                "5000 I: connecting to Ntorq 125 Race at $a",
                "5000 I: unexpected drop; reconnect 2/10 in 10000ms",
                "5000 D: state -> CONNECTING",
                "15000 I: connection to requested cluster already active; keeping it",
                "15000 I: unexpected drop; reconnect 3/10 in 20000ms",
            ),
            host.timedLogs,
        )
        assertEquals("one real GATT attempt so far", listOf(a, a), transport.connects)
        assertEquals(listOf(35_000L), sched.pendingTimerDueTimes())
    }

    @Test
    fun `pinned - a link stuck CONNECTING retries on the full backoff then gives up`() {
        droppedLink()
        sched.advanceBy(1_000_000)
        val retries = host.timedLogs.filter { "unexpected drop" in it || "giving up" in it }
        assertEquals(
            listOf(
                "0 I: unexpected drop; reconnect 1/10 in 5000ms",
                "5000 I: unexpected drop; reconnect 2/10 in 10000ms",
                "15000 I: unexpected drop; reconnect 3/10 in 20000ms",
                "35000 I: unexpected drop; reconnect 4/10 in 40000ms",
                "75000 I: unexpected drop; reconnect 5/10 in 60000ms",
                "135000 I: unexpected drop; reconnect 6/10 in 60000ms",
                "195000 I: unexpected drop; reconnect 7/10 in 60000ms",
                "255000 I: unexpected drop; reconnect 8/10 in 60000ms",
                "315000 I: unexpected drop; reconnect 9/10 in 60000ms",
                "375000 I: unexpected drop; reconnect 10/10 in 60000ms",
                "435000 W: giving up after 10 reconnect attempts",
            ),
            retries,
        )
        assertEquals(
            "retries 2-10 only re-confirm the CONNECTING link",
            9,
            host.events.count { it == "I: connection to requested cluster already active; keeping it" },
        )
        assertEquals(listOf(a, a), transport.connects)
        assertEquals(emptyList<Long>(), sched.pendingTimerDueTimes())
    }

    @Test
    fun `a refused reconnect re-arms each time until ten attempts then gives up`() {
        droppedLink()
        transport.refuseConnect = true
        sched.advanceBy(1_000_000)
        val retryTimes = host.timedLogs.filter { "connecting to" in it }.map { it.substringBefore(' ').toLong() }
        assertEquals(
            listOf(5_000L, 15_000L, 35_000L, 75_000L, 135_000L, 195_000L, 255_000L, 315_000L, 375_000L, 435_000L),
            retryTimes,
        )
        assertEquals("435000 W: giving up after 10 reconnect attempts", host.timedLogs.last())
        assertEquals(11, transport.connects.size)
    }

    /**
     * A retry keeps its handle until it fires, so while one is waiting the
     * "already pending" guard holds: a DISCONNECTED from the 15 s connect
     * watchdog does not start a second, parallel retry chain. (Before
     * 2026-12-15 the retry cleared its handle as it started waiting, and the
     * watchdog started a second chain that shared the counter.)
     */
    @Test
    fun `a connect watchdog during a pending retry does not start a second retry chain`() {
        droppedLink()
        sched.advanceTo(15_000) // retry 1 at 5 s, retry 2 "keeping it" at 15 s, retry 3 due 35 s
        host.clear()
        sched.advanceTo(20_000)
        transport.connectTimeout() // 15 s after retry 1's GATT connect
        sched.runCurrent()
        assertEquals(
            listOf(
                "publish DISCONNECTED $a",
                "D: state -> DISCONNECTED",
                "link#2 disconnected",
            ),
            host.events,
        )
        host.clear()
        sched.advanceTo(35_000) // retry 3 runs on the original schedule
        assertTrue(host.events.contains("I: connecting to Ntorq 125 Race at $a"))
        assertEquals(listOf(a, a, a), transport.connects)
    }

    // ---- when the attempt counter resets ----

    @Test
    fun `pinned - the counter resets when the collector sees CONNECTED and a pending retry then no-ops`() {
        droppedLink()
        sched.advanceTo(5_000) // retry 1 connects; retry 2 pending for 15 s
        sched.advanceTo(6_000)
        transport.gattConnected() // GATT-level connect, before service discovery
        sched.runCurrent()
        host.clear()
        sched.advanceTo(15_000) // retry 2 fires, finds CONNECTED, does nothing
        assertEquals(emptyList<String>(), host.events)
        assertEquals(listOf(a, a), transport.connects)
        transport.drop()
        sched.runCurrent()
        assertEquals("I: unexpected drop; reconnect 1/10 in 5000ms", host.events.last())
    }

    /**
     * The counter resets at the GATT connect, so a cluster that accepts the
     * connect and then drops (say, before service discovery completes) counts
     * from 1 again. The drop does not start a second chain beside the retry
     * already waiting: that retry, scheduled before the connect, runs alone.
     */
    @Test
    fun `a connect that drops again does not run a second chain beside the waiting retry`() {
        droppedLink()
        sched.advanceTo(5_000) // retry 1; retry 2 due 15 s
        sched.advanceTo(6_000)
        transport.gattConnected()
        sched.runCurrent()
        sched.advanceTo(7_000)
        transport.drop()
        sched.runCurrent()
        sched.advanceTo(15_000)
        assertEquals(
            listOf(
                "15000 I: connecting to Ntorq 125 Race at $a",
                "15000 I: unexpected drop; reconnect 1/10 in 5000ms",
            ),
            host.timedLogs.filter { it.split(' ')[0].toLong() >= 7_000 && " I: " in it },
        )
        assertEquals(listOf(a, a, a), transport.connects)
    }

    @Test
    fun `a user connect to the same cluster while a retry is CONNECTING does not reset the counter`() {
        droppedLink()
        sched.advanceTo(5_000) // retry 1 connecting; 2/10 pending
        host.clear()
        assertTrue(link.connect(a, race))
        assertEquals(listOf("I: connection to requested cluster already active; keeping it"), host.events)
        sched.advanceTo(15_000)
        assertEquals("I: unexpected drop; reconnect 3/10 in 20000ms", host.events.last())
    }

    // ---- deliberate disconnect ----

    @Test
    fun `teardown runs its side effects in order and closes the transport`() {
        connectedLink()
        link.teardown()
        assertEquals(
            listOf(
                "recordParked",
                "stopBridgeLoops",
                "releaseWakeLock",
                "forgetDriver",
                "publish DISCONNECTED $a",
                "forgetBridge",
            ),
            host.events,
        )
        assertEquals(0, transport.disconnects)
        sched.runCurrent()
        assertEquals(1, transport.disconnects)
        assertEquals("the link's collector is gone, so no retry", 6, host.events.size)
    }

    @Test
    fun `teardown before any connect publishes the defaults and closes nothing`() {
        link.teardown()
        sched.runCurrent()
        assertTrue(host.events.contains("publish DISCONNECTED null"))
        assertEquals(0, transport.disconnects)
        assertEquals(0, transportsMade)
    }

    @Test
    fun `a disconnect during a pending retry does not reconnect once the service scope is cancelled`() {
        droppedLink()
        sched.advanceTo(1_000)
        link.teardown() // ACTION_DISCONNECT
        sched.cancelAll() // stopSelf -> onDestroy -> scope.cancel()
        sched.runCurrent()
        assertEquals("the close is non-cancellable", 1, transport.disconnects)
        host.clear()
        sched.advanceBy(3_600_000)
        assertEquals(emptyList<String>(), host.events)
        assertEquals(listOf(a), transport.connects)
    }

    @Test
    fun `teardown cancels a retry that is waiting`() {
        droppedLink()
        link.teardown()
        sched.runCurrent()
        host.clear()
        sched.advanceTo(60_000)
        assertEquals(listOf(a), transport.connects)
        assertFalse(host.events.any { "connecting to" in it })
    }

    // ---- connect while a link is up ----

    @Test
    fun `the same cluster while CONNECTING or CONNECTED is kept, address case ignored`() {
        link.connect(a, race)
        sched.runCurrent()
        host.clear()
        assertTrue(link.connect(a, race))
        transport.gattConnected()
        sched.runCurrent()
        host.clear()
        assertTrue(link.connect(a.lowercase(), race))
        assertEquals(listOf("I: connection to requested cluster already active; keeping it"), host.events)
        assertEquals(listOf(a), transport.connects)
        assertEquals(1, host.sessionsPrepared)
    }

    @Test
    fun `a different cluster while connected switches - close first, then connect`() {
        connectedLink()
        assertTrue(link.connect(b, race))
        assertEquals(
            listOf(
                "stopBridgeLoops",
                "releaseWakeLock",
                "remember $b NTORQ_125_RACE",
                "publish CONNECTING $b",
                "notify Switching to Ntorq 125 Race…",
                "I: switching connection to Ntorq 125 Race",
            ),
            host.events,
        )
        assertEquals(0, transport.disconnects)
        host.clear()
        sched.runCurrent()
        assertEquals(1, transport.disconnects)
        assertEquals(listOf(a, b), transport.connects)
        assertEquals(
            listOf(
                "stopBridgeLoops",
                "enterForeground",
                "prepareLink#2 NTORQ_125_RACE",
                "remember $b NTORQ_125_RACE",
                "publish CONNECTING $b",
                "I: connecting to Ntorq 125 Race at $b",
                "notify Connecting to Ntorq 125 Race…",
                "startLink#2",
                "publish CONNECTING $b",
                "D: state -> CONNECTING",
            ),
            host.events,
        )
    }

    @Test
    fun `the same address as a different model is a switch`() {
        connectedLink()
        assertTrue(link.connect(a, VehicleModel.NTORQ))
        assertEquals("I: switching connection to Ntorq 150 (SX)", host.events.last())
    }

    @Test
    fun `requests during a switch - the new target is kept, a third is ignored`() {
        connectedLink()
        link.connect(b, race)
        host.clear()
        assertTrue(link.connect("70:A8:00:00:00:03", race))
        assertTrue(link.connect(b, race))
        assertEquals(
            listOf(
                "I: connection switch already in progress; ignoring duplicate request",
                "I: connection to requested cluster already active; keeping it",
            ),
            host.events,
        )
        sched.runCurrent()
        assertEquals(listOf(a, b), transport.connects)
    }

    /**
     * Picking another cluster while a retry for the old one waits cancels
     * that retry. It used to survive (it had cleared its own handle), fire
     * against the new link and switch back to the old cluster: seen on a
     * phone, 2026-12-15, 170 ms after the rider picked the simulator.
     */
    @Test
    fun `a pick during a retry's wait cancels the retry for the old cluster`() {
        droppedLink()
        sched.advanceTo(1_000)
        assertTrue(link.connect(b, race)) // link is DISCONNECTED: a fresh connect
        sched.runCurrent()
        host.clear()
        sched.advanceTo(60_000)
        assertFalse(host.events.any { "switching connection" in it })
        assertEquals(listOf(a, b), transport.connects)
    }

    /**
     * The guard behind the cancel: a retry that fires anyway (the pick landed
     * while it was already running) does nothing for a cluster that is no
     * longer the target.
     */
    @Test
    fun `a retry for a cluster that is no longer the target does nothing`() {
        droppedLink()
        sched.advanceTo(5_000) // retry 1 connecting to a; retry 2 due 15 s
        transport.connectTimeout()
        sched.runCurrent()
        assertTrue(link.connect(b, race)) // a was DISCONNECTED: fresh connect to b
        sched.runCurrent()
        host.clear()
        sched.advanceTo(60_000)
        assertFalse(host.events.any { "switching connection" in it || "at $a" in it })
        assertEquals(b, transport.connects.last())
    }

    // ---- the production scheduler ----

    @Test
    fun `CoroutineLinkScheduler hands a retry a handle equal to the one returned`() {
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        var self: LinkTask? = null
        var ran = false
        val returned = CoroutineLinkScheduler(scope).launchDelayed(0, onStart = { self = it }) { ran = true }
        assertTrue(ran)
        assertEquals(returned, self)
        scope.cancel()
    }

    @Test
    fun `CoroutineLinkScheduler non-cancellable work runs on a cancelled scope, plain work does not`() {
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        scope.cancel()
        var plain = false
        var closing = false
        val s = CoroutineLinkScheduler(scope)
        s.launch { plain = true }
        s.launch(nonCancellable = true) { closing = true }
        assertFalse(plain)
        assertTrue(closing)
    }
}
