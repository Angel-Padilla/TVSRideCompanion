package dev.tvsopen.trip

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import dev.tvsopen.log.Log
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Source of altitude data used to compute a trip's elevation profile. */
enum class AltitudeSource(val label: String) {
    FUSED_BARO_GPS("Barometer + GPS"),
    BARO_ONLY("Barometer"),
    GPS_ONLY("GPS"),
    NONE("Unavailable"),
}

/** One resolved altitude sample along a trip's monotonic journal timeline. */
data class AltitudeSample(
    val tUs: Long,
    val altitudeM: Double,
)

/** Summary statistics and time-indexed altitude profile fused from barometer and GPS fixes. */
data class FusedElevationProfile(
    val source: AltitudeSource,
    val samples: List<AltitudeSample>,
    val minAltitudeM: Double?,
    val maxAltitudeM: Double?,
    val startAltitudeM: Double?,
    val endAltitudeM: Double?,
    val gainM: Double,
    val lossM: Double,
) {
    /** Sample-and-hold / linearly interpolated altitude in meters at journal time [tUs]. */
    fun altitudeAt(tUs: Long): Double? = when {
        samples.isEmpty() -> null
        tUs <= samples.first().tUs -> samples.first().altitudeM
        tUs >= samples.last().tUs -> samples.last().altitudeM
        else -> interpolateBetweenSamples(tUs)
    }

    private fun interpolateBetweenSamples(tUs: Long): Double {
        var lo = 0
        var hi = samples.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (samples[mid].tUs <= tUs) lo = mid + 1 else hi = mid
        }
        val idx = (lo - 1).coerceAtLeast(0)
        val a = samples[idx]
        val b = samples.getOrNull(idx + 1)
        return if (b == null) {
            a.altitudeM
        } else {
            val span = (b.tUs - a.tUs).coerceAtLeast(1L)
            val frac = ((tUs - a.tUs).toDouble() / span.toDouble()).coerceIn(0.0, 1.0)
            a.altitudeM + (b.altitudeM - a.altitudeM) * frac
        }
    }
}

/**
 * Pure JVM barometer + GNSS altitude fuser.
 *
 * Uses the international barometric formula for high-precision (~0.15 m) relative
 * elevation changes while anchoring absolute altitude to accurate GNSS fixes so
 * weather-pressure drift never skews multi-hour rides and GNSS vertical multipath
 * jitter never inflates total ascent.
 */
object BaroAltitudeFuser {
    const val MIN_VALID_PRESSURE_HPA = 300f
    const val MAX_VALID_PRESSURE_HPA = 1_150f
    const val STANDARD_SEA_LEVEL_HPA = 1_013.25
    private const val HYPSOMETRIC_SCALE_M = 44_330.0
    private const val HYPSOMETRIC_EXP = 1.0 / 5.255
    private const val MAX_ANCHOR_GPS_ACC_M = 28f
    private const val OFFSET_EMA_ALPHA = 0.08
    private const val BARO_SMOOTH_ALPHA = 0.35
    private const val GPS_SMOOTH_ALPHA = 0.25
    private const val BARO_GAIN_HYSTERESIS_M = 1.5
    private const val GPS_GAIN_HYSTERESIS_M = 4.5

    fun isPlausiblePressure(hpa: Float): Boolean =
        hpa.isFinite() && hpa in MIN_VALID_PRESSURE_HPA..MAX_VALID_PRESSURE_HPA

    /** Standard ISA pressure altitude in meters above 1013.25 hPa sea-level reference. */
    fun pressureToIsaAltitudeM(pressureHpa: Float, seaLevelHpa: Double = STANDARD_SEA_LEVEL_HPA): Double {
        val ratio = (pressureHpa.toDouble() / seaLevelHpa).coerceAtLeast(MIN_PRESSURE_RATIO)
        return HYPSOMETRIC_SCALE_M * (1.0 - ratio.pow(HYPSOMETRIC_EXP))
    }

    /** Build an elevation profile over optional `[startUs, endUs]` bounds. */
    fun fuse(
        baroRecords: List<BaroRecord>,
        gpsRecords: List<GpsRecord>,
        startUs: Long = 0L,
        endUs: Long = Long.MAX_VALUE,
    ): FusedElevationProfile {
        val baroInWindow = baroRecords.filter { it.tUs in startUs..endUs && isPlausiblePressure(it.pressureHpa) }
        val gpsWithAlt = gpsRecords.filter {
            it.tUs in startUs..endUs && it.altitudeM != null && it.altitudeM.isFinite()
        }
        return when {
            baroInWindow.isNotEmpty() && gpsWithAlt.isNotEmpty() ->
                buildFusedBaroGps(baroInWindow, gpsWithAlt)
            baroInWindow.isNotEmpty() ->
                buildBaroOnly(baroInWindow)
            gpsWithAlt.isNotEmpty() ->
                buildGpsOnly(gpsWithAlt)
            else -> FusedElevationProfile(
                source = AltitudeSource.NONE,
                samples = emptyList(),
                minAltitudeM = null,
                maxAltitudeM = null,
                startAltitudeM = null,
                endAltitudeM = null,
                gainM = 0.0,
                lossM = 0.0,
            )
        }
    }

