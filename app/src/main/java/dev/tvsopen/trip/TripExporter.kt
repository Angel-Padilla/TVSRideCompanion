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
import dev.tvsopen.protocol.SignalCatalog
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Inputs captured at the start of one export job. */
data class TripExportRequest(
    val files: TripFiles,
    val manifest: TripManifest,
    val catalog: SignalCatalog?,
    val journal: Journal?,
    val timeline: TripTimeline?,
    val layoutSnapshot: HudLayout,
)

/**
 * Dynamic Media3 [BitmapOverlay] backed by [HudCanvasRenderer].
 *
 * Reuses a single [Bitmap] across the export and redraws only when a visible
 * widget's telemetry sample changes, letting Media3's `BitmapOverlay` skip
 * redundant `GlUtil.setTexture` uploads on intermediate video frames.
 */
@OptIn(UnstableApi::class)
internal class HudBitmapOverlay(
    private val request: TripExportRequest,
    private val layout: HudLayout = request.layoutSnapshot,
    tileStore: OsmTileStore? = null,
    designPackStore: HudDesignPackStore? = null,
) : BitmapOverlay() {
    private val renderer = HudCanvasRenderer(tileStore = tileStore, designPackStore = designPackStore)
    private val clock = resolveTripClock(request.manifest, request.journal, layout.hudDelayMs)
    private val monoStartNs = request.journal?.header?.monoStartNs ?: 0L
    private var frameWidth = (request.manifest.video?.orientedWidth ?: DEFAULT_EXPORT_W).coerceAtLeast(MIN_DIM)
    private var frameHeight = (request.manifest.video?.orientedHeight ?: DEFAULT_EXPORT_H).coerceAtLeast(MIN_DIM)
    private var bitmap: Bitmap? = null
    private var canvas: Canvas? = null
    private var lastSignature: List<Long?>? = null
    private var hasRendered = false

    var evaluatedFrames: Int = 0
        private set
    var redrawnFrames: Int = 0
        private set

    override fun configure(videoSize: Size) {
        super.configure(videoSize)
        val w = videoSize.width.coerceAtLeast(MIN_DIM)
        val h = videoSize.height.coerceAtLeast(MIN_DIM)
        if (w != frameWidth || h != frameHeight) {
            frameWidth = w
            frameHeight = h
            bitmap = null
            canvas = null
            hasRendered = false
        }
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val currentBitmap = bitmap ?: Bitmap.createBitmap(frameWidth, frameHeight, Bitmap.Config.ARGB_8888).also {
            bitmap = it
            canvas = Canvas(it)
            hasRendered = false
        }
        val currentCanvas = requireNotNull(canvas)
        val journalTimeUs = clock.journalUs(presentationTimeUs, monoStartNs)
        val signature = visibleReadingSignature(request.catalog, layout, request.timeline, journalTimeUs)
        evaluatedFrames++
        if (!hasRendered || signature != lastSignature) {
            currentBitmap.eraseColor(Color.TRANSPARENT)
            renderer.render(
                canvas = currentCanvas,
                width = currentBitmap.width,
                height = currentBitmap.height,
                frame = HudFrame(request.catalog, layout, request.timeline, journalTimeUs),
            )
            lastSignature = signature
            hasRendered = true
            redrawnFrames++
        }
        return currentBitmap
    }

    override fun release() {
        super.release()
        bitmap = null
        canvas = null
        hasRendered = false
    }

    private companion object {
        const val MIN_DIM = 16
        const val DEFAULT_EXPORT_W = 1920
        const val DEFAULT_EXPORT_H = 1080
    }
}

/**
 * Executes one trip export job (`Export original` or `Export with HUD`),
 * encoding to a temporary file first and publishing to shared storage
 * (`MediaStore` on Android 10+, user-selected document `Uri` on Android 8–9)
 * only upon completion. Never mutates `original.mp4`.
 */
@Suppress("TooManyFunctions") // cohesive Media3 HUD video export and share-file preparation pipeline
object TripExporter {
    private const val TAG = "TripExport"
    private const val BUFFER_BYTES = 64 * 1024
    private const val PROGRESS_POLL_MS = 200L
    private const val MAX_ENCODE_PROGRESS = 95
    private const val FULL_PROGRESS = 100
    private const val JOB_ID_RADIX = 36
    private const val JOB_ID_LEN = 6
    private const val JOB_ID_BOUND = 2_176_782_336L

