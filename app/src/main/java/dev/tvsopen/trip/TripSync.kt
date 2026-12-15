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
