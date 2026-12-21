package dev.tvsopen.trip

import android.content.Context
import android.graphics.Bitmap
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Result of importing a photo or video asset into a trip's private `media/` directory. */
data class ImportedSummaryAsset(
    val relativePath: String,
    val displayName: String,
    /** Offset in microseconds from trip start if EXIF timestamp fell within the trip window. */
    val exifTripOffsetUs: Long? = null,
    /** Probed duration in microseconds when importing a video clip. */
    val videoDurationUs: Long? = null,
)

/**
 * Copies user-selected gallery photos/videos and extracted video-frame snapshots
 * into [TripFiles.mediaDir] so summary backgrounds survive URI permission expiry.
 */
internal object TripSummaryMediaStore {
    private const val JPEG_QUALITY = 90
    private const val MICROS_PER_MILLI = 1_000L
    private const val EXIF_BUFFER_MS = 60_000L

    suspend fun importPhoto(
        context: Context,
        files: TripFiles,
        uri: Uri,
        tripWallStartMs: Long,
        tripDurationUs: Long,
    ): Result<ImportedSummaryAsset> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = ensureMediaDir(files)
            val stamp = System.currentTimeMillis()
            val fileName = "photo-$stamp.jpg"
            val dest = File(dir, fileName)
            val resolver = context.applicationContext.contentResolver
            resolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            } ?: throw IOException("Cannot read selected image")
            val exifWallMs = readExifWallTimeMs(dest)
            val exifOffsetUs = computeMatchingOffsetUs(exifWallMs, tripWallStartMs, tripDurationUs)
            ImportedSummaryAsset(
                relativePath = "media/$fileName",
                displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "Gallery photo",
                exifTripOffsetUs = exifOffsetUs,
            )
        }
    }

    suspend fun importVideoClip(
        context: Context,
        files: TripFiles,
        uri: Uri,
    ): Result<ImportedSummaryAsset> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = ensureMediaDir(files)
            val stamp = System.currentTimeMillis()
            val fileName = "clip-$stamp.mp4"
            val dest = File(dir, fileName)
            val resolver = context.applicationContext.contentResolver
            resolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            } ?: throw IOException("Cannot read selected video")
            val probed = VideoProbe.read(dest)
            ImportedSummaryAsset(
                relativePath = "media/$fileName",
                displayName = uri.lastPathSegment?.substringAfterLast('/') ?: "Video clip",
                videoDurationUs = probed?.durationUs,
            )
        }
    }

    /** Extract a JPEG snapshot from [sourceVideo] at [videoTimeUs] into [TripFiles.mediaDir]. */
    suspend fun grabVideoFrame(
        files: TripFiles,
        sourceVideo: File,
        videoTimeUs: Long,
    ): Result<ImportedSummaryAsset> = withContext(Dispatchers.IO) {
        runCatching {
            if (!sourceVideo.isFile) throw IOException("No video file available for snapshot")
            val dir = ensureMediaDir(files)
            val bitmap = extractBitmapAt(sourceVideo, videoTimeUs)
                ?: throw IOException("Could not decode video frame at selected timestamp")
            val fileName = "frame-${videoTimeUs / MICROS_PER_MILLI}ms-${System.currentTimeMillis()}.jpg"
            val dest = File(dir, fileName)
            try {
                dest.outputStream().use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                        throw IOException("Failed to encode snapshot JPEG")
                    }
                }
            } finally {
                bitmap.recycle()
            }
            ImportedSummaryAsset(
                relativePath = "media/$fileName",
                displayName = "Video snapshot",
            )
        }
    }

    private fun extractBitmapAt(videoFile: File, timeUs: Long): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(videoFile.absolutePath)
            retriever.getFrameAtTime(timeUs.coerceAtLeast(0L), MediaMetadataRetriever.OPTION_CLOSEST)
                ?: retriever.getFrameAtTime(timeUs.coerceAtLeast(0L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun ensureMediaDir(files: TripFiles): File {
        val dir = files.mediaDir
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("Cannot create trip media folder")
        }
        return dir
    }

    private fun readExifWallTimeMs(imageFile: File): Long? = runCatching {
        val exif = ExifInterface(imageFile.absolutePath)
        val rawDate = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            ?: return@runCatching null
        val offset = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
            ?: exif.getAttribute(ExifInterface.TAG_OFFSET_TIME)
        val fmt = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT).apply {
            timeZone = offset?.let { TimeZone.getTimeZone("GMT$it") } ?: TimeZone.getDefault()
        }
        fmt.parse(rawDate)?.time
    }.getOrNull()

    internal fun computeMatchingOffsetUs(
        photoWallMs: Long?,
        tripWallStartMs: Long,
        tripDurationUs: Long,
    ): Long? {
        val wall = photoWallMs ?: return null
        val tripEndWallMs = tripWallStartMs + (tripDurationUs / MICROS_PER_MILLI).coerceAtLeast(0L)
        return if (wall in (tripWallStartMs - EXIF_BUFFER_MS)..(tripEndWallMs + EXIF_BUFFER_MS)) {
            ((wall - tripWallStartMs) * MICROS_PER_MILLI).coerceIn(0L, tripDurationUs.coerceAtLeast(0L))
        } else {
            null
        }
    }
}
