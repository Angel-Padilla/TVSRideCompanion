package dev.tvsopen.trip

import android.content.Context
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import dev.tvsopen.log.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owns CameraX provider loading, multi-lens capability probing, `Preview` +
 * `VideoCapture` construction, physical-sensor pinning fallback, and lifecycle
 * state transitions for [TripCaptureController].
 */
@Suppress("TooManyFunctions") // cohesive CameraX hardware lifecycle and multi-lens binding coordinator
internal class TripCameraBinder(
    private val app: Context,
    private val onCameraError: (Throwable) -> Unit,
) : LifecycleOwner {
    private val registry = LifecycleRegistry(this).apply {
        currentState = Lifecycle.State.CREATED
    }
    override val lifecycle: Lifecycle get() = registry

    private val _capabilities = MutableStateFlow(SupportedVideoCapabilities())
    val capabilities: StateFlow<SupportedVideoCapabilities> = _capabilities.asStateFlow()

    var cameraSystem: ProbedCameraSystem? = null
        private set
    var cameraAeRanges: Set<IntRange> = emptySet()
        private set
    private val unpinnedPhysicalIds: MutableSet<String> = HashSet()

    private var recorder: Recorder? = null
    var videoCapture: VideoCapture<Recorder>? = null
        private set
    var previewSurface: Preview.SurfaceProvider? = null
    private var previewUseCase: Preview? = null
    var provider: ProcessCameraProvider? = null
        private set

    fun setLifecycleResumed() {
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun setLifecycleCreated() {
        registry.currentState = Lifecycle.State.CREATED
    }

    fun withCameraProvider(block: (ProcessCameraProvider) -> Unit) {
        val cached = provider
        if (cached != null) {
            runCatching { block(cached) }.onFailure(onCameraError)
        } else {
            val future = ProcessCameraProvider.getInstance(app)
            future.addListener(
                {
                    runCatching {
                        val loaded = future.get()
                        provider = loaded
                        block(loaded)
                    }.onFailure(onCameraError)
                },
                ContextCompat.getMainExecutor(app),
            )
        }
    }

    fun probeCapabilitiesIfNeeded(
        p: ProcessCameraProvider,
        currentSettings: TripVideoSettings,
        isIdle: Boolean,
        onSettingsResolved: (TripVideoSettings) -> Unit,
    ) {
        if (_capabilities.value.probed) return
        val probed = TripCameraLensHardware.probe(p)
        if (probed.lenses.isEmpty()) return
        cameraSystem = probed
        refreshLensCapabilities(probed, currentSettings.lensId)
        val resolved = _capabilities.value.resolve(currentSettings)
        onSettingsResolved(resolved)
        if (resolved != currentSettings && isIdle) {
            recorder = null
            videoCapture = null
        }
    }

    fun refreshLensCapabilities(system: ProbedCameraSystem, desiredLensId: String?) {
        val caps = system.capabilitiesFor(desiredLensId)
        val activeLens = caps.activeLens(desiredLensId)
        cameraAeRanges = activeLens?.let { system.profilesById[it.id]?.aeFpsRanges }.orEmpty()
        _capabilities.value = caps
    }

    fun currentLens(settings: TripVideoSettings): TripCameraLens? =
        _capabilities.value.activeLens(settings.lensId)

    fun shouldPinPhysical(lens: TripCameraLens?): Boolean =
        lens?.physicalCameraId != null && lens.id !in unpinnedPhysicalIds

    fun ensureVideoCapture(settings: TripVideoSettings): VideoCapture<Recorder> =
        videoCapture ?: rebuildVideoCapture(settings)

    fun rebuildVideoCapture(
        settings: TripVideoSettings,
        pinPhysical: Boolean = shouldPinPhysical(_capabilities.value.activeLens(settings.lensId)),
    ): VideoCapture<Recorder> {
        val targetQuality = settings.quality.toCameraQuality()
        val selector = QualitySelector.from(
            targetQuality,
            FallbackStrategy.lowerQualityOrHigherThan(targetQuality),
        )
        val builtRecorder = Recorder.Builder().setQualitySelector(selector).build()
        val fpsRange = SupportedVideoCapabilities.bestAeFpsRange(settings.frameRate.fps, cameraAeRanges)
        val lens = _capabilities.value.activeLens(settings.lensId)
        val builtCapture = TripCameraLensHardware.buildVideoCapture(
            recorder = builtRecorder,
            fpsRange = fpsRange,
            lens = lens,
            pinPhysicalCamera = pinPhysical,
        )
        recorder = builtRecorder
        videoCapture = builtCapture
        return builtCapture
    }

    fun bindIdlePreviewAndVideo(
        p: ProcessCameraProvider,
        vc: VideoCapture<Recorder>,
        surface: Preview.SurfaceProvider,
        settings: TripVideoSettings,
    ) {
        val lens = currentLens(settings)
        val selector = TripCameraLensHardware.selectorFor(lens)
        val pinPhysical = shouldPinPhysical(lens)
        previewUseCase?.setSurfaceProvider(null)
        val preview = TripCameraLensHardware.buildPreview(lens, pinPhysical).also {
            it.setSurfaceProvider(surface)
        }
        previewUseCase = preview
        p.unbindAll()
        runCatching {
            p.bindToLifecycle(this, selector, preview, vc)
        }.onFailure { err ->
            if (pinPhysical && lens != null && lens.isDefaultBack) {
                Log.w(TAG, "primary physical lens pin refused (${err.message}); binding logical sensor")
                unpinnedPhysicalIds += lens.id
                preview.setSurfaceProvider(null)
                val fallbackPreview = TripCameraLensHardware.buildPreview(lens, pinPhysicalCamera = false)
                    .also { it.setSurfaceProvider(surface) }
                previewUseCase = fallbackPreview
                val fallbackVc = rebuildVideoCapture(settings, pinPhysical = false)
                p.unbindAll()
                p.bindToLifecycle(this, selector, fallbackPreview, fallbackVc)
            } else {
                throw err
            }
        }
    }

    fun reattachPreviewDuringRecording(
        p: ProcessCameraProvider,
        vc: VideoCapture<Recorder>,
        surface: Preview.SurfaceProvider,
        settings: TripVideoSettings,
    ) {
        val lens = currentLens(settings)
        val selector = TripCameraLensHardware.selectorFor(lens)
        val pinPhysical = shouldPinPhysical(lens)
        previewUseCase?.let { old ->
            old.setSurfaceProvider(null)
            runCatching { p.unbind(old) }
        }
        val preview = TripCameraLensHardware.buildPreview(lens, pinPhysical).also {
            it.setSurfaceProvider(surface)
        }
        previewUseCase = preview
        runCatching {
            if (p.isBound(vc)) {
                p.bindToLifecycle(this, selector, preview)
            } else {
                p.bindToLifecycle(this, selector, preview, vc)
            }
        }.onFailure { err ->
            Log.w(TAG, "preview re-attach skipped while recording: ${err.message}")
            preview.setSurfaceProvider(null)
            previewUseCase = null
        }
    }

    fun detachPreview(isIdle: Boolean) {
        previewSurface = null
        val oldPreview = previewUseCase
        previewUseCase = null
        oldPreview?.setSurfaceProvider(null)
        if (isIdle) {
            releaseCameraHardware()
        } else if (oldPreview != null) {
            runCatching { provider?.unbind(oldPreview) }
        }
    }

    fun releaseIfNoPreview() {
        if (previewSurface == null) {
            releaseCameraHardware()
        }
    }

    fun releaseCameraHardware(target: ProcessCameraProvider? = provider) {
        previewUseCase?.setSurfaceProvider(null)
        previewUseCase = null
        runCatching { target?.unbindAll() }
        registry.currentState = Lifecycle.State.CREATED
    }

    private companion object {
        const val TAG = "TripCameraBind"

        fun TripVideoQuality.toCameraQuality(): Quality = when (this) {
            TripVideoQuality.SD -> Quality.SD
            TripVideoQuality.HD -> Quality.HD
            TripVideoQuality.FHD -> Quality.FHD
            TripVideoQuality.UHD -> Quality.UHD
        }
    }
}
