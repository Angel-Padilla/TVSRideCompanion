package dev.tvsopen.trip

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import dev.tvsopen.log.Log
import java.io.File

/** Reads a finished clip's geometry; null when it has no playable video track. */
internal object VideoProbe {
    private const val TAG = "TripProbe"
    private const val VIDEO = "video/"
    private const val AUDIO = "audio/"
    private const val MICROS_PER_MILLI = 1_000L

    private class Tracks(val firstVideoSampleUs: Long, val hasAudio: Boolean)

    fun read(file: File): VideoInfo? =
        if (file.isFile && file.length() > 0L) {
            runCatching { tracks(file)?.let { metadata(file, it) } }
                .onFailure { Log.w(TAG, "cannot read ${file.name}: ${it.message}") }
                .getOrNull()
        } else {
            null
        }

    private fun tracks(file: File): Tracks? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val mimes = (0 until extractor.trackCount).map {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty()
            }
            val video = mimes.indexOfFirst { it.startsWith(VIDEO) }
            if (video >= 0) extractor.selectTrack(video)
            val first = extractor.sampleTime
            return if (video >= 0 && first >= 0) Tracks(first, mimes.any { it.startsWith(AUDIO) }) else null
        } finally {
            extractor.release()
        }
    }

    private fun metadata(file: File, tracks: Tracks): VideoInfo? {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            fun long(key: Int) = retriever.extractMetadata(key)?.toLongOrNull()
            val width = long(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt()
            val height = long(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt()
            val durationMs = long(MediaMetadataRetriever.METADATA_KEY_DURATION)
            return if (width != null && height != null && durationMs != null) {
                VideoInfo(
                    width = width,
                    height = height,
                    rotationDegrees = long(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0,
                    durationUs = durationMs * MICROS_PER_MILLI,
                    hasAudio = tracks.hasAudio,
                    firstVideoSampleUs = tracks.firstVideoSampleUs,
                )
            } else {
                null
            }
        } finally {
            retriever.release()
        }
    }
}
