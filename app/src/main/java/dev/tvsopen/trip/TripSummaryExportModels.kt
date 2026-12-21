package dev.tvsopen.trip

import android.graphics.Bitmap
import kotlin.math.max

/** Image format for static Jog-Tracker Summary card exports. */
enum class SummaryImageFormat(
    val id: String,
    val label: String,
    val mimeType: String,
    val extension: String,
    val compressFormat: Bitmap.CompressFormat,
    val quality: Int,
) {
    PNG("png", "PNG", "image/png", "png", Bitmap.CompressFormat.PNG, FULL_QUALITY),
    JPEG("jpeg", "JPEG", "image/jpeg", "jpg", Bitmap.CompressFormat.JPEG, JPEG_EXPORT_QUALITY),
}

/** Output frame geometry for static summary cards and animated summary videos. */
enum class SummaryExportAspect(
    val id: String,
    val label: String,
    val width: Int,
    val height: Int,
) {
    PORTRAIT("portrait", "Portrait (9:16)", PORTRAIT_W, PORTRAIT_H),
    LANDSCAPE("landscape", "Landscape (16:9)", LANDSCAPE_W, LANDSCAPE_H),
}

/** Time window rendered by an animated summary MP4 export. */
enum class SummaryVideoScope(val id: String, val label: String) {
    FULL_TRIP("full_trip", "Full trip"),
    SELECTED_RANGE("selected_range", "Selected range"),
}

/** Playback pacing / target duration for an animated summary MP4 reel. */
enum class SummaryVideoPacing(
    val id: String,
    val label: String,
    val fixedSeconds: Int?,
) {
    RECAP_15S("15s", "15s recap", RECAP_SHORT_SEC),
    RECAP_30S("30s", "30s recap", RECAP_MEDIUM_SEC),
    RECAP_60S("60s", "60s recap", RECAP_LONG_SEC),
    REALTIME_1X("1x", "1× real-time", null),
    ;

    /** Resolve output MP4 duration in microseconds for a source trip window of [sourceWindowUs]. */
    fun computeOutputDurationUs(sourceWindowUs: Long): Long {
        val clampedSource = max(MIN_OUTPUT_DURATION_US, sourceWindowUs)
        val targetUs = fixedSeconds?.let { it.toLong() * MICROS_PER_SECOND } ?: clampedSource
        return targetUs.coerceIn(MIN_OUTPUT_DURATION_US, MAX_OUTPUT_DURATION_US)
    }

    companion object {
        const val MIN_OUTPUT_DURATION_US = 2_000_000L
        const val MAX_OUTPUT_DURATION_US = 600_000_000L
        private const val MICROS_PER_SECOND = 1_000_000L
    }
}

/** User-selectable configuration for static summary card and animated summary MP4 exports. */
data class SummaryExportOptions(
    val aspect: SummaryExportAspect = SummaryExportAspect.PORTRAIT,
    val videoScope: SummaryVideoScope = SummaryVideoScope.FULL_TRIP,
    val videoPacing: SummaryVideoPacing = SummaryVideoPacing.RECAP_30S,
)

/** Live status of an in-flight or completed summary image/video export. */
data class SummaryExportProgress(
    val status: ExportStatus,
    val percent: Int = 0,
    val label: String = "",
    val outputUri: String? = null,
    val error: String? = null,
) {
    val isRunning: Boolean get() = status == ExportStatus.RUNNING
}

private const val FULL_QUALITY = 100
private const val JPEG_EXPORT_QUALITY = 94
private const val PORTRAIT_W = 1080
private const val PORTRAIT_H = 1920
private const val LANDSCAPE_W = 1920
private const val LANDSCAPE_H = 1080
private const val RECAP_SHORT_SEC = 15
private const val RECAP_MEDIUM_SEC = 30
private const val RECAP_LONG_SEC = 60
