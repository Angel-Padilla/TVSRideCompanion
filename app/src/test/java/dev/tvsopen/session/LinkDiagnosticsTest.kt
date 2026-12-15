package dev.tvsopen.session

import dev.tvsopen.protocol.FrameDropKind
import dev.tvsopen.protocol.FrameRejection
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.transport.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class LinkDiagnosticsTest {
    @Before
    fun resetSession() {
        Session.reset()
    }

    @Test
    fun `setup failure survives immediate disconnect and clears on later subscription`() {
        var snap = LinkDiagnosticsSnapshot()
            .onStage(GattStage.CONNECTING, null)
            .onStage(GattStage.GATT_CONNECTED, "awaiting MTU / discovery")
            .onStage(GattStage.DISCOVERING_SERVICES, null)
            .onStage(GattStage.SERVICE_MISSING, "service 5456534D missing")

        assertEquals(TelemetryHealth.SETUP_FAILED, snap.health(1_000L))
        assertEquals("service 5456534D missing", snap.lastSetupFailure)

        snap = snap.onStage(GattStage.DISCONNECTED, null)
        assertEquals(TelemetryHealth.DISCONNECTED, snap.health(1_100L))
        assertEquals("service 5456534D missing", snap.lastSetupFailure)

        snap = snap.onStage(GattStage.CONNECTING, null)
            .onStage(GattStage.SUBSCRIBED, "notify 5354 active")
        assertEquals(TelemetryHealth.WAITING_FOR_PACKETS, snap.health(2_000L))
        assertNull(snap.lastSetupFailure)
    }

    @Test
    fun `5A 18 only stream flags PARTIAL_STREAM and tracks identical payload streak`() {
        var snap = LinkDiagnosticsSnapshot().onStage(GattStage.SUBSCRIBED, "notify 5354 active")
        val sameHash = 0x183D3C7D
        repeat(10) { idx ->
            snap = snap.onAccepted(dataId = 0x18, payloadHash = sameHash, atMillis = 1_000L + idx * 250L)
        }
        // 10 frames over 2.25 s with only 5A 18: missing both 5A 10 and 5A 11.
        assertEquals(TelemetryHealth.PARTIAL_STREAM, snap.health(3_250L))
        assertEquals(listOf(0x10, 0x11), snap.missingCoreFamilies())
        assertEquals(10L, snap.unchangedStreak)
        assertEquals("5A 18:10", snap.familyBreakdownText())

        // Once 5A 10 and 5A 11 arrive with distinct payloads, health becomes RECEIVING and streak resets.
        snap = snap
            .onAccepted(dataId = 0x10, payloadHash = 0x1001, atMillis = 3_500L)
            .onAccepted(dataId = 0x11, payloadHash = 0x1102, atMillis = 3_750L)
        assertEquals(TelemetryHealth.RECEIVING, snap.health(3_750L))
        assertEquals(emptyList<Int>(), snap.missingCoreFamilies())
        assertEquals(1L, snap.unchangedStreak)
    }

    @Test
    fun `fast 5A 10 burst does not false-trigger partial stream during initial grace window`() {
        var snap = LinkDiagnosticsSnapshot().onStage(GattStage.SUBSCRIBED, null)
        repeat(12) { idx ->
            snap = snap.onAccepted(dataId = 0x10, payloadHash = idx, atMillis = 1_000L + idx * 20L)
        }
        // Only 220 ms into the connection: 1 Hz 5A 11 has not had time to arrive yet.
        assertEquals(TelemetryHealth.RECEIVING, snap.health(1_220L))
    }

    @Test
    fun `rejected packets and 3s silence transition to PACKETS_REJECTED and STALLED`() {
        val rej = FrameRejection(FrameDropKind.NON_TELEMETRY_START, 20, "5B 42 4A 01", "non-telemetry packet 5B 42")
        var snap = LinkDiagnosticsSnapshot()
            .onStage(GattStage.SUBSCRIBED, null)
            .onRejected(rej, atMillis = 1_000L)
        assertEquals(TelemetryHealth.PACKETS_REJECTED, snap.health(1_200L))

        snap = snap
            .onAccepted(dataId = 0x10, payloadHash = 1, atMillis = 1_500L)
            .onAccepted(dataId = 0x11, payloadHash = 2, atMillis = 1_600L)
        assertEquals(TelemetryHealth.RECEIVING, snap.health(2_000L))
        assertEquals(TelemetryHealth.STALLED, snap.health(5_000L))
    }

    @Test
    fun `deliberate Session disconnect resets stage to DISCONNECTED while keeping last failure`() {
        Session.onGattStage(GattStage.SUBSCRIBE_FAILED, "CCCD write failed (GATT status=133)")
        Session.onConnection(ConnectionState.DISCONNECTED, VehicleModel.RONIN_U368, "AA:BB:CC:DD:EE:FF")
        val diag = Session.linkDiagnostics.value
        assertEquals(GattStage.DISCONNECTED, diag.stage)
        assertEquals("CCCD write failed (GATT status=133)", diag.lastSetupFailure)
    }
}
