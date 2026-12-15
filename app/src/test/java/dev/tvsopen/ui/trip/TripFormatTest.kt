package dev.tvsopen.ui.trip

import dev.tvsopen.trip.CaptureState
import dev.tvsopen.trip.SyncReport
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
}
