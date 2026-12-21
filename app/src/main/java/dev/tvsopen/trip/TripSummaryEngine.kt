package dev.tvsopen.trip

import dev.tvsopen.protocol.SignalCatalog
import dev.tvsopen.protocol.SignalDef
import kotlin.math.max
import kotlin.math.roundToInt

/** One time-aligned point on the Jog-Tracker Trip Summary timeline chart. */
data class SummaryInstantSample(
    val tUs: Long,
    val gpsSpeedKmh: Double?,
    val clusterSpeedKmh: Double?,
    val altitudeM: Double?,
    val rpm: Int?,
    val throttlePct: Double?,
) {
    /** Best available speed in km/h at [tUs], preferring phone GNSS ground speed over cluster speed. */
    val effectiveSpeedKmh: Double?
        get() = gpsSpeedKmh ?: clusterSpeedKmh
}

/**
 * Jog-tracker summary statistics computed over a trip's full duration or a
 * user-selected `[windowStartUs, windowEndUs]` timeline range.
 */
data class TripAnalytics(
    val windowStartUs: Long,
    val windowEndUs: Long,
    val totalDurationUs: Long,
    val movingDurationUs: Long,
    val distanceKm: Double,
    val gpsDistanceKm: Double?,
    val odometerDeltaKm: Double?,
    val topSpeedKmh: Double?,
    val avgSpeedKmh: Double?,
    val movingAvgSpeedKmh: Double?,
    val topGpsSpeedKmh: Double?,
    val topClusterSpeedKmh: Double?,
    val elevation: FusedElevationProfile,
    val maxRpm: Int?,
    val avgRpm: Int?,
    val maxThrottlePct: Double?,
    val maxEngineTempC: Int?,
    val chartPoints: List<SummaryInstantSample>,
    val maxAccelMps2: Double? = null,
    val maxBrakingMps2: Double? = null,
    val bestZeroTo60Sec: Double? = null,
    val minBatteryV: Double? = null,
    val maxBatteryV: Double? = null,
    val mapHighlights: List<MapHighlightPoint> = emptyList(),
)

/**
 * Pure JVM analytics engine that derives jog-tracker speed, distance, moving
 * duration, fused barometer + GPS elevation, motorcycle engine peaks, and
 * downsampled timeline curves from a [TripTimeline].
 */
object TripSummaryEngine {
    private const val MAX_CHART_POINTS = 160
    private const val MOVING_THRESHOLD_KMH = 1.5
    private const val MICROS_PER_HOUR = 3_600_000_000.0
    private const val METERS_PER_KM = 1_000.0
    private const val MAX_SEGMENT_GAP_US = 30_000_000L
    private const val MIN_SAMPLE_STEP_US = 250_000L
    private const val HALF = 0.5

    fun analyze(
        timeline: TripTimeline,
        fullDurationUs: Long = timeline.endUs,
        rangeStartUs: Long? = null,
        rangeEndUs: Long? = null,
    ): TripAnalytics {
        val safeFullEnd = max(timeline.endUs, fullDurationUs).coerceAtLeast(0L)
        val startUs = (rangeStartUs ?: 0L).coerceIn(0L, safeFullEnd)
        val endUs = (rangeEndUs ?: safeFullEnd).coerceIn(startUs, safeFullEnd)
        val totalDurationUs = (endUs - startUs).coerceAtLeast(0L)

        val elevation = BaroAltitudeFuser.fuse(
            baroRecords = timeline.baroRecords,
            gpsRecords = timeline.gpsRecords,
            startUs = startUs,
            endUs = endUs,
        )
        val sigs = CatalogSignals.resolve(timeline.catalog)
        val points = buildChartSeries(timeline, elevation, sigs, startUs, endUs)
        val gpsDistKm = computeGpsDistanceKm(timeline.gpsRecords, startUs, endUs)
        val odoDeltaKm = computeOdometerDeltaKm(timeline, sigs.odometer, startUs, endUs)
        val speedAcc = accumulateSpeedAndMotion(points)
        val engineAcc = accumulateEnginePeaks(timeline, sigs, points)
        val extra = TripMapHighlightDetector.analyzeWindow(timeline, startUs, endUs, elevation)

        val integratedDistKm = if (speedAcc.integratedDistanceKm > 0.0) speedAcc.integratedDistanceKm else 0.0
        val resolvedDistanceKm = odoDeltaKm?.takeIf { it > 0.0 }
            ?: gpsDistKm?.takeIf { it > 0.0 }
            ?: integratedDistKm

        val avgSpd = if (totalDurationUs > 0L && speedAcc.hasAnySpeed) {
            resolvedDistanceKm / (totalDurationUs.toDouble() / MICROS_PER_HOUR)
        } else {
            speedAcc.meanSampleSpeedKmh
        }
        val movingAvgSpd = if (speedAcc.movingDurationUs > 0L && speedAcc.hasAnySpeed) {
            resolvedDistanceKm / (speedAcc.movingDurationUs.toDouble() / MICROS_PER_HOUR)
        } else {
            null
        }

        return TripAnalytics(
            windowStartUs = startUs,
            windowEndUs = endUs,
            totalDurationUs = totalDurationUs,
            movingDurationUs = speedAcc.movingDurationUs,
            distanceKm = resolvedDistanceKm,
            gpsDistanceKm = gpsDistKm,
            odometerDeltaKm = odoDeltaKm,
            topSpeedKmh = speedAcc.topGpsKmh ?: speedAcc.topClusterKmh,
            avgSpeedKmh = avgSpd,
            movingAvgSpeedKmh = movingAvgSpd,
            topGpsSpeedKmh = speedAcc.topGpsKmh,
            topClusterSpeedKmh = speedAcc.topClusterKmh,
            elevation = elevation,
            maxRpm = engineAcc.maxRpm,
            avgRpm = engineAcc.avgRpm,
            maxThrottlePct = engineAcc.maxThrottlePct,
            maxEngineTempC = engineAcc.maxEngineTempC,
            chartPoints = points,
            maxAccelMps2 = extra.maxAccelMps2,
            maxBrakingMps2 = extra.maxBrakingMps2,
            bestZeroTo60Sec = extra.bestZeroTo60Sec,
            minBatteryV = extra.minBatteryV,
            maxBatteryV = extra.maxBatteryV,
            mapHighlights = extra.highlights,
        )
    }

