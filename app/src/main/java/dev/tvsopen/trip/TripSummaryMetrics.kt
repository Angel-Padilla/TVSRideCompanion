package dev.tvsopen.trip

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Formatted display payload for a single configurable summary tile or secondary chip. */
data class FormattedSummaryStat(
    val label: String,
    val value: String,
    val subtitle: String,
    val compactValue: String = value,
    val hasData: Boolean = true,
)

/**
 * Non-realtime aggregate metrics selectable for each Trip Summary primary tile
 * (`2×2` grid) or secondary compact chip (`3` slots).
 */
@Suppress("TooManyFunctions") // self-contained metric catalog with focused per-group formatting helpers
enum class SummaryStatMetric(val id: String, val label: String) {
    DISTANCE("distance", "Distance"),
    TOP_SPEED("top_speed", "Top speed"),
    AVG_SPEED("avg_speed", "Avg speed"),
    MOVING_AVG_SPEED("moving_avg_speed", "Moving avg"),
    ELEVATION_GAIN_LOSS("elevation", "Elevation +/-"),
    HIGHEST_ALTITUDE("highest_alt", "Highest point"),
    LOWEST_ALTITUDE("lowest_alt", "Lowest point"),
    DURATION("duration", "Duration"),
    MOVING_DURATION("moving_duration", "Moving time"),
    MAX_ACCEL("max_accel", "Top accel"),
    MAX_BRAKING("max_braking", "Hard braking"),
    PEAK_RPM("peak_rpm", "Peak RPM"),
    AVG_RPM("avg_rpm", "Avg RPM"),
    MAX_THROTTLE("max_throttle", "Max throttle"),
    MAX_ENGINE_TEMP("max_engine_temp", "Max engine temp"),
    BEST_ZERO_TO_60("zero_to_60", "Best 0-60 km/h"),
    BATTERY_RANGE("battery_range", "Battery V"),
    NONE("none", "Hidden"),
    ;

    fun format(analytics: TripAnalytics): FormattedSummaryStat = when (this) {
        DISTANCE, TOP_SPEED, AVG_SPEED, MOVING_AVG_SPEED -> formatDistanceAndSpeed(this, analytics)
        DURATION, MOVING_DURATION, MAX_ACCEL, MAX_BRAKING -> formatDurationAndAccel(this, analytics)
        ELEVATION_GAIN_LOSS, HIGHEST_ALTITUDE, LOWEST_ALTITUDE -> formatElevation(this, analytics.elevation)
        PEAK_RPM, AVG_RPM, MAX_THROTTLE -> formatRpmAndThrottle(this, analytics)
        else -> formatTempPullAndBattery(this, analytics)
    }

