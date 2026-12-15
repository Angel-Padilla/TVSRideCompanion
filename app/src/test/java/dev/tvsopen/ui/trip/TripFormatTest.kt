package dev.tvsopen.ui.trip

import dev.tvsopen.protocol.FrameDropKind
import dev.tvsopen.protocol.FrameRejection
import dev.tvsopen.session.GattStage
import dev.tvsopen.session.LinkDiagnosticsSnapshot
import dev.tvsopen.session.Telemetry
import dev.tvsopen.trip.CaptureState
import dev.tvsopen.trip.EndRecord
import dev.tvsopen.trip.FrameRecord
import dev.tvsopen.trip.Journal
import dev.tvsopen.trip.JournalHeader
import dev.tvsopen.trip.LinkRecord
import dev.tvsopen.trip.SyncReport
import dev.tvsopen.trip.TripCaptureController.Phase
import dev.tvsopen.trip.TripManifest
import dev.tvsopen.trip.U368Fixture
import dev.tvsopen.trip.VideoInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TripFormatTest {
    @Test
    fun `elapsed time is mm ss, then h mm ss`() {
        assertEquals("00:00", TripFormat.elapsed(0))
        assertEquals("00:24", TripFormat.elapsed(24_900_000_000L))
        assertEquals("10:05", TripFormat.elapsed(605_000_000_000L))
        assertEquals("1:02:03", TripFormat.elapsed(3_723_000_000_000L))
        assertEquals("00:00", TripFormat.elapsed(-5))
    }

    @Test
    fun `clip duration has a dash when unknown`() {
        assertEquals("03:10", TripFormat.durationUs(190_000_000L))
        assertEquals("—", TripFormat.durationUs(null))
    }

    @Test
    fun `sizes are megabytes up to a gigabyte`() {
        assertEquals("0.0 MB", TripFormat.size(0))
        assertEquals("1.5 MB", TripFormat.size(1_572_864))
        assertEquals("2.0 GB", TripFormat.size(2L * 1024 * 1024 * 1024))
    }

    @Test
    fun `vehicle badge waits until telemetry is fresh`() {
        assertEquals("Waiting for vehicle", TripFormat.vehicleStatus(connected = false, receiving = false))
        assertEquals("Connected · waiting for data", TripFormat.vehicleStatus(connected = true, receiving = false))
        assertEquals("Receiving telemetry", TripFormat.vehicleStatus(connected = true, receiving = true))
    }

    @Test
    fun `sync summary rounds and dashes missing numbers`() {
        assertEquals(
            "startup 412 ms · start event 18 ms · spread — · drift -3 ms",
            TripFormat.sync(SyncReport(411.6, 18.2, null, -3.4)),
        )
        assertEquals("Interrupted", TripFormat.state(CaptureState.INTERRUPTED))
    }

    @Test
    fun `home card and blackout labels reflect background recording progress`() {
        assertEquals(
            "Film the ride and keep its telemetry for a HUD",
            TripFormat.homeCardSubtitle(Phase.IDLE, 0L),
        )
        assertEquals(
            "Recording in background · 01:05",
            TripFormat.homeCardSubtitle(Phase.RECORDING, 65_000_000_000L),
        )
        assertEquals(
            "00:42 · 1080p · 60 fps · Recording",
            TripFormat.blackoutStatus(42_000_000_000L, "1080p · 60 fps"),
        )
    }

    @Test
    fun `recording metadata shows dimensions, target fps, frames, size, and audio`() {
        val ready = TripManifest(
            id = "trip-1",
            vehicle = "ronin_u368",
            catalogId = "ronin_u368",
            catalogRevision = 1,
            createdWallMs = 1_000L,
            state = CaptureState.READY,
            audioRequested = true,
            requestedQuality = "1080p",
            requestedFps = 60,
            video = VideoInfo(1920, 1080, 0, 125_000_000L, hasAudio = true, firstVideoSampleUs = 0L),
        )
        assertEquals(
            "Ready · 02:05 · 1920×1080 · 60 fps · 4.0 MB · audio",
            TripFormat.recordingMeta(ready, 4L * 1024 * 1024),
        )
        assertEquals(
            "Ready · 02:05 · 1920×1080 · 60 fps · 1331 frames · 4.0 MB · audio",
            TripFormat.recordingMeta(ready.copy(telemetryFrames = 1331), 4L * 1024 * 1024),
        )
    }

    @Test
    fun `live diagnostics surface partial 5A 18 stream, static streak, and missing HUD families`() {
        var snap = LinkDiagnosticsSnapshot().onStage(GattStage.SUBSCRIBED, "notify 5354 active")
        repeat(24) { idx ->
            snap = snap.onAccepted(dataId = 0x18, payloadHash = 99, atMillis = 1_000L + idx * 250L)
        }
        val nowMs = 7_000L
        assertEquals(
            "Partial telemetry · missing 5A 10, 5A 11 (24 frames)",
            TripFormat.liveTelemetryHeadline(snap, nowMs),
        )
        assertEquals("Frames: 5A 18:24 · static x24", TripFormat.liveFamiliesLine(snap))
        assertEquals(
            "Only 5A 18:24 received — missing 5A 10, 5A 11 (speed/RPM/gear will stay —).",
            TripFormat.preRecordWarning(snap, nowMs),
        )
        assertEquals(
            "00:12 · 24 frames · PARTIAL (no 5A 10, 5A 11)",
            TripFormat.recordingOverlayText(12_000_000_000L, clipFrames = 24, clipRejected = 0L, diag = snap, nowMs),
        )
    }

    @Test
    fun `live diagnostics format full reception, rejected packets, and live readings`() {
        val rej = FrameRejection(FrameDropKind.ALL_ZERO, 20, "00 00 EB EB", "empty zero keepalive packet")
        val rejected = LinkDiagnosticsSnapshot()
            .onStage(GattStage.SUBSCRIBED, null)
            .onRejected(rej, 1_000L)
        assertEquals(
            "Connected · 1 pkts, 0 valid (empty zero keepalive packet)",
            TripFormat.liveTelemetryHeadline(rejected, 1_100L),
        )
        assertEquals(
            "00:05 · 0 VALID FRAMES (1 ignored: empty zero keepalive packet)",
            TripFormat.recordingOverlayText(5_000_000_000L, clipFrames = 0, clipRejected = 1L, diag = rejected, 1_100L),
        )

        val full = LinkDiagnosticsSnapshot()
            .onStage(GattStage.SUBSCRIBED, null)
            .onAccepted(0x10, 1, 1_000L)
            .onAccepted(0x11, 2, 1_250L)
            .onAccepted(0x18, 3, 1_500L)
        assertNull(TripFormat.preRecordWarning(full, 1_600L))
        assertNull(TripFormat.liveReadingsLine(Telemetry()))
        assertEquals(
            "Live: Spd — km/h · RPM — · Gear — · Batt 12.5 V · Temp 20°C",
            TripFormat.liveReadingsLine(Telemetry(batteryVoltage = 125, engineTempC = 20, lastFrameAt = 1_500L)),
        )
    }

    @Test
    fun `saved and review issue formatters distinguish zero frames from partial 5A 18 journals`() {
        assertEquals(
            "No telemetry: vehicle was disconnected",
            TripFormat.savedTelemetryIssue(0, "vehicle was disconnected"),
        )
        assertEquals(
            "Telemetry warning: partial stream: missing 5A 10, 5A 11 (received 5A 18:1331)",
            TripFormat.savedTelemetryIssue(1331, "partial stream: missing 5A 10, 5A 11 (received 5A 18:1331)"),
        )

        val header = JournalHeader("ronin_u368", "ronin_u368", 1, monoStartNs = 0L, wallStartMs = 1L)
        val partialLegacyJournal = Journal(
            header = header,
            records = listOf(LinkRecord(0, true), FrameRecord(250_000, U368Fixture.engine), EndRecord(500_000)),
            complete = true,
            skippedLines = 0,
        )
        val legacyManifest = TripManifest(
            id = "trip-legacy",
            vehicle = "ronin_u368",
            catalogId = "ronin_u368",
            catalogRevision = 1,
            createdWallMs = 1L,
            state = CaptureState.READY,
            audioRequested = false,
        )
        assertEquals(
            "Partial telemetry: missing 5A 10, 5A 11 (recorded 5A 18:1)",
            TripFormat.reviewTelemetryIssue(legacyManifest, partialLegacyJournal),
        )

        val fullJournal = Journal(
            header = header,
            records = listOf(
                LinkRecord(0, true),
                FrameRecord(100_000, U368Fixture.speed),
                FrameRecord(200_000, U368Fixture.status),
                FrameRecord(300_000, U368Fixture.engine),
                EndRecord(400_000),
            ),
            complete = true,
            skippedLines = 0,
        )
        assertNull(TripFormat.reviewTelemetryIssue(legacyManifest, fullJournal))
    }
}