    /** Instantaneous playhead readout at [tUs] across GPS, fused altitude, and motorcycle signals. */
    fun sampleAt(
        timeline: TripTimeline,
        elevation: FusedElevationProfile,
        tUs: Long,
    ): SummaryInstantSample {
        val sigs = CatalogSignals.resolve(timeline.catalog)
        return samplePoint(timeline, elevation, sigs, tUs)
    }

    private fun buildChartSeries(
        timeline: TripTimeline,
        elevation: FusedElevationProfile,
        sigs: CatalogSignals,
        startUs: Long,
        endUs: Long,
    ): List<SummaryInstantSample> {
        val span = endUs - startUs
        if (span <= 0L) {
            return listOf(samplePoint(timeline, elevation, sigs, startUs))
        }
        val stepUs = max(MIN_SAMPLE_STEP_US, span / MAX_CHART_POINTS)
        val out = ArrayList<SummaryInstantSample>(MAX_CHART_POINTS + 2)
        var t = startUs
        while (t < endUs) {
            out += samplePoint(timeline, elevation, sigs, t)
            t += stepUs
        }
        out += samplePoint(timeline, elevation, sigs, endUs)
        return out
    }

    private fun samplePoint(
        timeline: TripTimeline,
        elevation: FusedElevationProfile,
        sigs: CatalogSignals,
        tUs: Long,
    ): SummaryInstantSample {
        val gpsSpd = timeline.valueAt(PhoneGpsSignals.gpsSpeed, tUs)
        val clusterSpd = sigs.speed?.let { timeline.valueAt(it, tUs) }
        val alt = elevation.altitudeAt(tUs)
        val rpm = sigs.rpm?.let { timeline.valueAt(it, tUs)?.roundToInt() }
        val thr = sigs.throttle?.let { timeline.valueAt(it, tUs) }
        return SummaryInstantSample(
            tUs = tUs,
            gpsSpeedKmh = gpsSpd,
            clusterSpeedKmh = clusterSpd,
            altitudeM = alt,
            rpm = rpm,
            throttlePct = thr,
        )
    }

    private fun computeGpsDistanceKm(
        gpsRecords: List<GpsRecord>,
        startUs: Long,
        endUs: Long,
    ): Double? {
        val window = gpsRecords.filter { it.tUs in startUs..endUs }
        if (window.size < 2) return null
        var meters = 0.0
        for (i in 1 until window.size) {
            val prev = window[i - 1]
            val cur = window[i]
            if (cur.tUs - prev.tUs <= MAX_SEGMENT_GAP_US) {
                meters += GpsSpeedResolver.haversineMeters(
                    prev.latitude,
                    prev.longitude,
                    cur.latitude,
                    cur.longitude,
                )
            }
        }
        return meters / METERS_PER_KM
    }