    companion object {
        private const val MICROS_PER_SECOND = 1_000_000L
        private const val SECONDS_PER_MIN = 60L
        private const val SECONDS_PER_HOUR = 3_600L
        private const val PERCENT_SCALE = 100.0
        private const val STANDARD_GRAVITY_MPS2 = 9.80665

        fun fromIdOrName(raw: String?): SummaryStatMetric {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: NONE
        }

        private fun formatDistanceAndSpeed(metric: SummaryStatMetric, a: TripAnalytics): FormattedSummaryStat =
            when (metric) {
                DISTANCE -> FormattedSummaryStat(
                    label = "Distance",
                    value = String.format(Locale.ROOT, "%.2f km", a.distanceKm),
                    subtitle = "${formatDurationClock(a.movingDurationUs)} moving",
                    hasData = a.distanceKm > 0.0,
                )
                TOP_SPEED -> formatSpeedTile(
                    label = "Top speed",
                    primaryKmh = a.topSpeedKmh,
                    subKmh = a.topClusterSpeedKmh,
                    subPattern = "Cluster %.0f km/h",
                    fallbackSub = "Ground speed",
                )
                AVG_SPEED -> formatSpeedTile(
                    label = "Avg speed",
                    primaryKmh = a.avgSpeedKmh,
                    subKmh = a.movingAvgSpeedKmh,
                    subPattern = "Moving %.1f km/h",
                    fallbackSub = "Overall avg",
                )
                else -> formatSpeedTile(
                    label = "Moving avg",
                    primaryKmh = a.movingAvgSpeedKmh,
                    subKmh = a.avgSpeedKmh,
                    subPattern = "Overall %.1f km/h",
                    fallbackSub = "Moving speed",
                )
            }

        private fun formatSpeedTile(
            label: String,
            primaryKmh: Double?,
            subKmh: Double?,
            subPattern: String,
            fallbackSub: String,
        ): FormattedSummaryStat = FormattedSummaryStat(
            label = label,
            value = primaryKmh?.let { String.format(Locale.ROOT, "%.1f km/h", it) } ?: "—",
            subtitle = subKmh?.let { String.format(Locale.ROOT, subPattern, it) } ?: fallbackSub,
            hasData = primaryKmh != null,
        )

        private fun formatDurationAndAccel(metric: SummaryStatMetric, a: TripAnalytics): FormattedSummaryStat =
            when (metric) {
                DURATION -> FormattedSummaryStat(
                    label = "Duration",
                    value = formatDurationClock(a.totalDurationUs),
                    subtitle = "${formatDurationClock(a.movingDurationUs)} moving",
                    hasData = a.totalDurationUs > 0L,
                )
                MOVING_DURATION -> {
                    val pct = if (a.totalDurationUs > 0L) {
                        (a.movingDurationUs.toDouble() / a.totalDurationUs.toDouble() * PERCENT_SCALE).roundToInt()
                    } else {
                        0
                    }
                    FormattedSummaryStat(
                        label = "Moving time",
                        value = formatDurationClock(a.movingDurationUs),
                        subtitle = "$pct% of trip",
                        hasData = a.movingDurationUs > 0L,
                    )
                }
                MAX_ACCEL -> formatAccelStat("Top accel", a.maxAccelMps2, signedPrefix = "+")
                else -> formatAccelStat("Hard braking", a.maxBrakingMps2?.let { -abs(it) }, signedPrefix = "")
            }

        private fun formatElevation(
            metric: SummaryStatMetric,
            elev: FusedElevationProfile,
        ): FormattedSummaryStat = when (metric) {
            ELEVATION_GAIN_LOSS -> {
                val rangeSub = formatAltSpanOrSource(elev)
                FormattedSummaryStat(
                    label = "Elevation",
                    value = String.format(Locale.ROOT, "+%.0f m / -%.0f m", elev.gainM, elev.lossM),
                    subtitle = rangeSub,
                    compactValue = String.format(Locale.ROOT, "+%.0f/-%.0fm", elev.gainM, elev.lossM),
                    hasData = elev.samples.isNotEmpty(),
                )
            }
            HIGHEST_ALTITUDE -> formatAltExtreme(
                label = "Highest point",
                mainM = elev.maxAltitudeM,
                subPattern = "Low %.0f m",
                otherM = elev.minAltitudeM,
                fallbackSub = elev.source.label,
            )
            else -> formatAltExtreme(
                label = "Lowest point",
                mainM = elev.minAltitudeM,
                subPattern = "High %.0f m",
                otherM = elev.maxAltitudeM,
                fallbackSub = elev.source.label,
            )
        }

        private fun formatAltSpanOrSource(elev: FusedElevationProfile): String {
            val lo = elev.minAltitudeM
            val hi = elev.maxAltitudeM
            return if (lo != null && hi != null) {
                String.format(Locale.ROOT, "%.0f–%.0f m", lo, hi)
            } else {
                elev.source.label
            }
        }

        private fun formatAltExtreme(
            label: String,
            mainM: Double?,
            subPattern: String,
            otherM: Double?,
            fallbackSub: String,
        ): FormattedSummaryStat = FormattedSummaryStat(
            label = label,
            value = mainM?.let { String.format(Locale.ROOT, "%.0f m", it) } ?: "—",
            subtitle = otherM?.let { String.format(Locale.ROOT, subPattern, it) } ?: fallbackSub,
            hasData = mainM != null,
        )

        private fun formatRpmAndThrottle(metric: SummaryStatMetric, a: TripAnalytics): FormattedSummaryStat =
            when (metric) {
                PEAK_RPM -> formatRpmTile("Peak RPM", a.maxRpm, a.avgRpm, "Avg", "Engine peak")
                AVG_RPM -> formatRpmTile("Avg RPM", a.avgRpm, a.maxRpm, "Peak", "Engine avg")
                else -> FormattedSummaryStat(
                    label = "Throttle",
                    value = a.maxThrottlePct?.let { String.format(Locale.ROOT, "%.0f%%", it) } ?: "—",
                    subtitle = "Peak opening",
                    hasData = a.maxThrottlePct != null,
                )
            }

        private fun formatRpmTile(
            label: String,
            primaryRpm: Int?,
            secondaryRpm: Int?,
            secondaryPrefix: String,
            fallbackSub: String,
        ): FormattedSummaryStat = FormattedSummaryStat(
            label = label,
            value = primaryRpm?.let { "$it rpm" } ?: "—",
            subtitle = secondaryRpm?.let { "$secondaryPrefix $it rpm" } ?: fallbackSub,
            compactValue = primaryRpm?.toString() ?: "—",
            hasData = primaryRpm != null,
        )

        private fun formatTempPullAndBattery(metric: SummaryStatMetric, a: TripAnalytics): FormattedSummaryStat =
            when (metric) {
                MAX_ENGINE_TEMP -> FormattedSummaryStat(
                    label = "Max Temp",
                    value = a.maxEngineTempC?.let { "$it°C" } ?: "—",
                    subtitle = "Peak engine temp",
                    hasData = a.maxEngineTempC != null,
                )
                BEST_ZERO_TO_60 -> FormattedSummaryStat(
                    label = "0-60 km/h",
                    value = a.bestZeroTo60Sec?.let { String.format(Locale.ROOT, "%.1f s", it) } ?: "—",
                    subtitle = "Best pull",
                    hasData = a.bestZeroTo60Sec != null,
                )
                BATTERY_RANGE -> formatBatteryStat(a)
                NONE -> FormattedSummaryStat(label = "", value = "", subtitle = "", hasData = false)
                else -> FormattedSummaryStat(metric.label, "—", "", hasData = false)
            }

        private fun formatAccelStat(label: String, mps2: Double?, signedPrefix: String): FormattedSummaryStat {
            val formatted = mps2?.let { String.format(Locale.ROOT, "%s%.1f m/s²", signedPrefix, it) } ?: "—"
            val gSub = mps2?.let {
                String.format(Locale.ROOT, "%.2f g", abs(it) / STANDARD_GRAVITY_MPS2)
            } ?: "Longitudinal"
            return FormattedSummaryStat(
                label = label,
                value = formatted,
                subtitle = gSub,
                hasData = mps2 != null,
            )
        }

        private fun formatBatteryStat(a: TripAnalytics): FormattedSummaryStat {
            val lo = a.minBatteryV
            val hi = a.maxBatteryV
            val value = if (lo != null && hi != null) {
                String.format(Locale.ROOT, "%.1f–%.1f V", lo, hi)
            } else {
                "—"
            }
            return FormattedSummaryStat(
                label = "Battery",
                value = value,
                subtitle = "Min / Max V",
                hasData = lo != null && hi != null,
            )
        }

        internal fun formatDurationClock(durationUs: Long): String {
            val sec = (durationUs.coerceAtLeast(0L)) / MICROS_PER_SECOND
            val h = sec / SECONDS_PER_HOUR
            val m = (sec % SECONDS_PER_HOUR) / SECONDS_PER_MIN
            val s = sec % SECONDS_PER_MIN
            return if (h > 0L) {
                String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.ROOT, "%02d:%02d", m, s)
            }
        }
    }
}

