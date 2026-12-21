package dev.tvsopen.trip

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import dev.tvsopen.log.Log
import dev.tvsopen.nav.maps.OsmTileStore
import dev.tvsopen.protocol.Presentation
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Snapshot of all inputs needed to export a static summary card or animated summary MP4. */
@Suppress("LongParameterList") // immutable snapshot of summary stage state captured when an export starts
data class SummaryExportRequest(
    val files: TripFiles,
    val manifest: TripManifest,
    val timeline: TripTimeline?,
    val config: TripSummaryConfig,
    val fullAnalytics: TripAnalytics?,
    val rangeAnalytics: TripAnalytics?,
    val totalDurationUs: Long,
    val rangeStartUs: Long,
    val rangeEndUs: Long,
    val filterStatsToRange: Boolean,
)

/**
 * Media3 [BitmapOverlay] that renders each frame of an animated Trip Summary MP4
 * via [TripSummaryCanvasRenderer] across `[windowStartUs, windowEndUs]`.
 */
@OptIn(UnstableApi::class)
internal class SummaryVideoBitmapOverlay @Suppress("LongParameterList") constructor(
    private val renderer: TripSummaryCanvasRenderer,
    private val width: Int,
    private val height: Int,
    private val windowStartUs: Long,
    private val windowEndUs: Long,
    private val outputDurationUs: Long,
) : BitmapOverlay(), Closeable {
    private var frameW = width.coerceAtLeast(MIN_FRAME_DIM)
    private var frameH = height.coerceAtLeast(MIN_FRAME_DIM)
    private var bitmap: Bitmap? = null
    private var canvas: Canvas? = null

    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        val w = videoSize.width.coerceAtLeast(MIN_FRAME_DIM)
        val h = videoSize.height.coerceAtLeast(MIN_FRAME_DIM)
        if (w != frameW || h != frameH) {
            frameW = w
            frameH = h
            bitmap = null
            canvas = null
        }
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val bmp = bitmap ?: Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888).also {
            bitmap = it
            canvas = Canvas(it)
        }
        val targetCanvas = requireNotNull(canvas)
        val tripTimeUs = mapPresentationToTripUs(
            presentationTimeUs = presentationTimeUs,
            outputDurationUs = outputDurationUs,
            windowStartUs = windowStartUs,
            windowEndUs = windowEndUs,
        )
        renderer.renderFrame(targetCanvas, bmp.width, bmp.height, tripTimeUs)
        return bmp
    }

    override fun release() {
        super.release()
        bitmap = null
        canvas = null
    }

    override fun close() {
        renderer.close()
        bitmap = null
        canvas = null
    }

    companion object {
        private const val MIN_FRAME_DIM = 64

        internal fun mapPresentationToTripUs(
            presentationTimeUs: Long,
            outputDurationUs: Long,
            windowStartUs: Long,
            windowEndUs: Long,
        ): Long {
            val safeOut = outputDurationUs.coerceAtLeast(1L)
            val span = (windowEndUs - windowStartUs).coerceAtLeast(0L)
            val frac = (presentationTimeUs.toDouble() / safeOut.toDouble()).coerceIn(0.0, 1.0)
            return windowStartUs + (span.toDouble() * frac).roundToLong()
        }
    }
}

/**
 * Exports the Jog-Tracker Trip Summary stage either as:
 * - a high-resolution static shareable card (`PNG` / `JPEG` in `Pictures/TVSRide`), or
 * - an animated summary reel (`MP4` in `Movies/TVSRide`, `15s` / `30s` / `60s` recap or `1×` real-time).
 */
@Suppress("TooManyFunctions") // cohesive static card and Media3 animated summary video export pipeline
object TripSummaryExporter {
    private const val TAG = "TripSummaryExport"
    private const val EXPORT_FPS = 30
    private const val FULL_PCT = 100
    private const val ENCODE_MAX_PCT = 95
    private const val POLL_MS = 200L
    private const val MICROS_PER_MILLI = 1_000L
    private const val MIN_WINDOW_SPAN_US = 1_000_000L
    private const val FAST_SEEK_SPEEDUP_RATIO = 2L
    private const val MIN_DURATION_MS = 1_000L
    private const val HALF_F = 0.5f

