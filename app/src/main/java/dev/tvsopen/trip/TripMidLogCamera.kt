package dev.tvsopen.trip

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.Surface
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import dev.tvsopen.log.Log
import java.io.File
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Hardware and trip inputs for an on-demand snapshot or short video clip during a logged trip. */
internal class MidLogCaptureContext(
    val provider: ProcessCameraProvider,
    val files: TripFiles,
    val monoStartNs: Long,
    val lens: TripCameraLens?,
    val pinPhysical: Boolean,
    val rotation: Int = Surface.ROTATION_0,
)

/**
 * On-demand snapshot and short-video-clip CameraX helper used while a
 * [TripCaptureMode.LOG_ONLY] trip is running.
 */
internal class TripMidLogCamera(
    private val app: Context,
    private val store: TripStore,
    private val io: CoroutineScope,
    private val lifecycleOwner: LifecycleOwner,
) {
    private var activeClipRecording: Recording? = null
    private var activeClipProvider: ProcessCameraProvider? = null
    private var snapshotInFlight = false

    val isRecordingShortClip: Boolean
        get() = activeClipRecording != null

    fun snapPhoto(
        ctx: MidLogCaptureContext,
        onResult: (Result<SummaryMediaItem>) -> Unit,
    ) {
        val preflightError = checkReady("Allow Camera permission to take a mid-ride snapshot", ctx.files)
        if (preflightError != null) {
            onResult(Result.failure(IllegalStateException(preflightError)))
            return
        }
        val tUs = elapsedTripUs(ctx.monoStartNs)
        val fileName = "snap-${tUs / MICROS_PER_MILLI}ms-${System.currentTimeMillis()}.jpg"
        val destFile = File(ctx.files.mediaDir, fileName)
        val imageCapture = TripCameraLensHardware.buildImageCapture(ctx.lens, ctx.rotation, ctx.pinPhysical)

        snapshotInFlight = true
        val bound = runCatching {
            ctx.provider.unbindAll()
            ctx.provider.bindToLifecycle(lifecycleOwner, TripCameraLensHardware.selectorFor(ctx.lens), imageCapture)
        }
        if (bound.isFailure) {
            snapshotInFlight = false
            runCatching { ctx.provider.unbindAll() }
            onResult(Result.failure(bound.exceptionOrNull() ?: IllegalStateException("Camera bind failed")))
        } else {
            captureImageToFile(ctx, imageCapture, destFile, fileName, tUs, onResult)
        }
    }

    @Suppress("LongParameterList") // internal helper dispatching takePicture callback onto summary.json
    private fun captureImageToFile(
        ctx: MidLogCaptureContext,
        imageCapture: ImageCapture,
        destFile: File,
        fileName: String,
        tUs: Long,
        onResult: (Result<SummaryMediaItem>) -> Unit,
    ) {
        val options = ImageCapture.OutputFileOptions.Builder(destFile).build()
        imageCapture.takePicture(
            options,
            ContextCompat.getMainExecutor(app),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    snapshotInFlight = false
                    runCatching { ctx.provider.unbindAll() }
                    val item = SummaryMediaItem(
                        id = SummaryMediaItem.newId(),
                        kind = SummaryMediaKind.PHOTO,
                        placement = SummaryPlacementKind.POINT,
                        relativePath = "media/$fileName",
                        label = "Snapshot @ ${formatClock(tUs)}",
                        atUs = tUs,
                    )
                    persistItemAsync(ctx.files, item)
                    onResult(Result.success(item))
                }

                override fun onError(exception: ImageCaptureException) {
                    snapshotInFlight = false
                    runCatching { ctx.provider.unbindAll() }
                    Log.w(TAG, "mid-log snapshot failed: ${exception.message}")
                    onResult(Result.failure(exception))
                }
            },
        )
    }

    @SuppressLint("MissingPermission")
    @Suppress("LongParameterList") // short-clip recording session over active log context and chosen lens
    fun startShortClip(
        ctx: MidLogCaptureContext,
        settings: TripVideoSettings,
        aeRanges: Set<IntRange>,
        withAudio: Boolean,
        onStarted: () -> Unit,
        onFinished: (Result<SummaryMediaItem>) -> Unit,
    ) {
        val preflightError = checkReady("Allow Camera permission to record a short clip", ctx.files)
        if (preflightError != null) {
            onFinished(Result.failure(IllegalStateException(preflightError)))
            return
        }
        val startReqUs = elapsedTripUs(ctx.monoStartNs)
        val fileName = "clip-${startReqUs / MICROS_PER_MILLI}ms-${System.currentTimeMillis()}.mp4"
        val destFile = File(ctx.files.mediaDir, fileName)
        val vc = buildShortClipUseCase(ctx, settings, aeRanges)
        val bound = runCatching {
            ctx.provider.unbindAll()
            ctx.provider.bindToLifecycle(lifecycleOwner, TripCameraLensHardware.selectorFor(ctx.lens), vc)
        }
        if (bound.isFailure) {
            runCatching { ctx.provider.unbindAll() }
            onFinished(Result.failure(bound.exceptionOrNull() ?: IllegalStateException("Camera bind failed")))
        } else {
            launchClipRecording(ctx, vc, destFile, fileName, startReqUs, withAudio, onStarted, onFinished)
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("LongParameterList") // starts CameraX pending recording and routes Start/Finalize events
    private fun launchClipRecording(
        ctx: MidLogCaptureContext,
        vc: VideoCapture<Recorder>,
        destFile: File,
        fileName: String,
        initialStartUs: Long,
        withAudio: Boolean,
        onStarted: () -> Unit,
        onFinished: (Result<SummaryMediaItem>) -> Unit,
    ) {
        val micGranted = withAudio && hasPermission(Manifest.permission.RECORD_AUDIO)
        val pending = vc.output
            .prepareRecording(app, FileOutputOptions.Builder(destFile).build())
            .let { if (micGranted) it.withAudioEnabled() else it }
        var actualStartUs = initialStartUs
        activeClipProvider = ctx.provider
        runCatching {
            activeClipRecording = pending.start(ContextCompat.getMainExecutor(app)) { event ->
                if (event is VideoRecordEvent.Start) {
                    actualStartUs = elapsedTripUs(ctx.monoStartNs)
                    onStarted()
                } else if (event is VideoRecordEvent.Finalize) {
                    finalizeShortClip(ctx, event, destFile, fileName, actualStartUs, onFinished)
                }
            }
        }.onFailure { err ->
            activeClipRecording = null
            activeClipProvider = null
            runCatching { ctx.provider.unbindAll() }
            onFinished(Result.failure(err))
        }
    }

    @Suppress("LongParameterList") // finalizes short clip file and appends range span to summary.json
    private fun finalizeShortClip(
        ctx: MidLogCaptureContext,
        event: VideoRecordEvent.Finalize,
        destFile: File,
        fileName: String,
        actualStartUs: Long,
        onFinished: (Result<SummaryMediaItem>) -> Unit,
    ) {
        activeClipRecording = null
        activeClipProvider = null
        runCatching { ctx.provider.unbindAll() }
        val endUs = elapsedTripUs(ctx.monoStartNs).coerceAtLeast(actualStartUs + MIN_CLIP_SPAN_US)
        if (event.hasError() && !destFile.isFile) {
            onFinished(Result.failure(IllegalStateException("Short clip failed (${event.error})")))
        } else {
            val item = SummaryMediaItem(
                id = SummaryMediaItem.newId(),
                kind = SummaryMediaKind.VIDEO,
                placement = SummaryPlacementKind.RANGE,
                relativePath = "media/$fileName",
                label = "Clip @ ${formatClock(actualStartUs)}",
                startUs = actualStartUs,
                endUs = endUs,
            )
            persistItemAsync(ctx.files, item)
            onFinished(Result.success(item))
        }
    }

    private fun buildShortClipUseCase(
        ctx: MidLogCaptureContext,
        settings: TripVideoSettings,
        aeRanges: Set<IntRange>,
    ): VideoCapture<Recorder> {
        val quality = when (settings.quality) {
            TripVideoQuality.SD -> Quality.SD
            TripVideoQuality.HD -> Quality.HD
            TripVideoQuality.FHD -> Quality.FHD
            TripVideoQuality.UHD -> Quality.UHD
        }
        val recorder = Recorder.Builder()
            .setQualitySelector(QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(quality)))
            .build()
        val fpsRange = SupportedVideoCapabilities.bestAeFpsRange(settings.frameRate.fps, aeRanges)
        return TripCameraLensHardware.buildVideoCapture(recorder, fpsRange, ctx.lens, ctx.pinPhysical).also {
            it.targetRotation = ctx.rotation
        }
    }

    fun stopShortClipIfActive() {
        val rec = activeClipRecording ?: return
        activeClipRecording = null
        runCatching { rec.stop() }
        activeClipProvider?.let { p -> runCatching { p.unbindAll() } }
        activeClipProvider = null
    }

    private fun checkReady(permissionMessage: String, files: TripFiles): String? = when {
        !hasPermission(Manifest.permission.CAMERA) -> permissionMessage
        snapshotInFlight || activeClipRecording != null -> "Camera is busy with an active capture"
        !files.mediaDir.exists() && !files.mediaDir.mkdirs() -> "Cannot create trip media directory"
        else -> null
    }

    private fun persistItemAsync(files: TripFiles, item: SummaryMediaItem) {
        io.launch(Dispatchers.IO) {
            runCatching {
                val existing = store.loadSummary(files)
                store.saveSummary(files, existing.addItem(item))
            }.onFailure { err ->
                Log.w(TAG, "could not append mid-log media item: ${err.message}")
            }
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val TAG = "TripMidLogCam"
        const val NANOS_PER_MICRO = 1_000L
        const val MICROS_PER_MILLI = 1_000L
        const val MICROS_PER_SECOND = 1_000_000L
        const val SECONDS_PER_MINUTE = 60L
        const val MIN_CLIP_SPAN_US = 500_000L

        fun elapsedTripUs(monoStartNs: Long): Long =
            ((SystemClock.elapsedRealtimeNanos() - monoStartNs) / NANOS_PER_MICRO).coerceAtLeast(0L)

        fun formatClock(us: Long): String {
            val sec = (us.coerceAtLeast(0L)) / MICROS_PER_SECOND
            return String.format(Locale.ROOT, "%02d:%02d", sec / SECONDS_PER_MINUTE, sec % SECONDS_PER_MINUTE)
        }
    }
}
