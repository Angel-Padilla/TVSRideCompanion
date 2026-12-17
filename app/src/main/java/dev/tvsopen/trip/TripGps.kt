package dev.tvsopen.trip

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.tvsopen.log.Log
import dev.tvsopen.protocol.ByteRead
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.RoninU368Signals
import dev.tvsopen.protocol.SignalCatalog
import dev.tvsopen.protocol.SignalDef
import dev.tvsopen.protocol.SignalKind
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Vehicle-independent HUD signals sourced from the phone's GNSS receiver rather
 * than the motorcycle's BLE telemetry stream.
 */
object PhoneGpsSignals {
    /** Synthetic frame-family ID used to group phone GPS signals in the HUD picker. */
    const val GPS_FRAME_ID = 0x100
    const val GPS_FRAME_LABEL = "Phone GPS"
    const val GPS_SPEED_ID = "gps.speed"
    const val GPS_MINIMAP_ID = "gps.minimap"

    /** ~3.5 periods of 1 Hz GNSS fixes before marking a held reading as overdue. */
    const val GPS_FRESHNESS_MILLIS = 3_500L

    /** Maximum satellite-outage hold (10 s, e.g. overpass) before expiring GPS speed to `—`. */
    const val GPS_MAX_HOLD_US = 10_000_000L

    /**
     * Real ground speed from phone GNSS fixes, stored in `0.1 km/h` units (`scale = 0.1`)
     * and supporting `Value`, `Gauge`, `Bar`, and `Indicator` HUD presentations.
     */
    val gpsSpeed: SignalDef = SignalDef(
        id = GPS_SPEED_ID,
        frameId = GPS_FRAME_ID,
        label = "GPS speed",
        read = ByteRead.Unsigned(DUMMY_READ_OFFSET, DUMMY_READ_LEN),
        kind = SignalKind.NUMBER,
        unit = "km/h",
        scale = DECI_KMH_SCALE,
        gauge = 0.0..MAX_GAUGE_KMH,
        freshnessMillis = GPS_FRESHNESS_MILLIS,
    )

    /**
     * Synchronized HUD mini-map overlay supporting both offline vector track/radar
     * rendering and OpenStreetMap street tiles.
     */
    val gpsMiniMap: SignalDef = SignalDef(
        id = GPS_MINIMAP_ID,
        frameId = GPS_FRAME_ID,
        label = "GPS mini-map",
        read = ByteRead.Unsigned(DUMMY_READ_OFFSET, DUMMY_READ_LEN),
        kind = SignalKind.NUMBER,
        presentationOverride = setOf(Presentation.MINIMAP),
        freshnessMillis = GPS_FRESHNESS_MILLIS,
    )

    val signals: List<SignalDef> = listOf(gpsSpeed, gpsMiniMap)

    fun isGpsSignal(signalId: String): Boolean = signalId == GPS_SPEED_ID || signalId == GPS_MINIMAP_ID

    fun signal(signalId: String): SignalDef? = signals.firstOrNull { it.id == signalId }

    /** Resolve [signalId] from [catalog] first, falling back to phone GPS signals. */
    fun resolveSignal(catalog: SignalCatalog?, signalId: String): SignalDef? =
        catalog?.signal(signalId) ?: signal(signalId)

    /** Human-readable group badge for [frameId] across vehicle BLE families and Phone GPS. */
    fun frameLabel(frameId: Int): String =
        if (frameId == GPS_FRAME_ID) GPS_FRAME_LABEL else RoninU368Signals.frameLabel(frameId)

    private const val DUMMY_READ_OFFSET = 2
    private const val DUMMY_READ_LEN = 2
    private const val DECI_KMH_SCALE = 0.1
    private const val MAX_GAUGE_KMH = 160.0
}

/** Platform-neutral snapshot of one incoming GNSS fix before speed sanitization. */
data class RawGpsFix(
    val elapsedRealtimeNanos: Long,
    val latitude: Double,
    val longitude: Double,
    val speedMps: Float? = null,
    val speedAccuracyMps: Float? = null,
    val bearingDeg: Float? = null,
    val altitudeM: Double? = null,
    val accuracyM: Float? = null,
)

/** Sanitized GPS fix stamped on the monotonic clock, ready for journal persistence and live preview. */
data class ResolvedGpsFix(
    val monoNanos: Long,
    val latitude: Double,
    val longitude: Double,
    val speedMps: Float?,
    val bearingDeg: Float?,
    val altitudeM: Double?,
    val accuracyM: Float?,
) {
    val speedKmh: Double? get() = speedMps?.let { it.toDouble() * GpsSpeedResolver.MPS_TO_KMH }
}