    fun requiresDocumentPicker(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    fun suggestedImageName(tripId: String, format: SummaryImageFormat): String =
        "$tripId-summary.${format.extension}"

    fun suggestedVideoName(tripId: String, pacing: SummaryVideoPacing): String =
        "$tripId-summary-${pacing.id}.mp4"

    /** Render and publish a static `PNG` or `JPEG` summary card at [captureTimeUs]. */
    @Suppress("LongParameterList") // public static card export entry point over format, aspect, and target URI
    suspend fun exportStaticCard(
        context: Context,
        request: SummaryExportRequest,
        format: SummaryImageFormat,
        aspect: SummaryExportAspect,
        captureTimeUs: Long,
        targetDocumentUri: Uri? = null,
    ): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            val app = context.applicationContext
            val tempFile = File(request.files.dir, "summary-card-${System.currentTimeMillis()}.tmp.${format.extension}")
            try {
                renderStaticCardToFile(app, request, format, aspect, captureTimeUs, tempFile)
                publishSummaryImageFile(
                    app = app,
                    source = tempFile,
                    displayName = suggestedImageName(request.manifest.id, format),
                    format = format,
                    targetDocumentUri = targetDocumentUri,
                )
            } finally {
                tempFile.delete()
            }
        }
    }

    /** Render a static `PNG` or `JPEG` summary card directly into [destFile] (used by both Save and Share). */
    @Suppress("LongParameterList") // renders static card bitmap at timestamp and writes compressed image to destFile
    suspend fun renderStaticCardToFile(
        context: Context,
        request: SummaryExportRequest,
        format: SummaryImageFormat,
        aspect: SummaryExportAspect,
        captureTimeUs: Long,
        destFile: File,
    ) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val tileStore = prefetchOsmIfNeeded(app, request.timeline, request.config)
        val activeAnalytics = if (request.filterStatsToRange) {
            request.rangeAnalytics ?: request.fullAnalytics
        } else {
            request.fullAnalytics
        }
        val bitmap = renderCardBitmap(request, activeAnalytics, aspect, captureTimeUs, tileStore)
        try {
            destFile.outputStream().use { out ->
                if (!bitmap.compress(format.compressFormat, format.quality, out)) {
                    throw IOException("Failed to encode ${format.label} summary card")
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    internal fun renderCardBitmap(
        request: SummaryExportRequest,
        activeAnalytics: TripAnalytics?,
        aspect: SummaryExportAspect,
        captureTimeUs: Long,
        tileStore: OsmTileStore? = null,
    ): Bitmap {
        val bmp = Bitmap.createBitmap(aspect.width, aspect.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        TripSummaryCanvasRenderer(
            files = request.files,
            manifest = request.manifest,
            timeline = request.timeline,
            config = request.config,
            activeAnalytics = activeAnalytics,
            fullChartPoints = request.fullAnalytics?.chartPoints ?: activeAnalytics?.chartPoints.orEmpty(),
            totalDurationUs = request.totalDurationUs,
            rangeStartUs = request.rangeStartUs,
            rangeEndUs = request.rangeEndUs,
            highlightRange = request.filterStatsToRange,
            tileStore = tileStore,
            fastVideoSyncSeek = false,
        ).use { renderer ->
            renderer.renderFrame(canvas, aspect.width, aspect.height, captureTimeUs)
        }
        return bmp
    }

    /** Render and publish an animated `MP4` summary reel (`15s`/`30s`/`60s` recap or `1×` real-time). */
    @OptIn(UnstableApi::class)
    suspend fun exportAnimatedVideo(
        context: Context,
        request: SummaryExportRequest,
        options: SummaryExportOptions,
        targetDocumentUri: Uri? = null,
        onProgress: (Int) -> Unit = {},
    ): Uri = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val stamp = System.currentTimeMillis()
        val tempMp4 = File(request.files.dir, "summary-video-$stamp.tmp.mp4")
        try {
            renderAnimatedVideoToFile(app, request, options, tempMp4) { pct ->
                onProgress((pct * ENCODE_MAX_PCT) / FULL_PCT)
            }
            val fileName = suggestedVideoName(request.manifest.id, options.videoPacing)
            publishSummaryVideoFile(app, tempMp4, fileName, targetDocumentUri) { copyPct ->
                onProgress(ENCODE_MAX_PCT + ((FULL_PCT - ENCODE_MAX_PCT) * copyPct) / FULL_PCT)
            }
        } finally {
            tempMp4.delete()
        }
    }

    /** Encode an animated summary MP4 directly into [destMp4] (used by both Save and Share). */
    @OptIn(UnstableApi::class)
    suspend fun renderAnimatedVideoToFile(
        context: Context,
        request: SummaryExportRequest,
        options: SummaryExportOptions,
        destMp4: File,
        onProgress: (Int) -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (!ExportJobStore.hasExportSpace(request.files)) {
            throw IOException("Not enough free storage to render summary video")
        }
        val (winStartUs, winEndUs) = resolveSummaryVideoWindow(request, options.videoScope, MIN_WINDOW_SPAN_US)
        val sourceSpanUs = (winEndUs - winStartUs).coerceAtLeast(MIN_WINDOW_SPAN_US)
        val outputDurationUs = options.videoPacing.computeOutputDurationUs(sourceSpanUs)
        val isSelectedScope = options.videoScope == SummaryVideoScope.SELECTED_RANGE
        val tileStore = prefetchOsmIfNeeded(app, request.timeline, request.config)
        val aspect = options.aspect
        val seedPng = File(request.files.dir, "summary-seed-${System.currentTimeMillis()}.tmp.png")
        val overlay = buildSummaryOverlay(
            request = request,
            options = options,
            tileStore = tileStore,
            winStartUs = winStartUs,
            winEndUs = winEndUs,
            outputDurationUs = outputDurationUs,
            highlightRange = isSelectedScope || request.filterStatsToRange,
        )
        try {
            writeSummarySeedPng(seedPng, aspect.width, aspect.height)
            runSummaryTransformer(app, seedPng, destMp4, outputDurationUs, overlay, onProgress)
        } finally {
            overlay.close()
            seedPng.delete()
        }
    }

    @Suppress("LongParameterList") // constructs Media3 overlay + off-screen canvas renderer for chosen window
    private fun buildSummaryOverlay(
        request: SummaryExportRequest,
        options: SummaryExportOptions,
        tileStore: OsmTileStore,
        winStartUs: Long,
        winEndUs: Long,
        outputDurationUs: Long,
        highlightRange: Boolean,
    ): SummaryVideoBitmapOverlay {
        val activeAnalytics = if (highlightRange) {
            request.rangeAnalytics ?: request.fullAnalytics
        } else {
            request.fullAnalytics
        }
        val sourceSpanUs = (winEndUs - winStartUs).coerceAtLeast(MIN_WINDOW_SPAN_US)
        val renderer = TripSummaryCanvasRenderer(
            files = request.files,
            manifest = request.manifest,
            timeline = request.timeline,
            config = request.config,
            activeAnalytics = activeAnalytics,
            fullChartPoints = request.fullAnalytics?.chartPoints ?: activeAnalytics?.chartPoints.orEmpty(),
            totalDurationUs = request.totalDurationUs,
            rangeStartUs = request.rangeStartUs,
            rangeEndUs = request.rangeEndUs,
            highlightRange = highlightRange,
            tileStore = tileStore,
            fastVideoSyncSeek = sourceSpanUs / outputDurationUs.coerceAtLeast(1L) >= FAST_SEEK_SPEEDUP_RATIO,
        )
        return SummaryVideoBitmapOverlay(
            renderer = renderer,
            width = options.aspect.width,
            height = options.aspect.height,
            windowStartUs = winStartUs,
            windowEndUs = winEndUs,
            outputDurationUs = outputDurationUs,
        )
    }

    internal fun saveExistingImageToGalleryIfSupported(
        context: Context,
        source: File,
        displayName: String,
        format: SummaryImageFormat,
    ) {
        if (!requiresDocumentPicker()) {
            runCatching { publishImageToMediaStore(context.applicationContext, source, displayName, format) }
        }
    }

    internal suspend fun saveExistingVideoToGalleryIfSupported(
        context: Context,
        source: File,
        displayName: String,
    ) {
        if (!requiresDocumentPicker()) {
            runCatching {
                publishSummaryVideoFile(context.applicationContext, source, displayName, null) {}
            }
        }
    }

    private suspend fun prefetchOsmIfNeeded(
        app: Context,
        timeline: TripTimeline?,
        config: TripSummaryConfig,
    ): OsmTileStore {
        val store = OsmTileStore.shared(app)
        if (config.gpsMapStyle == MiniMapStyle.STREET_TILES && timeline != null && !timeline.gpsTrack.isEmpty) {
            val tempLayout = HudLayout(
                widgets = listOf(
                    HudWidget(
                        id = "prefetch",
                        signalId = PhoneGpsSignals.GPS_MINIMAP_ID,
                        presentation = Presentation.MINIMAP,
                        centerX = HALF_F,
                        centerY = HALF_F,
                        width = 1f,
                        height = 1f,
                        miniMapStyle = MiniMapStyle.STREET_TILES,
                        miniMapCamera = config.gpsCameraMode,
                    ),
                ),
            )
            val keys = timeline.gpsTrack.collectRequiredOsmTiles(tempLayout)
            if (keys.isNotEmpty()) {
                val cached = store.prefetch(keys)
                Log.i(TAG, "prefetched $cached/${keys.size} OSM tiles for summary export")
            }
        }
        return store
    }

    @OptIn(UnstableApi::class)
    @Suppress("LongParameterList") // drives Media3 Transformer over seed PNG + summary overlay with progress polling
    private suspend fun runSummaryTransformer(
        app: Context,
        seedPng: File,
        tempMp4: File,
        outputDurationUs: Long,
        overlay: SummaryVideoBitmapOverlay,
        onProgress: (Int) -> Unit,
    ) = coroutineScope {
        tempMp4.delete()
        val durationMs = (outputDurationUs / MICROS_PER_MILLI).coerceAtLeast(MIN_DURATION_MS)
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(seedPng))
            .setMimeType(MimeTypes.IMAGE_PNG)
            .setImageDurationMs(durationMs)
            .build()
        val overlayEffect = OverlayEffect(ImmutableList.of<TextureOverlay>(overlay))
        val edited = EditedMediaItem.Builder(mediaItem)
            .setFrameRate(EXPORT_FPS)
            .setEffects(Effects(emptyList(), listOf(overlayEffect)))
            .build()

        withContext(Dispatchers.Main) {
            var activeTransformer: Transformer? = null
            val pollJob = launch {
                val holder = ProgressHolder()
                while (isActive) {
                    val t = activeTransformer
                    if (t != null && t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(holder.progress.coerceIn(0, FULL_PCT))
                    }
                    delay(POLL_MS)
                }
            }
            try {
                awaitSummaryTransformer(app, edited, tempMp4) { activeTransformer = it }
            } finally {
                pollJob.cancel()
            }
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun awaitSummaryTransformer(
        app: Context,
        edited: EditedMediaItem,
        tempMp4: File,
        onCreated: (Transformer) -> Unit,
    ) = suspendCancellableCoroutine<Unit> { cont ->
        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                if (cont.isActive) cont.resume(Unit)
            }

            override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException,
            ) {
                if (cont.isActive) cont.resumeWithException(exportException)
            }
        }
        val transformer = Transformer.Builder(app)
            .setLooper(Looper.getMainLooper())
            .addListener(listener)
            .build()
        onCreated(transformer)
        cont.invokeOnCancellation { transformer.cancel() }
        transformer.start(edited, tempMp4.absolutePath)
    }
}