    fun requiresDocumentPicker(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    fun suggestedFileName(tripId: String, mode: ExportMode): String = when (mode) {
        ExportMode.ORIGINAL -> "$tripId-original.mp4"
        ExportMode.WITH_HUD -> "$tripId-hud.mp4"
    }

    fun newJobSnapshot(tripId: String, mode: ExportMode, layout: HudLayout): ExportJobSnapshot {
        val suffix = Random.nextLong(JOB_ID_BOUND).toString(JOB_ID_RADIX).padStart(JOB_ID_LEN, '0')
        return ExportJobSnapshot(
            jobId = "exp-$suffix",
            tripId = tripId,
            mode = mode,
            layout = layout,
            status = ExportStatus.RUNNING,
            progressPercent = 0,
            startedWallMs = System.currentTimeMillis(),
        )
    }

    /** Run [job] to completion, updating `export.json` and reporting progress through [onUpdate]. */
    // Transformer, MediaStore, and file IO errors all report into ExportJobSnapshot.
    @Suppress("TooGenericExceptionCaught")
    suspend fun export(
        context: Context,
        request: TripExportRequest,
        job: ExportJobSnapshot,
        targetDocumentUri: Uri?,
        onUpdate: (ExportJobSnapshot) -> Unit,
    ): ExportJobSnapshot = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val running = job.copy(status = ExportStatus.RUNNING, progressPercent = 0, error = null)
        persistAndNotify(request.files, running, onUpdate)
        try {
            val uri = when (running.mode) {
                ExportMode.ORIGINAL -> exportOriginal(app, request, running, targetDocumentUri, onUpdate)
                ExportMode.WITH_HUD -> exportWithHud(app, request, running, targetDocumentUri, onUpdate)
            }
            val done = running.copy(
                status = ExportStatus.SUCCEEDED,
                progressPercent = FULL_PROGRESS,
                outputUri = uri.toString(),
            )
            persistAndNotify(request.files, done, onUpdate)
            done
        } catch (cancelled: CancellationException) {
            val halted = running.copy(status = ExportStatus.CANCELLED, error = "Export cancelled")
            persistAndNotify(request.files, halted, onUpdate)
            throw cancelled
        } catch (err: Exception) {
            Log.e(TAG, "export ${running.jobId} failed", err)
            val failed = running.copy(
                status = ExportStatus.FAILED,
                error = err.message ?: "Export failed",
            )
            persistAndNotify(request.files, failed, onUpdate)
            failed
        }
    }

    /** Prepare a shareable MP4 (`ORIGINAL` or `WITH_HUD`) directly at [destFile] for `FileProvider` sharing. */
    @OptIn(UnstableApi::class)
    suspend fun renderToShareFile(
        context: Context,
        request: TripExportRequest,
        mode: ExportMode,
        destFile: File,
        onProgress: (Int) -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val source = request.files.video
        if (!source.isFile || source.length() == 0L) throw IOException("Original video is missing")
        if (mode == ExportMode.ORIGINAL) {
            destFile.outputStream().use { out ->
                source.inputStream().use { input ->
                    copyWithProgress(input, out, source.length(), onProgress) { ensureActive() }
                }
            }
        } else {
            if (!ExportJobStore.hasExportSpace(request.files)) {
                throw IOException("Not enough free storage to prepare HUD video for sharing")
            }
            val tileStore = OsmTileStore.shared(app)
            val neededTiles = request.timeline?.gpsTrack?.collectRequiredOsmTiles(request.layoutSnapshot).orEmpty()
            if (neededTiles.isNotEmpty()) {
                tileStore.prefetch(neededTiles)
            }
            val overlay = HudBitmapOverlay(
                request = request,
                layout = request.layoutSnapshot,
                tileStore = tileStore,
                designPackStore = HudDesignPackStore.shared(app),
            )
            runTransformer(app, source, destFile, overlay, onProgress)
        }
    }