/**
 *Stateful per-session GNSS speed sanitizer.
 *
 * Prefers the GNSS chip's Doppler velocity ([RawGpsFix.speedMps]), suppresses
 * sub-walking multipath jitter while parked, rejects wildly inaccurate fixes,
 * and falls back to Haversine displacement over elapsed monotonic time for
 * providers (such as GPX mock-location replay) that omit `Location.speed`.
 */
class GpsSpeedResolver(private val minMonoNanos: Long = 0L) {
    private var previousAccepted: RawGpsFix? = null

    fun accept(fix: RawGpsFix, receivedMonoNanos: Long = fix.elapsedRealtimeNanos): ResolvedGpsFix? {
        val stampNs = if (hasValidCoordinates(fix.latitude, fix.longitude)) {
            sanitizeTimestampNanos(fix.elapsedRealtimeNanos, receivedMonoNanos)
        } else {
            null
        } ?: return null
        val cleanAcc = fix.accuracyM?.takeIf { it.isFinite() && it >= 0f }
        val usableForSpeed = cleanAcc == null || cleanAcc <= MAX_USABLE_ACCURACY_M
        val resolvedSpeed = if (!usableForSpeed) {
            null
        } else {
            resolveDopplerSpeed(fix) ?: deriveFallbackSpeed(fix.copy(elapsedRealtimeNanos = stampNs), cleanAcc)
        }
        if (usableForSpeed) {
            previousAccepted = fix.copy(elapsedRealtimeNanos = stampNs, accuracyM = cleanAcc)
        }
        return ResolvedGpsFix(
            monoNanos = stampNs,
            latitude = fix.latitude,
            longitude = fix.longitude,
            speedMps = resolvedSpeed,
            bearingDeg = fix.bearingDeg?.takeIf { it.isFinite() },
            altitudeM = fix.altitudeM?.takeIf { it.isFinite() },
            accuracyM = cleanAcc,
        )
    }

    private fun sanitizeTimestampNanos(fixMonoNs: Long, receivedMonoNs: Long): Long? {
        val candidate = if (fixMonoNs > 0L) min(fixMonoNs, receivedMonoNs) else receivedMonoNs
        val tooOld = receivedMonoNs - candidate > MAX_FIX_AGE_NANOS
        return candidate.takeIf { it >= minMonoNanos && !tooOld }
    }

    private fun resolveDopplerSpeed(fix: RawGpsFix): Float? {
        val raw = fix.speedMps?.takeIf { it.isFinite() && it >= 0f && it <= MAX_PLAUSIBLE_SPEED_MPS } ?: return null
        val speedAcc = fix.speedAccuracyMps?.takeIf { it.isFinite() && it > 0f }
        val isParkedJitter = raw < STATIONARY_DEADBAND_MPS ||
            (speedAcc != null && raw < LOW_SPEED_JITTER_MPS && raw < speedAcc)
        return if (isParkedJitter) 0f else raw
    }

    private fun deriveFallbackSpeed(current: RawGpsFix, currentAccM: Float?): Float? {
        val prev = previousAccepted ?: return null
        val prevAccM = prev.accuracyM
        val accurateEnough = (currentAccM == null || currentAccM <= MAX_FALLBACK_ACCURACY_M) &&
            (prevAccM == null || prevAccM <= MAX_FALLBACK_ACCURACY_M)
        val dtSec = (current.elapsedRealtimeNanos - prev.elapsedRealtimeNanos).toDouble() / NANOS_PER_SECOND_DOUBLE
        return if (!accurateEnough || dtSec !in MIN_FALLBACK_DT_SEC..MAX_FALLBACK_DT_SEC) {
            null
        } else {
            val distM = haversineMeters(prev.latitude, prev.longitude, current.latitude, current.longitude)
            val combinedAcc = ((prevAccM ?: DEFAULT_ACCURACY_M) + (currentAccM ?: DEFAULT_ACCURACY_M)).toDouble()
            val jitterFloorM = max(MIN_DISPLACEMENT_FLOOR_M, combinedAcc * JITTER_ACCURACY_RATIO)
            val mps = if (distM < jitterFloorM) 0.0 else distM / dtSec
            mps.toFloat().takeIf { it <= MAX_PLAUSIBLE_SPEED_MPS }
        }
    }