/** Optional landmark pins that can be highlighted directly on the GPS route map. */
enum class MapHighlightKind(
    val id: String,
    val label: String,
    val shortTag: String,
    val accentArgb: Int,
) {
    TOP_SPEED("top_speed", "Top speed", "TOP", 0xFF00D4FF.toInt()),
    MAX_ACCEL("max_accel", "Top accel", "ACC", 0xFF22C55E.toInt()),
    MAX_BRAKING("max_braking", "Hard braking", "BRK", 0xFFEF4444.toInt()),
    HIGHEST_POINT("highest_point", "Highest point", "HI", 0xFF38BDF8.toInt()),
    LOWEST_POINT("lowest_point", "Lowest point", "LO", 0xFFA78BFA.toInt()),
    PEAK_RPM("peak_rpm", "Peak RPM", "RPM", 0xFFF59E0B.toInt()),
    ;

    companion object {
        fun fromIdOrName(raw: String?): MapHighlightKind? {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            }
        }
    }
}

/** Georeferenced route highlight pin along [TripGpsTrack]. */
data class MapHighlightPoint(
    val kind: MapHighlightKind,
    val tUs: Long,
    val latitude: Double,
    val longitude: Double,
    val eastM: Float,
    val northM: Float,
    val badgeText: String,
)

