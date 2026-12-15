package dev.tvsopen.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TripSyncTest {
    private fun obs(callback: Long, recorded: Long) = VideoZeroEstimate.Observation(callback, recorded)

    @Test
    fun `sampler keeps the early events, then one per interval`() {
        val sampler = StatusSampler(early = 3, intervalNs = 1_000)
        sampler.offer(5, 0) // nothing recorded yet: skipped
        for (recorded in listOf(10L, 20, 30, 40, 900, 1_029, 1_030, 1_500, 2_030, 2_031)) {
            sampler.offer(recorded + 7, recorded)
        }
        assertEquals(listOf(10L, 20, 30, 1_030, 2_030), sampler.observations.map { it.recordedDurationNs })
        assertEquals(17L, sampler.observations.first().callbackMonoNs)
    }

    @Test
    fun `report measures startup, start event lag, early spread and drift in milliseconds`() {
        val ms = 1_000_000L
        val anchors = SyncAnchors(
            recordRequestMonoNs = 1_000 * ms,
            startEventMonoNs = 1_420 * ms,
            status = listOf(
                obs(1_500 * ms, 100 * ms), // zero 1400
                obs(1_603 * ms, 200 * ms), // 1403
                obs(1_699 * ms, 300 * ms), // 1399
                obs(11_420 * ms, 10_000 * ms), // 1420: late, drift
            ),
            videoZeroMonoNs = 1_400 * ms,
        )
        val report = SyncReport.from(anchors, window = 3)
        assertEquals(400.0, report.startupMs!!, 1e-9)
        assertEquals(20.0, report.startEventLagMs!!, 1e-9)
        assertEquals(4.0, report.earlySpreadMs!!, 1e-9)
        assertEquals(20.0, report.driftMs!!, 1e-9)
    }

    @Test
    fun `report leaves out what the anchors cannot show`() {
        val report = SyncReport.from(SyncAnchors())
        assertNull(report.startupMs)
        assertNull(report.startEventLagMs)
        assertNull(report.earlySpreadMs)
        assertNull(report.driftMs)
    }
}