private const val FULL_PNG_QUALITY = 100

private fun resolveSummaryVideoWindow(
    request: SummaryExportRequest,
    scope: SummaryVideoScope,
    minSpanUs: Long,
): Pair<Long, Long> {
    val total = max(minSpanUs, request.totalDurationUs)
    return if (scope == SummaryVideoScope.SELECTED_RANGE) {
        val s = request.rangeStartUs.coerceIn(0L, total)
        val e = request.rangeEndUs.coerceIn(minOf(total, s + minSpanUs), total)
        s to e
    } else {
        0L to total
    }
}

private fun writeSummarySeedPng(target: File, width: Int, height: Int) {
    val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        bmp.eraseColor(Color.BLACK)
        target.outputStream().use { out ->
            if (!bmp.compress(Bitmap.CompressFormat.PNG, FULL_PNG_QUALITY, out)) {
                throw IOException("Failed to create seed frame")
            }
        }
    } finally {
        bmp.recycle()
    }
}

private fun publishSummaryImageFile(
    app: Context,
    source: File,
    displayName: String,
    format: SummaryImageFormat,
    targetDocumentUri: Uri?,
): Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && targetDocumentUri == null) {
    publishImageToMediaStore(app, source, displayName, format)
} else {
    val uri = targetDocumentUri ?: throw IOException("Choose a destination file to save summary image")
    app.contentResolver.openOutputStream(uri)?.use { out ->
        source.inputStream().use { input -> input.copyTo(out) }
    } ?: throw IOException("Cannot open selected image destination")
    uri
}