/** Kinematics + map highlight extraction result over a trip window. */
internal data class TripKinematicsAndHighlights(
    val maxAccelMps2: Double?,
    val maxBrakingMps2: Double?,
    val bestZeroTo60Sec: Double?,
    val minBatteryV: Double?,
    val maxBatteryV: Double?,
    val highlights: List<MapHighlightPoint>,
)

/**
 * Extracts longitudinal acceleration/braking peaks (using a jitter-resistant 1.5s–4s
 * speed chord), extra motorcycle aggregates (`0-60 km/h`, battery voltage range), and
 * georeferenced [MapHighlightPoint] pins along [TripTimeline.gpsTrack].
 */
@Suppress("TooManyFunctions") // cohesive kinematics and GPS route highlight pin detector
internal object TripMapHighlightDetector {
    private const val MIN_ACCEL_WINDOW_US = 1_200_000L
    private const val TARGET_ACCEL_WINDOW_US = 2_000_000L
    private const val MAX_ACCEL_WINDOW_US = 4_500_000L
    private const val KMH_TO_MPS = 1.0 / 3.6
    private const val MICROS_PER_SEC = 1_000_000.0
    private const val MAX_PLAUSIBLE_MPS2 = 13.5
    private const val MIN_SIGNIFICANT_MPS2 = 0.35
    private const val MIN_HIGHLIGHT_SPEED_KMH = 2.0
    private const val MIN_ELEVATION_DIFF_M = 2.0
    private const val ZERO_START_CEIL_KMH = 4.0
    private const val SIXTY_TARGET_KMH = 60.0
    private const val MAX_PULL_WINDOW_US = 25_000_000L
    private const val MIN_VALID_PULL_SEC = 0.5
    private const val MIN_VALID_VOLTS = 1.0
    private const val SCAN_STEPS = 240
    private const val MIN_SCAN_STEP_US = 250_000L

    fun detectForTimeline(timeline: TripTimeline): List<MapHighlightPoint> {
        val endUs = timeline.endUs.coerceAtLeast(0L)
        val elevation = BaroAltitudeFuser.fuse(timeline.baroRecords, timeline.gpsRecords, 0L, endUs)
        return analyzeWindow(timeline, 0L, endUs, elevation).highlights
    }

