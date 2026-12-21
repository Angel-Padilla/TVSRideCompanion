package dev.tvsopen.trip

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dev.tvsopen.data.DataExport
import java.io.File
import java.io.IOException
import java.util.Locale

/** Ready-to-launch share payload produced after rendering a summary card or MP4 into `cacheDir/export/`. */
data class PreparedTripShare(
    val file: File,
    val mimeType: String,
    val caption: String?,
    val chooserTitle: String,
)

/**
 * Prepares shareable trip media files inside `cacheDir/export/` (the narrow
 * directory exposed by `${applicationId}.fileprovider`) and builds one-off
 * read-granted `Intent.ACTION_SEND` choosers for direct social-media sharing.
 */
object TripShareHelper {
    private const val SHARE_FILE_PREFIX = "trip-share-"
    private const val MAX_RETAINED_SHARE_FILES = 4

    /** Prepare a clean destination file under `cacheDir/export/` and prune older trip share artifacts. */
    @Throws(IOException::class)
    fun allocateShareFile(context: Context, tripId: String, suffix: String): File {
        val dir = File(context.applicationContext.cacheDir, DataExport.EXPORT_DIR)
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Cannot create share cache directory")
        }
        pruneOldShareFiles(dir)
        val safeId = tripId.replace(Regex("[^A-Za-z0-9_-]"), "")
        return File(dir, "$SHARE_FILE_PREFIX$safeId-${System.currentTimeMillis()}-$suffix")
    }

    /** Build a concise ride-stats caption from [analytics] for social media posts, or null when empty. */
    fun formatRideCaption(analytics: TripAnalytics?): String? {
        if (analytics == null) return null
        val parts = ArrayList<String>(CAPTION_PARTS_CAP)
        if (analytics.distanceKm > 0.0) {
            parts += String.format(Locale.ROOT, "%.2f km", analytics.distanceKm)
        }
        analytics.topSpeedKmh?.let { top ->
            parts += String.format(Locale.ROOT, "Top %.1f km/h", top)
        }
        analytics.avgSpeedKmh?.let { avg ->
            parts += String.format(Locale.ROOT, "Avg %.1f km/h", avg)
        }
        if (analytics.elevation.gainM >= MIN_CAPTION_GAIN_M) {
            parts += String.format(Locale.ROOT, "+%.0f m elev", analytics.elevation.gainM)
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    /** Build an `Intent.createChooser` `ACTION_SEND` intent carrying a one-off `FileProvider` read grant. */
    fun buildChooserIntent(context: Context, prepared: PreparedTripShare): Intent {
        val app = context.applicationContext
        val uri = FileProvider.getUriForFile(
            app,
            DataExport.fileProviderAuthority(app.packageName),
            prepared.file,
        )
        val send = buildSendIntent(uri, prepared.file.name, prepared.mimeType, prepared.caption)
        return Intent.createChooser(send, prepared.chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    internal fun buildSendIntent(
        uri: android.net.Uri,
        fileName: String,
        mimeType: String,
        caption: String?,
    ): Intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        if (!caption.isNullOrBlank()) {
            putExtra(Intent.EXTRA_TEXT, caption)
        }
        clipData = ClipData.newRawUri(fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun pruneOldShareFiles(dir: File) {
        val existing = dir.listFiles().orEmpty()
            .filter { it.isFile && it.name.startsWith(SHARE_FILE_PREFIX) }
            .sortedByDescending(File::lastModified)
        existing.drop(MAX_RETAINED_SHARE_FILES).forEach { runCatching { it.delete() } }
    }

    private const val CAPTION_PARTS_CAP = 4
    private const val MIN_CAPTION_GAIN_M = 1.0
}