    companion object {
        const val MPS_TO_KMH = 3.6
        private const val DECI_SCALE = 10.0
        private const val EARTH_RADIUS_M = 6_371_000.0
        private const val MAX_LAT_DEG = 90.0
        private const val MAX_LON_DEG = 180.0
        private const val MAX_FIX_AGE_NANOS = 10_000_000_000L
        private const val NANOS_PER_SECOND_DOUBLE = 1_000_000_000.0
        private const val MAX_USABLE_ACCURACY_M = 50f
        private const val MAX_FALLBACK_ACCURACY_M = 25f
        private const val DEFAULT_ACCURACY_M = 3f
        private const val STATIONARY_DEADBAND_MPS = 0.30f
        private const val LOW_SPEED_JITTER_MPS = 0.75f
        private const val MAX_PLAUSIBLE_SPEED_MPS = 110f
        private const val MIN_FALLBACK_DT_SEC = 0.20
        private const val MAX_FALLBACK_DT_SEC = 5.0
        private const val MIN_DISPLACEMENT_FLOOR_M = 1.0
        private const val JITTER_ACCURACY_RATIO = 0.25
        private const val HALF = 0.5

        fun mpsToDeciKmh(speedMps: Float): Long =
            (speedMps.toDouble() * MPS_TO_KMH * DECI_SCALE).roundToLong().coerceAtLeast(0L)

        fun hasValidCoordinates(lat: Double, lon: Double): Boolean =
            lat.isFinite() && lon.isFinite() &&
                lat in -MAX_LAT_DEG..MAX_LAT_DEG &&
                lon in -MAX_LON_DEG..MAX_LON_DEG

        /** Great-circle distance in meters between two WGS-84 coordinates. */
        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = Math.toRadians(lat2 - lat1)
            val dLon = Math.toRadians(lon2 - lon1)
            val sinLat = sin(dLat * HALF)
            val sinLon = sin(dLon * HALF)
            val a = sinLat * sinLat +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sinLon * sinLon
            return 2.0 * EARTH_RADIUS_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
        }
    }
}

/**
 * Subscribes to platform [LocationManager.GPS_PROVIDER] fixes with `minDistanceM = 0f`
 * so `0.0 km/h` stationary fixes continue arriving at traffic lights alongside
 * high-rate moving fixes.
 */
internal class TripGpsTracker(context: Context) {
    private val app = context.applicationContext
    private val locationManager = app.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private var activeListener: LocationListener? = null

    fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(minMonoNanos: Long, onFix: (ResolvedGpsFix) -> Unit): Boolean {
        stop()
        val lm = locationManager
        val provider = if (lm != null && hasLocationPermission()) resolveProvider(lm) else null
        if (lm == null || provider == null) return false
        val resolver = GpsSpeedResolver(minMonoNanos = minMonoNanos)
        val listener = LocationListener { location ->
            val nowNs = SystemClock.elapsedRealtimeNanos()
            resolver.accept(location.toRawGpsFix(), receivedMonoNanos = nowNs)?.let(onFix)
        }
        return runCatching {
            lm.requestLocationUpdates(
                provider,
                MIN_UPDATE_INTERVAL_MS,
                MIN_UPDATE_DISTANCE_M,
                listener,
                Looper.getMainLooper(),
            )
            activeListener = listener
            true
        }.getOrElse { err ->
            Log.w(TAG, "could not start GPS updates: ${err.message}")
            false
        }
    }

    private fun resolveProvider(lm: LocationManager): String? = when {
        lm.allProviders.contains(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            lm.allProviders.contains(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
        else -> null
    }

    fun stop() {
        val listener = activeListener ?: return
        activeListener = null
        runCatching { locationManager?.removeUpdates(listener) }
    }

    private companion object {
        const val TAG = "TripGps"
        const val MIN_UPDATE_INTERVAL_MS = 250L
        const val MIN_UPDATE_DISTANCE_M = 0f

        fun Location.toRawGpsFix(): RawGpsFix = RawGpsFix(
            elapsedRealtimeNanos = elapsedRealtimeNanos,
            latitude = latitude,
            longitude = longitude,
            speedMps = if (hasSpeed()) speed else null,
            speedAccuracyMps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && hasSpeedAccuracy()) {
                speedAccuracyMetersPerSecond
            } else {
                null
            },
            bearingDeg = if (hasBearing()) bearing else null,
            altitudeM = if (hasAltitude()) altitude else null,
            accuracyM = if (hasAccuracy()) accuracy else null,
        )
    }
}