    fun analyzeWindow(
        timeline: TripTimeline,
        startUs: Long,
        endUs: Long,
        elevation: FusedElevationProfile,
    ): TripKinematicsAndHighlights {
        val series = buildSpeedTimeSamples(timeline, startUs, endUs)
        val accelPeaks = findAccelAndBrakingPeaks(series)
        val pull0To60 = resolveBestZeroTo60(timeline, series, startUs, endUs)
        val (minBat, maxBat) = resolveBatteryRange(timeline, startUs, endUs)
        val pins = buildHighlightPins(timeline, series, accelPeaks, elevation, startUs, endUs)
        return TripKinematicsAndHighlights(
            maxAccelMps2 = accelPeaks.maxAccelMps2,
            maxBrakingMps2 = accelPeaks.maxBrakingMps2,
            bestZeroTo60Sec = pull0To60,
            minBatteryV = minBat,
            maxBatteryV = maxBat,
            highlights = pins,
        )
    }

    private data class TimedSpeed(val tUs: Long, val speedKmh: Double)

    private data class AccelPeaks(
        val maxAccelMps2: Double?,
        val maxAccelAtUs: Long?,
        val maxBrakingMps2: Double?,
        val maxBrakingAtUs: Long?,
    )

    private fun buildSpeedTimeSamples(
        timeline: TripTimeline,
        startUs: Long,
        endUs: Long,
    ): List<TimedSpeed> {
        val gpsWindow = timeline.gpsRecords.filter { it.tUs in startUs..endUs && it.speedMps != null }
        val clusterSpd = timeline.catalog?.signals?.firstOrNull {
            it.id.endsWith(".10.speed") || it.id.endsWith(".speed")
        }
        return when {
            gpsWindow.size >= 2 ->
                gpsWindow.map { TimedSpeed(it.tUs, (it.speedMps ?: 0f) * GpsSpeedResolver.MPS_TO_KMH) }
            clusterSpd == null || endUs <= startUs -> emptyList()
            else -> {
                val step = max(MIN_SCAN_STEP_US, (endUs - startUs) / SCAN_STEPS)
                val out = ArrayList<TimedSpeed>()
                var t = startUs
                while (t <= endUs) {
                    timeline.valueAt(clusterSpd, t)?.let { out += TimedSpeed(t, it) }
                    if (t == endUs) break
                    t = (t + step).coerceAtMost(endUs)
                }
                out
            }
        }
    }

    private fun findAccelAndBrakingPeaks(samples: List<TimedSpeed>): AccelPeaks {
        var bestAccel: Double? = null
        var bestAccelT: Long? = null
        var bestBrake: Double? = null
        var bestBrakeT: Long? = null
        var j = 0
        for (i in samples.indices) {
            val s0 = samples[i]
            while (j < samples.lastIndex && samples[j].tUs - s0.tUs < TARGET_ACCEL_WINDOW_US) {
                j++
            }
            val s1 = samples[j]
            val dtUs = s1.tUs - s0.tUs
            if (dtUs in MIN_ACCEL_WINDOW_US..MAX_ACCEL_WINDOW_US) {
                val dvMps = (s1.speedKmh - s0.speedKmh) * KMH_TO_MPS
                val aMps2 = dvMps / (dtUs.toDouble() / MICROS_PER_SEC)
                val midUs = s0.tUs + dtUs / 2L
                if (aMps2 in MIN_SIGNIFICANT_MPS2..MAX_PLAUSIBLE_MPS2 && (bestAccel == null || aMps2 > bestAccel)) {
                    bestAccel = aMps2
                    bestAccelT = midUs
                }
                val decel = -aMps2
                if (decel in MIN_SIGNIFICANT_MPS2..MAX_PLAUSIBLE_MPS2 && (bestBrake == null || decel > bestBrake)) {
                    bestBrake = decel
                    bestBrakeT = midUs
                }
            }
        }
        return AccelPeaks(bestAccel, bestAccelT, bestBrake, bestBrakeT)
    }

