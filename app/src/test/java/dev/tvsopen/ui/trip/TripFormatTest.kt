package dev.tvsopen.ui.trip

import dev.tvsopen.trip.CaptureState
import dev.tvsopen.trip.SyncReport
import dev.tvsopen.trip.TripCaptureController.Phase
import dev.tvsopen.trip.TripManifest
import dev.tvsopen.trip.VideoInfo
import org.junit.Assert.assertEquals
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
    fun `recording metadata shows dimensions, target fps, size, and audio`() {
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
    }
}
