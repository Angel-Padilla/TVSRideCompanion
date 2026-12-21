package dev.tvsopen.trip

import dev.tvsopen.protocol.SignalCatalog
import dev.tvsopen.protocol.SignalDef

/**
 * Per-signal time series built from a trip's journal, for HUD preview and
 * export. A lookup is sample-and-hold: the latest sample at or before the
 * requested time, so the video never shows an invented intermediate value.
 *
 * Once a signal receives a sample on an active link, that reading is held
 * across transient BLE packet loss, slow cluster family rotation, and full
 * recording buffers ([GapRecord]) until the next packet updates it. Only an
 * actual BLE disconnect ([LinkRecord] with `connected = false`) breaks the
 * hold, so a stale speed or gear is never carried across a Bluetooth outage
 * and each signal resumes with its first post-reconnect packet.
 *
 * Times are journal microseconds; [TripClock] maps video time onto them.
 */
class TripTimeline private constructor(
    val header: JournalHeader,
    val catalog: SignalCatalog?,
    private val series: Map<String, Series>,
    private val breaks: Breaks,
    private val gaps: Breaks,
    private val counts: Counts,
) {
    /** Synchronized phone GNSS fixes recorded in this trip's journal. */
    val gpsRecords: List<GpsRecord> get() = counts.gpsRecords

    /** Synchronized phone barometer pressure samples recorded in this trip's journal. */
    val baroRecords: List<BaroRecord> get() = counts.baroRecords

    /** Projected and heading-stabilized GPS polyline for 30/60 fps mini-map rendering. */
    val gpsTrack: TripGpsTrack get() = counts.gpsTrack

    /** Georeferenced full-trip highlight pins (top speed, accel, braking, altitude extremes, peak RPM). */
    val mapHighlights: List<MapHighlightPoint> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        TripMapHighlightDetector.detectForTimeline(this)
    }

    /** Last journal time, the [EndRecord] when present. */
    val endUs: Long get() = counts.endUs

    /** Journal frames the catalog's validation refused, e.g. a corrupted line. */
    val rejectedFrames: Int get() = counts.rejected

    /** Frames the recorder lost to a full buffer, summed over its [GapRecord]s. */
    val droppedFrames: Int get() = counts.dropped

    /** Samples recorded for [signalId]; zero for a field this clip never received. */
    fun sampleCount(signalId: String): Int =
        if (signalId == PhoneGpsSignals.GPS_MINIMAP_ID) gpsRecords.size else series[signalId]?.size ?: 0

    fun hasSamples(signalId: String): Boolean = sampleCount(signalId) > 0

    /** The raw sample shown for [signal] at journal time [tUs], or null when missing. */
    fun rawAt(signal: SignalDef, tUs: Long): Long? {
        val s = series[signal.id] ?: return null
        val i = s.lastAtOrBefore(tUs)
        return if (i >= 0 && usable(signal.id, s, i, tUs)) s.raws[i] else null
    }

    /** [rawAt] in displayed units. */
    fun valueAt(signal: SignalDef, tUs: Long): Double? = rawAt(signal, tUs)?.let(signal::value)

    /**
     * True when [rawAt] is holding ("duplicating") an older packet's value at [tUs]
     * because expected packets were lost/delayed past [SignalDef.freshnessMillis]
     * or a [GapRecord] occurred after that sample without a newer packet arriving.
     */
    fun isHeldAcrossLossAt(signal: SignalDef, tUs: Long): Boolean {
        val s = series[signal.id] ?: return false
        val i = s.lastAtOrBefore(tUs)
        val overdue = i >= 0 && tUs - s.times[i] > signal.freshnessMillis * MICROS_PER_MILLI
        val hasGap = !PhoneGpsSignals.isGpsSignal(signal.id) && i >= 0 && gaps.between(s.seqs[i], tUs)
        return i >= 0 && usable(signal.id, s, i, tUs) && (overdue || hasGap)
    }

    /**
     * Normalized `0..1` opacity for [dev.tvsopen.protocol.Presentation.EPHEMERAL] boolean icons at [tUs].
     *
     * Ramps smoothly over [EPHEMERAL_FADE_US] when a flag turns ON or OFF (or when a BLE disconnect
     * breaks the active hold), so both live Review playback and exported MP4 frames animate identically.
     */
    fun ephemeralAlphaAt(signal: SignalDef, tUs: Long, invert: Boolean = false): Float {
        val s = series[signal.id] ?: return 0f
        val windowStart = tUs - EPHEMERAL_FADE_US
        val events = collectEphemeralEvents(s, windowStart, tUs)
        var prevT = windowStart
        var active = isFlagActiveAt(s, windowStart, invert)
        var level = if (active) 1f else 0f
        for (eventT in events) {
            val delta = (eventT - prevT).toFloat() / EPHEMERAL_FADE_US.toFloat()
            level = if (active) (level + delta).coerceAtMost(1f) else (level - delta).coerceAtLeast(0f)
            active = isFlagActiveAt(s, eventT, invert)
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

    private fun isFlagActiveAt(s: Series, tUs: Long, invert: Boolean): Boolean {
        val idx = s.lastAtOrBefore(tUs)
        val rawOn = s.raws.getOrElse(idx) { 0L } != 0L
        return idx >= 0 && !breaks.between(s.seqs[idx], tUs) && if (invert) !rawOn else rawOn
    }

    private fun collectEphemeralEvents(
        s: Series,
        windowStart: Long,
        tUs: Long,
    ): List<Long> {
        val points = ArrayList<Long>(INITIAL_EVENT_CAP)
        val startIdx = s.lastAtOrBefore(windowStart).coerceAtLeast(0)
        val endIdx = s.lastAtOrBefore(tUs)
        for (idx in startIdx..endIdx) {
            val sampleT = s.times[idx]
            if (sampleT in (windowStart + 1)..tUs) points += sampleT
        }
        breaks.collectTimesIn(windowStart + 1L, tUs, points)
        points += tUs
        points.sort()
        return points.distinct()
    }

    private fun usable(signalId: String, s: Series, i: Int, tUs: Long): Boolean =
        if (PhoneGpsSignals.isGpsSignal(signalId)) {
            tUs - s.times[i] <= PhoneGpsSignals.GPS_MAX_HOLD_US
        } else {
            !breaks.between(s.seqs[i], tUs)
        }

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

    private class Counts(
        val endUs: Long,
        val rejected: Int,
        val dropped: Int,
        val gpsRecords: List<GpsRecord>,
        val baroRecords: List<BaroRecord>,
        val gpsTrack: TripGpsTrack,
    )

    companion object {
        /** Fast 200 ms fade duration for [dev.tvsopen.protocol.Presentation.EPHEMERAL] icons. */
        const val EPHEMERAL_FADE_US = 200_000L
        private const val EPHEMERAL_EDGE_SEED = 0.12f
        private const val SMOOTH_TWO = 2f
        private const val SMOOTH_THREE = 3f
        private const val INITIAL_EVENT_CAP = 8
        private const val MICROS_PER_MILLI = 1_000L

        fun build(journal: Journal, catalog: SignalCatalog?): TripTimeline {
            val samples = HashMap<String, MutableList<Sample>>()
            val gpsFixes = ArrayList<GpsRecord>()
            val baroSamples = ArrayList<BaroRecord>()
            val breakSeqs = ArrayList<Int>()
            val breakTimes = ArrayList<Long>()
            val gapSeqs = ArrayList<Int>()
            val gapTimes = ArrayList<Long>()
            var rejected = 0
            var dropped = 0
            for ((seq, record) in journal.records.withIndex()) {
                when (record) {
                    is FrameRecord -> rejected += appendBleSamples(catalog, record, seq, samples)
                    is GpsRecord -> appendGpsSample(record, seq, gpsFixes, samples)
                    is BaroRecord -> baroSamples += record
                    is LinkRecord -> if (!record.connected) {
                        breakSeqs += seq
                        breakTimes += record.tUs
                    }
                    is GapRecord -> {
                        dropped += record.dropped
                        if (record.dropped > 0) {
                            gapSeqs += seq
                            gapTimes += record.tUs
                        }
                    }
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
                gaps = Breaks(gapSeqs.toIntArray(), gapTimes.toLongArray()),
                counts = Counts(
                    endUs = journal.records.maxOfOrNull { it.tUs } ?: 0L,
                    rejected = rejected,
                    dropped = dropped,
                    gpsRecords = gpsFixes,
                    baroRecords = baroSamples,
                    gpsTrack = TripGpsTrack.build(gpsFixes),
                ),
            )
        }

        private fun appendBleSamples(
            catalog: SignalCatalog?,
            record: FrameRecord,
            seq: Int,
            samples: MutableMap<String, MutableList<Sample>>,
        ): Int {
            if (catalog == null) return 0
            val frame = record.peek()
            val rejected = if (!catalog.accepts(frame)) 1 else 0
            for ((def, raw) in catalog.decode(frame)) {
                samples.getOrPut(def.id) { ArrayList() } += Sample(record.tUs, raw, seq)
            }
            return rejected
        }

        private fun appendGpsSample(
            record: GpsRecord,
            seq: Int,
            gpsFixes: MutableList<GpsRecord>,
            samples: MutableMap<String, MutableList<Sample>>,
        ) {
            gpsFixes += record
            val mps = record.speedMps ?: return
            val rawDeciKmh = GpsSpeedResolver.mpsToDeciKmh(mps)
            samples.getOrPut(PhoneGpsSignals.GPS_SPEED_ID) { ArrayList() } += Sample(record.tUs, rawDeciKmh, seq)
        }
    }
}