    private suspend fun exportOriginal(
        app: Context,
        request: TripExportRequest,
        job: ExportJobSnapshot,
        targetDocumentUri: Uri?,
        onUpdate: (ExportJobSnapshot) -> Unit,
    ): Uri {
        val source = request.files.video
        if (!source.isFile || source.length() == 0L) throw IOException("Original video is missing")
        val fileName = suggestedFileName(request.manifest.id, ExportMode.ORIGINAL)
        return publishFile(app, source, fileName, targetDocumentUri) { pct ->
            onUpdate(job.copy(progressPercent = pct))
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun exportWithHud(
        app: Context,
        request: TripExportRequest,
        job: ExportJobSnapshot,
        targetDocumentUri: Uri?,
        onUpdate: (ExportJobSnapshot) -> Unit,
    ): Uri {
        val source = request.files.video
        if (!source.isFile || source.length() == 0L) throw IOException("Original video is missing")
        if (!ExportJobStore.hasExportSpace(request.files)) {
            throw IOException("Not enough free storage to export video with HUD")
        }
        val tileStore = OsmTileStore.shared(app)
        val neededTiles = request.timeline?.gpsTrack?.collectRequiredOsmTiles(job.layout).orEmpty()
        if (neededTiles.isNotEmpty()) {
            val cached = tileStore.prefetch(neededTiles)
            Log.i(TAG, "prefetched $cached/${neededTiles.size} OSM tiles for export ${job.jobId}")
        }
        val tempFile = File(request.files.dir, "export-${job.jobId}.tmp.mp4")
        val overlay = HudBitmapOverlay(
            request = request,
            layout = job.layout,
            tileStore = tileStore,
            designPackStore = HudDesignPackStore.shared(app),
        )
        try {
            runTransformer(app, source, tempFile, overlay) { encodePct ->
                val scaled = (encodePct * MAX_ENCODE_PROGRESS) / FULL_PROGRESS
                onUpdate(job.copy(progressPercent = scaled))
            }
            Log.i(
                TAG,
                "rendered ${job.jobId} rev=${job.layoutRevision} delay=${job.hudDelayMs}ms " +
                    "frames=${overlay.evaluatedFrames} redraws=${overlay.redrawnFrames}",
            )
            val fileName = suggestedFileName(request.manifest.id, ExportMode.WITH_HUD)
            return publishFile(app, tempFile, fileName, targetDocumentUri) { copyPct ->
                val scaled = MAX_ENCODE_PROGRESS + ((FULL_PROGRESS - MAX_ENCODE_PROGRESS) * copyPct) / FULL_PROGRESS
                onUpdate(job.copy(progressPercent = scaled))
            }
        } finally {
            tempFile.delete()
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun runTransformer(
        app: Context,
        source: File,
        tempOutput: File,
        overlay: HudBitmapOverlay,
        onProgress: (Int) -> Unit,
    ) = coroutineScope {
        tempOutput.delete()
        val overlayEffect = OverlayEffect(ImmutableList.of<TextureOverlay>(overlay))
        val edited = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(source)))
            .setEffects(Effects(emptyList(), listOf(overlayEffect)))
            .build()

        withContext(Dispatchers.Main) {
            var activeTransformer: Transformer? = null
            val pollJob = launch {
                val holder = ProgressHolder()
                while (isActive) {
                    val t = activeTransformer
                    if (t != null && t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(holder.progress.coerceIn(0, FULL_PROGRESS))
                    }
                    delay(PROGRESS_POLL_MS)
                }
            }
            try {
                suspendCancellableCoroutine<Unit> { cont ->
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
                    activeTransformer = transformer
                    cont.invokeOnCancellation { transformer.cancel() }
                    transformer.start(edited, tempOutput.absolutePath)
                }
            } finally {
                pollJob.cancel()
            }
        }
    }

    private suspend fun publishFile(
        app: Context,
        source: File,
        displayName: String,
        targetDocumentUri: Uri?,
        onProgress: (Int) -> Unit,
    ): Uri = coroutineScope {
        val resolver = app.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && targetDocumentUri == null) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/TVSRide")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("MediaStore refused new video entry")
            var completed = false
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    source.inputStream().use { input ->
                        copyWithProgress(input, out, source.length(), onProgress) { ensureActive() }
                    }
                } ?: throw IOException("Cannot open MediaStore output stream")
                val ready = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, ready, null, null)
                completed = true
            } finally {
                if (!completed) runCatching { resolver.delete(uri, null, null) }
            }
            uri
        } else {
            val uri = targetDocumentUri ?: throw IOException("Choose a destination file to export")
            resolver.openOutputStream(uri)?.use { out ->
                source.inputStream().use { input ->
                    copyWithProgress(input, out, source.length(), onProgress) { ensureActive() }
                }
            } ?: throw IOException("Cannot open selected destination")
            uri
        }
    }

    private fun persistAndNotify(
        files: TripFiles,
        job: ExportJobSnapshot,
        onUpdate: (ExportJobSnapshot) -> Unit,
    ) {
        runCatching { ExportJobStore.save(files, job) }
        onUpdate(job)
    }

    internal fun copyWithProgress(
        input: InputStream,
        out: OutputStream,
        totalBytes: Long,
        onProgress: (Int) -> Unit,
        checkActive: () -> Unit = {},
    ) {
        val buf = ByteArray(BUFFER_BYTES)
        var copied = 0L
        while (true) {
            checkActive()
            val read = input.read(buf)
            if (read < 0) break
            out.write(buf, 0, read)
            copied += read
            if (totalBytes > 0L) {
                onProgress(((copied * FULL_PROGRESS) / totalBytes).toInt().coerceIn(0, FULL_PROGRESS))
            }
        }
        out.flush()
    }
}