    private fun resolveBestZeroTo60(
        timeline: TripTimeline,
        samples: List<TimedSpeed>,
        startUs: Long,
        endUs: Long,
    ): Double? {
        val fromCluster = scanClusterZeroTo60(timeline, startUs, endUs)
        val fromCurve = scanCurveZeroTo60(samples)
        return when {
            fromCluster != null && fromCurve != null -> min(fromCluster, fromCurve)
            else -> fromCluster ?: fromCurve
        }
    }

    private fun scanClusterZeroTo60(timeline: TripTimeline, startUs: Long, endUs: Long): Double? {
        val clusterSig = timeline.catalog?.signals?.firstOrNull { it.id.endsWith(".zero_to_60") }
        if (clusterSig == null || !timeline.hasSamples(clusterSig.id) || endUs <= startUs) return null
        val step = max(MIN_SCAN_STEP_US, (endUs - startUs) / SCAN_STEPS)
        var bestSec: Double? = null
        var t = startUs
        while (t <= endUs) {
            val v = timeline.valueAt(clusterSig, t)
            if (v != null && v > MIN_VALID_PULL_SEC) bestSec = min(bestSec ?: v, v)
            if (t == endUs) break
            t = (t + step).coerceAtMost(endUs)
        }
        return bestSec
    }

    private fun scanCurveZeroTo60(samples: List<TimedSpeed>): Double? {
        var bestSec: Double? = null
        var launchStartUs: Long? = null
        for (s in samples) {
            if (s.speedKmh <= ZERO_START_CEIL_KMH) {
                launchStartUs = s.tUs
            } else if (launchStartUs != null && s.speedKmh >= SIXTY_TARGET_KMH) {
                val pullUs = s.tUs - launchStartUs
                if (pullUs in MIN_ACCEL_WINDOW_US..MAX_PULL_WINDOW_US) {
                    val pullSec = pullUs.toDouble() / MICROS_PER_SEC
                    bestSec = min(bestSec ?: pullSec, pullSec)
                }
                launchStartUs = null
            }
        }
        return bestSec
    }

    private fun resolveBatteryRange(
        timeline: TripTimeline,
        startUs: Long,
        endUs: Long,
    ): Pair<Double?, Double?> {
        val batSig = timeline.catalog?.signals?.firstOrNull { it.id.endsWith(".battery_voltage") }
        if (batSig == null || !timeline.hasSamples(batSig.id) || endUs <= startUs) return null to null
        val step = max(MIN_SCAN_STEP_US, (endUs - startUs) / SCAN_STEPS)
        var lo: Double? = null
        var hi: Double? = null
        var t = startUs
        while (t <= endUs) {
            val v = timeline.valueAt(batSig, t)
            if (v != null && v > MIN_VALID_VOLTS) {
                lo = min(lo ?: v, v)
                hi = max(hi ?: v, v)
            }
            if (t == endUs) break
            t = (t + step).coerceAtMost(endUs)
        }
        return lo to hi
    }

    @Suppress("LongParameterList") // resolves GPS-located pins for top speed, accel, braking, altitude, and peak RPM
    private fun buildHighlightPins(
        timeline: TripTimeline,
        speedSamples: List<TimedSpeed>,
        accelPeaks: AccelPeaks,
        elevation: FusedElevationProfile,
        startUs: Long,
        endUs: Long,
    ): List<MapHighlightPoint> {
        val track = timeline.gpsTrack
        if (track.isEmpty) return emptyList()
        val pins = ArrayList<MapHighlightPoint>(MapHighlightKind.entries.size)

        speedSamples
            .filter { it.speedKmh >= MIN_HIGHLIGHT_SPEED_KMH }
            .maxByOrNull { it.speedKmh }
            ?.let { top ->
                val text = String.format(Locale.ROOT, "TOP %.0f km/h", top.speedKmh)
                pinAt(track, MapHighlightKind.TOP_SPEED, top.tUs, text)?.let(pins::add)
            }

        if (accelPeaks.maxAccelMps2 != null && accelPeaks.maxAccelAtUs != null) {
            val text = String.format(Locale.ROOT, "ACC +%.1f m/s²", accelPeaks.maxAccelMps2)
            pinAt(track, MapHighlightKind.MAX_ACCEL, accelPeaks.maxAccelAtUs, text)?.let(pins::add)
        }
        if (accelPeaks.maxBrakingMps2 != null && accelPeaks.maxBrakingAtUs != null) {
            val text = String.format(Locale.ROOT, "BRK -%.1f m/s²", accelPeaks.maxBrakingMps2)
            pinAt(track, MapHighlightKind.MAX_BRAKING, accelPeaks.maxBrakingAtUs, text)?.let(pins::add)
        }

        addAltitudeHighlightPins(track, elevation, pins)
        addPeakRpmHighlightPin(timeline, track, startUs, endUs, pins)
        return pins
    }

