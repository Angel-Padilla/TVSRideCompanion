package dev.tvsopen.trip

import dev.tvsopen.protocol.SignalCatalog
import dev.tvsopen.protocol.SignalDef

/**
 * Per-signal time series built from a trip's journal, for HUD preview and
 * export. A lookup is sample-and-hold: the latest sample at or before the
 * requested time, so the video never shows an invented intermediate value.
 *
 * A held sample stops being shown when it is older than the signal's
 * [SignalDef.freshnessMillis], or when a link-down edge lies between it and
 * the requested time. Each signal resumes only with its own fresh sample after
 * a disconnect, so a stale speed or gear is never carried across a Bluetooth
 * outage. Frames lost to a full recording buffer ([GapRecord]) do not break
 * the hold: the last values stay on screen, still subject to freshness.
 *
 * Times are journal microseconds; [TripClock] maps video time onto them.
 */
class TripTimeline private constructor(
    val header: JournalHeader,
    val catalog: SignalCatalog,
    private val series: Map<String, Series>,
    private val breaks: Breaks,
    private val counts: Counts,
) {
    /** Last journal time, the [EndRecord] when present. */
    val endUs: Long get() = counts.endUs

    /** Journal frames the catalog's validation refused, e.g. a corrupted line. */
    val rejectedFrames: Int get() = counts.rejected

    /** Frames the recorder lost to a full buffer, summed over its [GapRecord]s. */
    val droppedFrames: Int get() = counts.dropped

    /** Samples recorded for [signalId]; zero for a field this clip never received. */
    fun sampleCount(signalId: String): Int = series[signalId]?.size ?: 0

    fun hasSamples(signalId: String): Boolean = sampleCount(signalId) > 0

    /** The raw sample shown for [signal] at journal time [tUs], or null when missing. */
    fun rawAt(signal: SignalDef, tUs: Long): Long? {
        val s = series[signal.id] ?: return null
        val i = s.lastAtOrBefore(tUs)
        return if (i >= 0 && usable(signal, s, i, tUs)) s.raws[i] else null
    }

    /** [rawAt] in displayed units. */
    fun valueAt(signal: SignalDef, tUs: Long): Double? = rawAt(signal, tUs)?.let(signal::value)

    /**
     * Normalized `0..1` opacity for [dev.tvsopen.protocol.Presentation.EPHEMERAL] boolean icons at [tUs].
     *
     * Ramps smoothly over [EPHEMERAL_FADE_US] when a flag turns ON or OFF (including freshness expiry or
     * BLE disconnect breaks), so both live Review playback and exported MP4 frames animate identically.
     */
    fun ephemeralAlphaAt(signal: SignalDef, tUs: Long): Float {
        val s = series[signal.id] ?: return 0f
        val windowStart = tUs - EPHEMERAL_FADE_US
        val events = collectEphemeralEvents(signal, s, windowStart, tUs)
        var prevT = windowStart
        var active = isFlagActiveAt(signal, s, windowStart)
        var level = if (active) 1f else 0f
        for (eventT in events) {
            val delta = (eventT - prevT).toFloat() / EPHEMERAL_FADE_US.toFloat()
            level = if (active) (level + delta).coerceAtMost(1f) else (level - delta).coerceAtLeast(0f)
            active = isFlagActiveAt(signal, s, eventT)
            prevT = eventT
        }
        level = seedExactEdge(active, level)
        return level * level * (SMOOTH_THREE - SMOOTH_TWO * level)
    }

    private fun seedExactEdge(active: Boolean, level: Float): Float = when {
        active && level <= 0f -> EPHEMERAL_EDGE_SEED
        !active && level >= 1f -> 1f - EPHEMERAL_EDGE_SEED
        else -> level
    }

    private fun isFlagActiveAt(signal: SignalDef, s: Series, tUs: Long): Boolean {
        val idx = s.lastAtOrBefore(tUs)
        return idx >= 0 && usable(signal, s, idx, tUs) && s.raws[idx] != 0L
    }

    private fun collectEphemeralEvents(
        signal: SignalDef,
        s: Series,
        windowStart: Long,
        tUs: Long,
    ): List<Long> {
        val freshnessUs = signal.freshnessMillis * MICROS_PER_MILLI
        val points = ArrayList<Long>(INITIAL_EVENT_CAP)
        val startIdx = s.lastAtOrBefore(windowStart).coerceAtLeast(0)
        val endIdx = s.lastAtOrBefore(tUs)
        for (idx in startIdx..endIdx) {
            val sampleT = s.times[idx]
            if (sampleT in (windowStart + 1)..tUs) points += sampleT
            val expiryT = sampleT + freshnessUs + 1L
            if (expiryT in (windowStart + 1)..tUs) points += expiryT
        }
        breaks.collectTimesIn(windowStart + 1L, tUs, points)
        points += tUs
        points.sort()
        return deduplicateSorted(points)
    }

    private fun deduplicateSorted(sorted: List<Long>): List<Long> {
        val out = ArrayList<Long>(sorted.size)
        for (v in sorted) {
            if (out.isEmpty() || out.last() != v) out += v
        }
        return out
    }

    private fun usable(signal: SignalDef, s: Series, i: Int, tUs: Long): Boolean =
        tUs - s.times[i] <= signal.freshnessMillis * MICROS_PER_MILLI &&
            !breaks.between(s.seqs[i], tUs)

    /** Samples in time order; ties keep journal order. [seqs] are journal record indices. */
    private class Series(val times: LongArray, val raws: LongArray, val seqs: IntArray) {
        val size: Int get() = times.size

        /** Index of the last sample at or before [tUs], or -1. */
        fun lastAtOrBefore(tUs: Long): Int {
            var lo = 0
            var hi = times.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (times[mid] <= tUs) lo = mid + 1 else hi = mid
            }
            return lo - 1
        }
    }

    /** Link-down records, by journal index. */
    private class Breaks(private val seqs: IntArray, private val times: LongArray) {
        /** True when a break recorded after journal record [afterSeq] happened at or before [tUs]. */
        fun between(afterSeq: Int, tUs: Long): Boolean {
            var lo = 0
            var hi = seqs.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (seqs[mid] <= afterSeq) lo = mid + 1 else hi = mid
            }
            return lo < seqs.size && times[lo] <= tUs
        }

        fun collectTimesIn(minInclusive: Long, maxInclusive: Long, out: MutableList<Long>) {
            for (t in times) {
                if (t in minInclusive..maxInclusive) out += t
            }
        }
    }

    private class Sample(val tUs: Long, val raw: Long, val seq: Int)

    private class Counts(val endUs: Long, val rejected: Int, val dropped: Int)

    companion object {
        /** Fast 200 ms fade duration for [dev.tvsopen.protocol.Presentation.EPHEMERAL] icons. */
        const val EPHEMERAL_FADE_US = 200_000L
        private const val EPHEMERAL_EDGE_SEED = 0.12f
        private const val SMOOTH_TWO = 2f
        private const val SMOOTH_THREE = 3f
        private const val INITIAL_EVENT_CAP = 8
        private const val MICROS_PER_MILLI = 1_000L

        fun build(journal: Journal, catalog: SignalCatalog): TripTimeline {
            val samples = HashMap<String, MutableList<Sample>>()
            val breakSeqs = ArrayList<Int>()
            val breakTimes = ArrayList<Long>()
            var rejected = 0
            var dropped = 0
            fun addBreak(seq: Int, tUs: Long) {
                breakSeqs += seq
                breakTimes += tUs
            }
            for ((seq, record) in journal.records.withIndex()) {
                when (record) {
                    is FrameRecord -> {
                        val frame = record.peek()
                        if (!catalog.accepts(frame)) rejected++
                        for ((def, raw) in catalog.decode(frame)) {
                            samples.getOrPut(def.id) { ArrayList() } += Sample(record.tUs, raw, seq)
                        }
                    }
                    is LinkRecord -> if (!record.connected) addBreak(seq, record.tUs)
                    is GapRecord -> dropped += record.dropped
                    is EndRecord -> Unit
                }
            }
            val series = samples.mapValues { (_, list) ->
                val sorted = list.sortedBy { it.tUs }
                Series(
                    LongArray(sorted.size) { sorted[it].tUs },
                    LongArray(sorted.size) { sorted[it].raw },
                    IntArray(sorted.size) { sorted[it].seq },
                )
            }
            return TripTimeline(
                header = journal.header,
                catalog = catalog,
                series = series,
                breaks = Breaks(breakSeqs.toIntArray(), breakTimes.toLongArray()),
                counts = Counts(
                    endUs = journal.records.maxOfOrNull { it.tUs } ?: 0L,
                    rejected = rejected,
                    dropped = dropped,
                ),
            )
        }
    }
}