    private fun computeOdometerDeltaKm(
        timeline: TripTimeline,
        odoSignal: SignalDef?,
        startUs: Long,
        endUs: Long,
    ): Double? {
        if (odoSignal == null || !timeline.hasSamples(odoSignal.id) || endUs <= startUs) return null
        val step = max(MIN_SAMPLE_STEP_US, (endUs - startUs) / MAX_CHART_POINTS)
        var firstVal: Double? = null
        var lastVal: Double? = null
        var t = startUs
        while (t <= endUs) {
            val v = timeline.valueAt(odoSignal, t)
            if (v != null && v > 0.0) {
                if (firstVal == null) firstVal = v
                lastVal = v
            }
            if (t == endUs) break
            t = (t + step).coerceAtMost(endUs)
        }
        val a = firstVal
        val b = lastVal
        return if (a != null && b != null && b >= a) b - a else null
    }

    private class SpeedAccumulation(
        val topGpsKmh: Double?,
        val topClusterKmh: Double?,
        val meanSampleSpeedKmh: Double?,
        val movingDurationUs: Long,
        val integratedDistanceKm: Double,
        val hasAnySpeed: Boolean,
    )

    private fun accumulateSpeedAndMotion(points: List<SummaryInstantSample>): SpeedAccumulation {
        var topGps: Double? = null
        var topCluster: Double? = null
        var sumSpd = 0.0
        var spdCount = 0
        var movingUs = 0L
        var integratedKm = 0.0

        for (i in points.indices) {
            val p = points[i]
            p.gpsSpeedKmh?.let { topGps = max(topGps ?: it, it) }
            p.clusterSpeedKmh?.let { topCluster = max(topCluster ?: it, it) }
            val eff = p.effectiveSpeedKmh
            if (eff != null) {
                sumSpd += eff
                spdCount++
            }
            if (i > 0) {
                val prev = points[i - 1]
                val dtUs = (p.tUs - prev.tUs).coerceAtLeast(0L)
                val segSpd = ((prev.effectiveSpeedKmh ?: 0.0) + (eff ?: 0.0)) * HALF
                if (dtUs <= MAX_SEGMENT_GAP_US && segSpd >= MOVING_THRESHOLD_KMH) {
                    movingUs += dtUs
                    integratedKm += segSpd * (dtUs.toDouble() / MICROS_PER_HOUR)
                }
            }
        }
        return SpeedAccumulation(
            topGpsKmh = topGps,
            topClusterKmh = topCluster,
            meanSampleSpeedKmh = if (spdCount > 0) sumSpd / spdCount else null,
            movingDurationUs = movingUs,
            integratedDistanceKm = integratedKm,
            hasAnySpeed = spdCount > 0,
        )
    }

    private class EngineAccumulation(
        val maxRpm: Int?,
        val avgRpm: Int?,
        val maxThrottlePct: Double?,
        val maxEngineTempC: Int?,
    )

    private fun accumulateEnginePeaks(
        timeline: TripTimeline,
        sigs: CatalogSignals,
        points: List<SummaryInstantSample>,
    ): EngineAccumulation {
        var maxRpm: Int? = null
        var sumRpm = 0L
        var rpmCount = 0
        var maxThr: Double? = null
        var maxTemp: Int? = null

        for (p in points) {
            p.rpm?.takeIf { it > 0 }?.let { r ->
                maxRpm = max(maxRpm ?: r, r)
                sumRpm += r
                rpmCount++
            }
            p.throttlePct?.let { th ->
                maxThr = max(maxThr ?: th, th)
            }
            sigs.engineTemp?.let { tempSig ->
                timeline.valueAt(tempSig, p.tUs)?.roundToInt()?.let { tc ->
                    maxTemp = max(maxTemp ?: tc, tc)
                }
            }
        }
        return EngineAccumulation(
            maxRpm = maxRpm,
            avgRpm = if (rpmCount > 0) (sumRpm / rpmCount).toInt() else null,
            maxThrottlePct = maxThr,
            maxEngineTempC = maxTemp,
        )
    }

    private class CatalogSignals(
        val speed: SignalDef?,
        val odometer: SignalDef?,
        val rpm: SignalDef?,
        val throttle: SignalDef?,
        val engineTemp: SignalDef?,
    ) {
        companion object {
            fun resolve(catalog: SignalCatalog?): CatalogSignals {
                if (catalog == null) return CatalogSignals(null, null, null, null, null)
                val all = catalog.signals
                return CatalogSignals(
                    speed = all.firstOrNull { it.id.endsWith(".10.speed") || it.id.endsWith(".speed") },
                    odometer = all.firstOrNull { it.id.endsWith(".odometer") },
                    rpm = all.firstOrNull { it.id.endsWith(".rpm") },
                    throttle = all.firstOrNull { it.id.endsWith(".throttle") },
                    engineTemp = all.firstOrNull { it.id.endsWith(".18.engine_temp") }
                        ?: all.firstOrNull { it.id.endsWith(".engine_temp") },
                )
            }
        }
    }
}