    private fun addAltitudeHighlightPins(
        track: TripGpsTrack,
        elevation: FusedElevationProfile,
        out: MutableList<MapHighlightPoint>,
    ) {
        if (elevation.samples.isEmpty()) return
        val hi = elevation.samples.maxByOrNull { it.altitudeM }
        val lo = elevation.samples.minByOrNull { it.altitudeM }
        if (hi != null) {
            val text = String.format(Locale.ROOT, "HI %.0f m", hi.altitudeM)
            pinAt(track, MapHighlightKind.HIGHEST_POINT, hi.tUs, text)?.let(out::add)
        }
        if (lo != null && (hi == null || hi.altitudeM - lo.altitudeM >= MIN_ELEVATION_DIFF_M)) {
            val text = String.format(Locale.ROOT, "LO %.0f m", lo.altitudeM)
            pinAt(track, MapHighlightKind.LOWEST_POINT, lo.tUs, text)?.let(out::add)
        }
    }

    private fun addPeakRpmHighlightPin(
        timeline: TripTimeline,
        track: TripGpsTrack,
        startUs: Long,
        endUs: Long,
        out: MutableList<MapHighlightPoint>,
    ) {
        val rpmSig = timeline.catalog?.signals?.firstOrNull { it.id.endsWith(".rpm") } ?: return
        if (!timeline.hasSamples(rpmSig.id) || endUs <= startUs) return
        val step = max(MIN_SCAN_STEP_US, (endUs - startUs) / SCAN_STEPS)
        var bestRpm = 0
        var bestT = startUs
        var t = startUs
        while (t <= endUs) {
            val r = timeline.valueAt(rpmSig, t)?.roundToInt() ?: 0
            if (r > bestRpm) {
                bestRpm = r
                bestT = t
            }
            if (t == endUs) break
            t = (t + step).coerceAtMost(endUs)
        }
        if (bestRpm > 0) {
            pinAt(track, MapHighlightKind.PEAK_RPM, bestT, "RPM $bestRpm")?.let(out::add)
        }
    }

    private fun pinAt(
        track: TripGpsTrack,
        kind: MapHighlightKind,
        tUs: Long,
        badgeText: String,
    ): MapHighlightPoint? {
        val pose = track.poseAt(tUs)
        if (pose != null) {
            return MapHighlightPoint(
                kind = kind,
                tUs = tUs,
                latitude = pose.latitude,
                longitude = pose.longitude,
                eastM = pose.eastM,
                northM = pose.northM,
                badgeText = badgeText,
            )
        }
        val nearest = track.nodes.minByOrNull { abs(it.tUs - tUs) }
            ?.takeIf { abs(it.tUs - tUs) <= PhoneGpsSignals.GPS_MAX_HOLD_US }
        return nearest?.let {
            MapHighlightPoint(
                kind = kind,
                tUs = it.tUs,
                latitude = it.latitude,
                longitude = it.longitude,
                eastM = it.eastM,
                northM = it.northM,
                badgeText = badgeText,
            )
        }
    }
}
