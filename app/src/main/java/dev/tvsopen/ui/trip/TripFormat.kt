package dev.tvsopen.ui.trip

import dev.tvsopen.trip.CaptureState
import dev.tvsopen.trip.SyncReport
import dev.tvsopen.trip.TripCaptureController
import dev.tvsopen.trip.TripManifest
import dev.tvsopen.trip.TripVideoQuality
import java.util.Locale
import kotlin.math.roundToLong

/** Text for the Trip Record screens. Pure, so it is tested on the JVM. */
internal object TripFormat {
    private const val NANOS_PER_SECOND = 1_000_000_000L
    private const val MICROS_PER_SECOND = 1_000_000L
    private const val SECONDS_PER_MINUTE = 60L
    private const val SECONDS_PER_HOUR = 3_600L
    private const val KIB = 1024.0
    private const val NONE = "—"
    const val IDLE_HOME_SUBTITLE = "Film the ride and keep its telemetry for a HUD"

    /** `mm:ss`, or `h:mm:ss` from an hour. */
    fun elapsed(nanos: Long): String = clock(nanos.coerceAtLeast(0) / NANOS_PER_SECOND)

    fun durationUs(us: Long?): String = us?.let { clock(it.coerceAtLeast(0) / MICROS_PER_SECOND) } ?: NONE

    private fun clock(totalSeconds: Long): String {
        val h = totalSeconds / SECONDS_PER_HOUR
        val m = totalSeconds % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
        val s = totalSeconds % SECONDS_PER_MINUTE
        return if (h > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", m, s)
        }
    }

    fun size(bytes: Long): String {
        val mb = bytes / KIB / KIB
        return if (mb >= KIB) {
            String.format(Locale.ROOT, "%.1f GB", mb / KIB)
        } else {
            String.format(Locale.ROOT, "%.1f MB", mb)
        }
    }

    /** The telemetry badge: video records either way, telemetry only with fresh frames. */
    fun vehicleStatus(connected: Boolean, receiving: Boolean): String = when {
        receiving -> "Receiving telemetry"
        connected -> "Connected · waiting for data"
        else -> "Waiting for vehicle"
    }

    fun state(state: CaptureState): String = when (state) {
        CaptureState.PREPARING -> "Preparing"
        CaptureState.RECORDING -> "Recording"
        CaptureState.FINALIZING -> "Saving"
        CaptureState.READY -> "Ready"
        CaptureState.INTERRUPTED -> "Interrupted"
        CaptureState.FAILED -> "Failed"
    }

    /** Subtitle shown on the Home screen's Trip Record card. */
    fun homeCardSubtitle(phase: TripCaptureController.Phase, recordedNanos: Long): String = when (phase) {
        TripCaptureController.Phase.IDLE -> IDLE_HOME_SUBTITLE
        TripCaptureController.Phase.STARTING -> "Starting recording…"
        TripCaptureController.Phase.RECORDING -> "Recording in background · ${elapsed(recordedNanos)}"
        TripCaptureController.Phase.FINALIZING -> "Saving recording…"
    }

    /** Brief dim caption shown on tap while in-app screen blackout is active. */
    fun blackoutStatus(recordedNanos: Long, qualitySummary: String): String =
        "${elapsed(recordedNanos)} · $qualitySummary · Recording"

    /** Metadata summary line for a saved recording row. */
    fun recordingMeta(manifest: TripManifest, sizeBytes: Long): String {
        val dimensions = manifest.video?.let { "${it.width}×${it.height}" }
            ?: manifest.requestedQuality?.let { TripVideoQuality.fromId(it).shortLabel }
        val fpsLabel = manifest.requestedFps?.let { "$it fps" }
        return listOfNotNull(
            state(manifest.state),
            durationUs(manifest.video?.durationUs),
            dimensions,
            fpsLabel,
            size(sizeBytes),
            "audio".takeIf { manifest.video?.hasAudio == true },
        ).joinToString(" · ")
    }

    /** Sync spike numbers for the saved-trip summary. */
    fun sync(report: SyncReport): String = listOf(
        "startup" to report.startupMs,
        "start event" to report.startEventLagMs,
        "spread" to report.earlySpreadMs,
        "drift" to report.driftMs,
    ).joinToString(" · ") { (label, ms) -> "$label ${ms?.let { "${it.roundToLong()} ms" } ?: NONE}" }
}