private fun publishImageToMediaStore(
    app: Context,
    source: File,
    displayName: String,
    format: SummaryImageFormat,
): Uri {
    val resolver = app.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/TVSRide")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("MediaStore refused new image entry")
    var completed = false
    try {
        val stream = resolver.openOutputStream(uri) ?: throw IOException("Cannot open MediaStore image output stream")
        stream.use { out -> source.inputStream().use { input -> input.copyTo(out) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        completed = true
    } finally {
        if (!completed) runCatching { resolver.delete(uri, null, null) }
    }
    return uri
}

private suspend fun publishSummaryVideoFile(
    app: Context,
    source: File,
    displayName: String,
    targetDocumentUri: Uri?,
    onProgress: (Int) -> Unit,
): Uri = coroutineScope {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && targetDocumentUri == null) {
        publishVideoToMediaStore(app, source, displayName, onProgress) { ensureActive() }
    } else {
        val uri = targetDocumentUri ?: throw IOException("Choose a destination file to save summary video")
        val stream = app.contentResolver.openOutputStream(uri)
            ?: throw IOException("Cannot open selected video destination")
        stream.use { out ->
            source.inputStream().use { input ->
                TripExporter.copyWithProgress(input, out, source.length(), onProgress) { ensureActive() }
            }
        }
        uri
    }
}

private fun publishVideoToMediaStore(
    app: Context,
    source: File,
    displayName: String,
    onProgress: (Int) -> Unit,
    checkActive: () -> Unit,
): Uri {
    val resolver = app.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/TVSRide")
        put(MediaStore.Video.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("MediaStore refused new summary video entry")
    var completed = false
    try {
        val stream = resolver.openOutputStream(uri) ?: throw IOException("Cannot open MediaStore video output stream")
        stream.use { out ->
            source.inputStream().use { input ->
                TripExporter.copyWithProgress(input, out, source.length(), onProgress, checkActive)
            }
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
        completed = true
    } finally {
        if (!completed) runCatching { resolver.delete(uri, null, null) }
    }
    return uri
}
