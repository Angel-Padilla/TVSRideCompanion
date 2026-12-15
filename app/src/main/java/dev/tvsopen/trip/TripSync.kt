package dev.tvsopen.trip

/**
 * Maps a video presentation time onto journal time.
 *
 * [videoZeroMonoNs] is when the clip's first frame happened on the phone's
 * monotonic clock, measured or estimated (see [VideoZeroEstimate]). For video
 * position `tUs` the HUD shows telemetry received at
 * `videoZeroMonoNs + tUs * 1000 - hudDelayMs * 1_000_000`: a positive
 * [hudDelayMs] moves the HUD later against the picture.
 */
data class TripClock(val videoZeroMonoNs: Long, val hudDelayMs: Long = 0) {
    /** Journal microseconds for video time [videoUs] in a journal started at [monoStartNs]. */
    fun journalUs(videoUs: Long, monoStartNs: Long): Long =
        Math.floorDiv(videoZeroMonoNs - monoStartNs, NANOS_PER_MICRO) + videoUs - hudDelayMs * MICROS_PER_MILLI

    private companion object {
        const val NANOS_PER_MICRO = 1_000L
        const val MICROS_PER_MILLI = 1_000L
    }
}

/**
 * Prototype estimate of a clip's first-frame time from CameraX status events:
 * each event gives `callbackMonoNs - recordedDurationNs`, an upper bound
 * offset by callback latency. The median of the first few with recorded time
 * is the estimate. Callback timing is approximate; the capture spike measures
 * how far this lands from a filmed marker before anyone relies on it.
 */
object VideoZeroEstimate {
    /** One recording status event, stamped on receipt. */
    data class Observation(val callbackMonoNs: Long, val recordedDurationNs: Long)

    const val DEFAULT_WINDOW = 5

    /** Estimated monotonic time of video zero, or null with no usable observation. */
    fun estimate(observations: List<Observation>, window: Int = DEFAULT_WINDOW): Long? {
        val zeros = observations
            .filter { it.recordedDurationNs > 0 }
            .take(window)
            .map { it.callbackMonoNs - it.recordedDurationNs }
            .sorted()
        return when {
            zeros.isEmpty() -> null
            zeros.size % 2 == 1 -> zeros[zeros.size / 2]
            else -> Math.floorDiv(zeros[zeros.size / 2 - 1] + zeros[zeros.size / 2], 2L)
        }
    }
}

/**
 * Which CameraX status events a trip keeps. CameraX reports status many times
 * a second; the estimate needs the first few with recorded time, and drift
 * needs a thin series across the clip. Not thread-safe; feed it from the
 * recording callback's executor.
 */
class StatusSampler(
    private val early: Int = EARLY,
    private val intervalNs: Long = INTERVAL_NS,
) {
    private val kept = ArrayList<VideoZeroEstimate.Observation>()
    private var earlyKept = 0
    private var lastKeptRecordedNs = 0L

    val observations: List<VideoZeroEstimate.Observation> get() = kept.toList()

    fun offer(callbackMonoNs: Long, recordedDurationNs: Long) {
        if (recordedDurationNs <= 0) return
        when {
            earlyKept < early -> earlyKept++
            recordedDurationNs - lastKeptRecordedNs < intervalNs -> return
        }
        lastKeptRecordedNs = recordedDurationNs
        kept += VideoZeroEstimate.Observation(callbackMonoNs, recordedDurationNs)
    }

    companion object {
        const val EARLY = 10
        const val INTERVAL_NS = 10_000_000_000L
    }
}

/**
 * What the capture spike measures, from a finished trip's anchors. All values
 * in milliseconds; null when the evidence is missing.
 */
data class SyncReport(
    /** Record tap to estimated first frame. */
    val startupMs: Double?,
    /** Estimated first frame to receipt of the CameraX Start event. */
    val startEventLagMs: Double?,
    /** Spread of the early per-event zero estimates; a rough error bar. */
    val earlySpreadMs: Double?,
    /** Last kept event's implied zero minus the estimate: callback drift over the clip. */
    val driftMs: Double?,
) {
    companion object {
        private const val NANOS_PER_MILLI = 1_000_000.0

        fun from(anchors: SyncAnchors, window: Int = VideoZeroEstimate.DEFAULT_WINDOW): SyncReport {
            val zero = anchors.videoZeroMonoNs
            val zeros = anchors.status.map { it.callbackMonoNs - it.recordedDurationNs }
            val early = zeros.take(window)
            fun ms(ns: Long?) = ns?.let { it / NANOS_PER_MILLI }
            return SyncReport(
                startupMs = ms(zero?.let { z -> anchors.recordRequestMonoNs?.let { z - it } }),
                startEventLagMs = ms(zero?.let { z -> anchors.startEventMonoNs?.let { it - z } }),
                earlySpreadMs = ms(early.takeIf { it.isNotEmpty() }?.let { it.max() - it.min() }),
                driftMs = ms(zero?.let { z -> zeros.drop(window).lastOrNull()?.let { it - z } }),
            )
        }
    }
}