    private fun buildFusedBaroGps(
        baro: List<BaroRecord>,
        gps: List<GpsRecord>,
    ): FusedElevationProfile {
        val usableGps = gps.filter { it.accuracyM == null || it.accuracyM <= MAX_ANCHOR_GPS_ACC_M }
            .ifEmpty { gps }
        val firstBaroAlt = pressureToIsaAltitudeM(baro.first().pressureHpa)
        var offsetM = (usableGps.first().altitudeM ?: firstBaroAlt) - firstBaroAlt
        var gpsIdx = 0
        var smoothedAlt: Double? = null
        val out = ArrayList<AltitudeSample>(baro.size)
        for (b in baro) {
            val isaM = pressureToIsaAltitudeM(b.pressureHpa)
            while (gpsIdx < usableGps.size && usableGps[gpsIdx].tUs <= b.tUs) {
                val gAlt = usableGps[gpsIdx].altitudeM
                if (gAlt != null) {
                    val targetOffset = gAlt - isaM
                    offsetM += OFFSET_EMA_ALPHA * (targetOffset - offsetM)
                }
                gpsIdx++
            }
            val rawFused = isaM + offsetM
            val nextSmooth = smoothedAlt?.let { it + BARO_SMOOTH_ALPHA * (rawFused - it) } ?: rawFused
            smoothedAlt = nextSmooth
            out += AltitudeSample(b.tUs, nextSmooth)
        }
        return summarizeSamples(AltitudeSource.FUSED_BARO_GPS, out, BARO_GAIN_HYSTERESIS_M)
    }

    private fun buildBaroOnly(baro: List<BaroRecord>): FusedElevationProfile {
        var smoothed: Double? = null
        val out = ArrayList<AltitudeSample>(baro.size)
        for (b in baro) {
            val isaM = pressureToIsaAltitudeM(b.pressureHpa)
            val next = smoothed?.let { it + BARO_SMOOTH_ALPHA * (isaM - it) } ?: isaM
            smoothed = next
            out += AltitudeSample(b.tUs, next)
        }
        return summarizeSamples(AltitudeSource.BARO_ONLY, out, BARO_GAIN_HYSTERESIS_M)
    }

    private fun buildGpsOnly(gps: List<GpsRecord>): FusedElevationProfile {
        var smoothed: Double? = null
        val out = ArrayList<AltitudeSample>(gps.size)
        for (g in gps) {
            val alt = g.altitudeM ?: continue
            val next = smoothed?.let { it + GPS_SMOOTH_ALPHA * (alt - it) } ?: alt
            smoothed = next
            out += AltitudeSample(g.tUs, next)
        }
        return summarizeSamples(AltitudeSource.GPS_ONLY, out, GPS_GAIN_HYSTERESIS_M)
    }

    private fun summarizeSamples(
        source: AltitudeSource,
        samples: List<AltitudeSample>,
        hysteresisM: Double,
    ): FusedElevationProfile {
        if (samples.isEmpty()) {
            return FusedElevationProfile(source, emptyList(), null, null, null, null, 0.0, 0.0)
        }
        var minAlt = samples.first().altitudeM
        var maxAlt = minAlt
        var anchor = minAlt
        var gain = 0.0
        var loss = 0.0
        for (s in samples) {
            minAlt = min(minAlt, s.altitudeM)
            maxAlt = max(maxAlt, s.altitudeM)
            val delta = s.altitudeM - anchor
            if (abs(delta) >= hysteresisM) {
                if (delta > 0.0) gain += delta else loss += -delta
                anchor = s.altitudeM
            }
        }
        return FusedElevationProfile(
            source = source,
            samples = samples,
            minAltitudeM = minAlt,
            maxAltitudeM = maxAlt,
            startAltitudeM = samples.first().altitudeM,
            endAltitudeM = samples.last().altitudeM,
            gainM = gain,
            lossM = loss,
        )
    }

    private const val MIN_PRESSURE_RATIO = 0.05
}

/**
 * Subscribes to the phone's ambient air-pressure sensor ([Sensor.TYPE_PRESSURE])
 * while a trip recording or trip log is active, throttling callbacks to ~4 Hz
 * on the monotonic clock. Requires zero Android runtime permissions.
 */
internal class TripBarometerTracker(context: Context) {
    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val pressureSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_PRESSURE)
    private var activeListener: SensorEventListener? = null

    fun hasBarometer(): Boolean = pressureSensor != null

    fun start(minMonoNanos: Long, onSample: (monoNanos: Long, pressureHpa: Float) -> Unit): Boolean {
        stop()
        val sm = sensorManager
        val sensor = pressureSensor
        if (sm == null || sensor == null) return false
        var lastEmittedNs = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                val hpa = event?.values?.firstOrNull() ?: return
                if (!BaroAltitudeFuser.isPlausiblePressure(hpa)) return
                val nowNs = SystemClock.elapsedRealtimeNanos()
                val rawStamp = event.timestamp
                val stampNs = if (rawStamp in minMonoNanos..nowNs) rawStamp else nowNs
                if (stampNs >= minMonoNanos && stampNs - lastEmittedNs >= MIN_SAMPLE_INTERVAL_NS) {
                    lastEmittedNs = stampNs
                    onSample(stampNs, hpa)
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        return runCatching {
            val registered = sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            if (registered) activeListener = listener
            registered
        }.getOrElse { err ->
            Log.w(TAG, "could not start barometer listener: ${err.message}")
            false
        }
    }

    fun stop() {
        val listener = activeListener ?: return
        activeListener = null
        runCatching { sensorManager?.unregisterListener(listener) }
    }

    private companion object {
        const val TAG = "TripBaro"
        const val MIN_SAMPLE_INTERVAL_NS = 250_000_000L
    }
}
