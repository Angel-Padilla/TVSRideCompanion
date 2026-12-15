package dev.tvsopen.trip

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Range
import android.view.Surface
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.DynamicRange
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.ExperimentalPersistentRecording
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import dev.tvsopen.log.Log
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.protocol.DriverRegistry
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.GattStage
import dev.tvsopen.session.LinkDiagnosticsSnapshot
import dev.tvsopen.session.Session
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Process-scoped trip capture controller: CameraX preview and persistent video
 * recording, selectable quality and frame rate, the telemetry journal, and the
 * foreground [TripRecordingService] that keeps capture running across app
 * switches or in-app screen blackout.
 *
 * Main-thread API. File work runs on [io]; CameraX events arrive on the main
 * executor.
 */
@Suppress("TooManyFunctions") // one capture's whole lifecycle, kept together
class TripCaptureController private constructor(private val app: Context) {

    enum class Phase { IDLE, STARTING, RECORDING, FINALIZING }

    /** What the last capture produced, for the screen to report. */
    data class Result(
        val tripId: String,
        val state: CaptureState,
        val playable: Boolean,
        val report: SyncReport,
        val framesRecorded: Int,
        val framesDropped: Int,
        val telemetryDiagnostic: String? = null,
        val error: String?,
    )

    data class State(
        val phase: Phase = Phase.IDLE,
        val recordedNanos: Long = 0,
        val clipFrames: Int = 0,
        val clipDropped: Int = 0,
        val clipGpsFixes: Int = 0,
        val liveGpsSpeedKmh: Double? = null,
        val clipFamilies: Map<Int, Int> = emptyMap(),
        val clipRejectedStart: Long = 0L,
        val tripId: String? = null,
        val last: Result? = null,
        /** Camera or storage problem the rider should see. */
        val error: String? = null,
    )

    /** Controller-owned lifecycle so backgrounding MainActivity does not close the camera. */
    private class CaptureLifecycle : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.CREATED
        }
        override val lifecycle: Lifecycle get() = registry
    }

    /** Everything one running capture owns. Touched on the main thread. */
    private class Active(
        val files: TripFiles,
        val manifest: TripManifest,
        val telemetry: TelemetryRecorder,
        val settings: TripVideoSettings,
        val requestNs: Long,
        val rejectedAtStart: Long,
    ) {
        val sampler = StatusSampler()
        var startNs: Long? = null
        var recording: Recording? = null
        var lastNotifiedSecond: Long = -1L
    }

    val store = TripStore(File(app.filesDir, TRIPS_DIR))
    val state: StateFlow<State> get() = liveState

    private val prefs = RidePrefs.load(app)
    val roninKeepaliveFlow: StateFlow<Boolean> get() = prefs.roninKeepaliveFlow

    fun setRoninKeepalive(enabled: Boolean) {
        prefs.roninKeepalive = enabled
    }
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recovery = io.async { recoverTrips() }

    private val _videoSettings = MutableStateFlow(
        TripVideoSettings(
            quality = TripVideoQuality.fromId(prefs.tripVideoQuality),
            frameRate = TripFrameRate.fromFps(prefs.tripFrameRate),
        ),
    )
    val videoSettings: StateFlow<TripVideoSettings> = _videoSettings.asStateFlow()

    private val _capabilities = MutableStateFlow(SupportedVideoCapabilities())
    val capabilities: StateFlow<SupportedVideoCapabilities> = _capabilities.asStateFlow()

    private val captureLifecycle = CaptureLifecycle()
    private val gpsTracker = TripGpsTracker(app)
    private var cameraAeRanges: Set<IntRange> = emptySet()
    private var recorder: Recorder? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var previewSurface: Preview.SurfaceProvider? = null
    private var previewUseCase: Preview? = null
    private var provider: ProcessCameraProvider? = null
    private var active: Active? = null
    private var stopBeforeRecord = false

    private val isIdle: Boolean
        get() = active == null && _liveState.value.phase == Phase.IDLE

    /** Attach the viewfinder surface; safe both while idle and mid-recording. */
    fun attachPreview(surface: Preview.SurfaceProvider) {
        previewSurface = surface
        withCameraProvider { p ->
            probeCapabilitiesIfNeeded(p)
            val vc = ensureVideoCapture()
            val activeSurface = previewSurface
            if (activeSurface != null) {
                captureLifecycle.registry.currentState = Lifecycle.State.RESUMED
                bindWithPreview(p, vc, activeSurface)
            } else if (isIdle) {
                releaseCameraHardware(p)
            }
        }
    }

    /**
     * Detach the viewfinder surface.
     *
     * When idle, releases the camera hardware completely. While a clip is
     * recording, unbinds only [Preview] so [VideoCapture] continues encoding in
     * the background or while the screen is blacked out.
     */
    fun detachPreview() {
        previewSurface = null
        val oldPreview = previewUseCase
        previewUseCase = null
        oldPreview?.setSurfaceProvider(null)
        if (isIdle) {
            releaseCameraHardware(provider)
        } else if (oldPreview != null) {
            runCatching { provider?.unbind(oldPreview) }
        }
    }

    fun setQuality(quality: TripVideoQuality) {
        if (isIdle) applySettings(_videoSettings.value.copy(quality = quality))
    }

    fun setFrameRate(frameRate: TripFrameRate) {
        if (isIdle) applySettings(_videoSettings.value.copy(frameRate = frameRate))
    }

    /**
     * Start a trip: create its files, start the telemetry journal, then ask
     * CameraX to record persistently under [TripRecordingService].
     */
    fun start(
        model: VehicleModel,
        audio: Boolean,
        vehicleConnected: Boolean,
        rotation: Int = Surface.ROTATION_0,
        gps: Boolean = true,
    ) {
        if (_liveState.value.phase != Phase.IDLE) return
        val chosen = _videoSettings.value
        stopBeforeRecord = false
        val rejectedBase = Session.linkDiagnostics.value.rejectedCount
        _liveState.update {
            it.copy(
                phase = Phase.STARTING,
                recordedNanos = 0,
                clipFrames = 0,
                clipDropped = 0,
                clipGpsFixes = 0,
                liveGpsSpeedKmh = null,
                clipFamilies = emptyMap(),
                clipRejectedStart = rejectedBase,
                error = null,
            )
        }
        io.launch {
            val prepared = runCatching { prepare(model, audio, vehicleConnected, chosen) }
            withContext(Dispatchers.Main) {
                prepared.fold(
                    onSuccess = { capture ->
                        if (stopBeforeRecord) {
                            abortBeforeRecord(capture)
                        } else {
                            startCameraRecording(capture, audio, gps, rotation)
                        }
                    },
                    onFailure = { err ->
                        releaseCameraIfNoPreview()
                        fail("Cannot start the trip: ${err.message}")
                    },
                )
            }
        }
    }

    /** Ask CameraX to finalize the clip. The result arrives as [State.last]. */
    fun stop() {
        val capture = active
        if (capture != null) {
            capture.recording?.stop()
            _liveState.update { it.copy(phase = Phase.FINALIZING) }
        } else if (_liveState.value.phase == Phase.STARTING) {
            stopBeforeRecord = true
            _liveState.update { it.copy(phase = Phase.FINALIZING) }
        }
    }

    fun clearError() = _liveState.update { it.copy(error = null) }

    suspend fun list(): List<TripEntry> = withContext(Dispatchers.IO) {
        recovery.await()
        store.list()
    }

    /** Delete a trip; refused for the one being recorded. */
    suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        id != _liveState.value.tripId && store.delete(id)
    }

    private fun applySettings(desired: TripVideoSettings) {
        val caps = _capabilities.value
        val next = if (caps.probed) caps.resolve(desired) else desired
        prefs.tripVideoQuality = next.quality.id
        prefs.tripFrameRate = next.frameRate.fps
        if (next != _videoSettings.value || videoCapture == null) {
            _videoSettings.value = next
            val vc = rebuildVideoCapture(next)
            val p = provider
            val surface = previewSurface
            if (p != null && surface != null) {
                captureLifecycle.registry.currentState = Lifecycle.State.RESUMED
                bindIdlePreviewAndVideo(p, vc, surface)
            }
        }
    }

    private fun withCameraProvider(block: (ProcessCameraProvider) -> Unit) {
        val cached = provider
        if (cached != null) {
            runCatching { block(cached) }.onFailure(::reportCameraError)
        } else {
            val future = ProcessCameraProvider.getInstance(app)
            future.addListener(
                {
                    runCatching {
                        val loaded = future.get()
                        provider = loaded
                        block(loaded)
                    }.onFailure(::reportCameraError)
                },
                ContextCompat.getMainExecutor(app),
            )
        }
    }

    private fun reportCameraError(err: Throwable) {
        Log.e(TAG, "camera bind failed", err)
        _liveState.update { s -> s.copy(error = "Camera unavailable: ${err.message}") }
    }

    private fun probeCapabilitiesIfNeeded(p: ProcessCameraProvider) {
        if (_capabilities.value.probed) return
        val backInfo = CameraSelector.DEFAULT_BACK_CAMERA.filter(p.availableCameraInfos).firstOrNull() ?: return
        val caps = readCapabilities(backInfo)
        cameraAeRanges = backInfo.supportedFrameRateRanges.map { it.lower..it.upper }.toSet()
        _capabilities.value = caps
        val resolved = caps.resolve(_videoSettings.value)
        if (resolved != _videoSettings.value && isIdle) {
            _videoSettings.value = resolved
            recorder = null
            videoCapture = null
        }
    }

    private fun readCapabilities(info: CameraInfo): SupportedVideoCapabilities {
        val rawQualities = Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR)
        val mapped = rawQualities.mapNotNull(::fromCameraQuality).toSet()
        val ranges = info.supportedFrameRateRanges.map { it.lower..it.upper }
        return SupportedVideoCapabilities.fromCamera(mapped, ranges)
    }

    private fun ensureVideoCapture(): VideoCapture<Recorder> =
        videoCapture ?: rebuildVideoCapture(_videoSettings.value)

    private fun rebuildVideoCapture(settings: TripVideoSettings): VideoCapture<Recorder> {
        val targetQuality = settings.quality.toCameraQuality()
        val selector = QualitySelector.from(
            targetQuality,
            FallbackStrategy.lowerQualityOrHigherThan(targetQuality),
        )
        val builtRecorder = Recorder.Builder().setQualitySelector(selector).build()
        val fpsRange = SupportedVideoCapabilities.bestAeFpsRange(settings.frameRate.fps, cameraAeRanges)
        val builtCapture = VideoCapture.Builder(builtRecorder)
            .setTargetFrameRate(Range(fpsRange.first, fpsRange.last))
            .build()
        recorder = builtRecorder
        videoCapture = builtCapture
        return builtCapture
    }

    private fun bindWithPreview(
        p: ProcessCameraProvider,
        vc: VideoCapture<Recorder>,
        surface: Preview.SurfaceProvider,
    ) {
        if (isIdle) {
            bindIdlePreviewAndVideo(p, vc, surface)
        } else {
            reattachPreviewDuringRecording(p, vc, surface)
        }
    }

    private fun bindIdlePreviewAndVideo(
        p: ProcessCameraProvider,
        vc: VideoCapture<Recorder>,
        surface: Preview.SurfaceProvider,
    ) {
        previewUseCase?.setSurfaceProvider(null)
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(surface) }
        previewUseCase = preview
        p.unbindAll()
        p.bindToLifecycle(captureLifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, vc)
    }

    private fun reattachPreviewDuringRecording(
        p: ProcessCameraProvider,
        vc: VideoCapture<Recorder>,
        surface: Preview.SurfaceProvider,
    ) {
        previewUseCase?.let { old ->
            old.setSurfaceProvider(null)
            runCatching { p.unbind(old) }
        }
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(surface) }
        previewUseCase = preview
        runCatching {
            if (p.isBound(vc)) {
                p.bindToLifecycle(captureLifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview)
            } else {
                p.bindToLifecycle(captureLifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, vc)
            }
        }.onFailure { err ->
            // Keep the active clip safe if a HAL refuses dynamic preview attach mid-recording.
            Log.w(TAG, "preview re-attach skipped while recording: ${err.message}")
            preview.setSurfaceProvider(null)
            previewUseCase = null
        }
    }

    private fun startCameraRecording(capture: Active, audio: Boolean, gps: Boolean, rotation: Int) {
        if (!hasPermission(Manifest.permission.CAMERA)) {
            abortWithFailure(capture, "Camera permission is required to record")
            return
        }
        withCameraProvider { p ->
            probeCapabilitiesIfNeeded(p)
            val vc = ensureVideoCapture()
            captureLifecycle.registry.currentState = Lifecycle.State.RESUMED
            if (!p.isBound(vc)) {
                val surface = previewSurface
                if (surface != null) {
                    bindIdlePreviewAndVideo(p, vc, surface)
                } else {
                    p.unbindAll()
                    p.bindToLifecycle(captureLifecycle, CameraSelector.DEFAULT_BACK_CAMERA, vc)
                }
            }
            record(capture, vc, audio, gps, rotation)
        }
    }

    @Throws(IOException::class)
    private suspend fun prepare(
        model: VehicleModel,
        audio: Boolean,
        connected: Boolean,
        settings: TripVideoSettings,
    ): Active {
        recovery.await()
        if (!store.hasCaptureSpace()) throw IOException("not enough free storage to start recording")
        val wallMs = System.currentTimeMillis()
        val catalog = DriverRegistry.forModel(model).signalCatalog
        val manifest = TripManifest(
            id = TripStore.newId(wallMs),
            vehicle = model.id,
            catalogId = catalog?.id,
            catalogRevision = catalog?.revision,
            createdWallMs = wallMs,
            state = CaptureState.PREPARING,
            audioRequested = audio,
            requestedQuality = settings.quality.id,
            requestedFps = settings.frameRate.fps,
            rideSummaryId = activeRideId(),
        )
        val files = store.create(manifest)
        val header = JournalHeader(
            vehicle = model.id,
            catalogId = catalog?.id.orEmpty(),
            catalogRevision = catalog?.revision ?: 0,
            monoStartNs = SystemClock.elapsedRealtimeNanos(),
            wallStartMs = wallMs,
        )
        val writer = TelemetryJournalWriter(files.telemetry.bufferedWriter(), header)
        val telemetry = TelemetryRecorder(writer, io, connectedAtStart = connected)
        if (!TelemetryTap.attach(telemetry)) {
            telemetry.stop(SystemClock.elapsedRealtimeNanos())
            throw IOException("another recording holds the telemetry tap")
        }
        return Active(
            files = files,
            manifest = manifest,
            telemetry = telemetry,
            settings = settings,
            requestNs = SystemClock.elapsedRealtimeNanos(),
            rejectedAtStart = Session.linkDiagnostics.value.rejectedCount,
        )
    }

    @SuppressLint("MissingPermission")
    @androidx.annotation.OptIn(ExperimentalPersistentRecording::class)
    private fun record(
        capture: Active,
        vc: VideoCapture<Recorder>,
        audio: Boolean,
        gps: Boolean,
        rotation: Int,
    ) {
        vc.targetRotation = rotation
        val micGranted = audio && hasPermission(Manifest.permission.RECORD_AUDIO)
        val gpsGranted = gps && gpsTracker.hasLocationPermission()
        TripRecordingService.start(
            context = app,
            withAudio = micGranted,
            statusText = "00:00 · ${capture.settings.summaryLabel}",
            withGps = gpsGranted,
        )
        if (gpsGranted) {
            gpsTracker.start(minMonoNanos = capture.telemetry.monoStartNs) { fix ->
                capture.telemetry.onGpsFix(fix)
                _liveState.update {
                    it.copy(
                        clipGpsFixes = capture.telemetry.liveGpsFixesQueued,
                        liveGpsSpeedKmh = capture.telemetry.liveGpsSpeedKmh,
                    )
                }
            }
        }
        val pending = vc.output
            .prepareRecording(app, FileOutputOptions.Builder(capture.files.video).build())
            .asPersistentRecording()
            .let { if (micGranted) it.withAudioEnabled() else it }
        active = capture
        _liveState.update { it.copy(tripId = capture.manifest.id) }
        runCatching {
            capture.recording = pending.start(ContextCompat.getMainExecutor(app)) { onEvent(capture, it) }
        }.onFailure { err ->
            Log.e(TAG, "recording did not start", err)
            active = null
            gpsTracker.stop()
            TripRecordingService.stop(app)
            abortWithFailure(capture, "Recording did not start: ${err.message}")
        }
    }

    private fun abortWithFailure(capture: Active, uiMessage: String) {
        gpsTracker.stop()
        releaseCameraIfNoPreview()
        io.launch {
            TelemetryTap.detach(capture.telemetry)
            capture.telemetry.stop(SystemClock.elapsedRealtimeNanos())
            runCatching {
                store.save(capture.files, capture.manifest.copy(state = CaptureState.FAILED, error = uiMessage))
            }
        }
        fail(uiMessage)
    }

    private fun onEvent(capture: Active, event: VideoRecordEvent) {
        val now = SystemClock.elapsedRealtimeNanos()
        val recorded = event.recordingStats.recordedDurationNanos
        when (event) {
            is VideoRecordEvent.Start -> {
                capture.startNs = now
                _liveState.update { it.copy(phase = Phase.RECORDING) }
                io.launch {
                    runCatching { store.save(capture.files, capture.manifest.copy(state = CaptureState.RECORDING)) }
                }
            }
            is VideoRecordEvent.Status -> {
                capture.sampler.offer(now, recorded)
                _liveState.update {
                    it.copy(
                        recordedNanos = recorded,
                        clipFrames = capture.telemetry.liveFramesQueued,
                        clipDropped = capture.telemetry.liveFramesDropped,
                        clipGpsFixes = capture.telemetry.liveGpsFixesQueued,
                        liveGpsSpeedKmh = capture.telemetry.liveGpsSpeedKmh,
                        clipFamilies = capture.telemetry.liveFamilyCounts,
                    )
                }
                notifyElapsedSecond(capture, recorded)
            }
            is VideoRecordEvent.Finalize -> handleFinalize(capture, event, now)
            else -> Unit
        }
    }

    private fun notifyElapsedSecond(capture: Active, recordedNanos: Long) {
        val seconds = recordedNanos.coerceAtLeast(0L) / NANOS_PER_SECOND
        if (seconds != capture.lastNotifiedSecond) {
            capture.lastNotifiedSecond = seconds
            TripRecordingService.updateNotification(
                context = app,
                statusText = "${formatClockSeconds(seconds)} · ${capture.settings.summaryLabel}",
            )
        }
    }

    private fun handleFinalize(capture: Active, event: VideoRecordEvent.Finalize, now: Long) {
        active = null
        gpsTracker.stop()
        TripRecordingService.stop(app)
        releaseCameraIfNoPreview()
        _liveState.update { it.copy(phase = Phase.FINALIZING) }
        val anchors = SyncAnchors(
            recordRequestMonoNs = capture.requestNs,
            startEventMonoNs = capture.startNs,
            finalizeEventMonoNs = now,
            status = capture.sampler.observations,
            videoZeroMonoNs = VideoZeroEstimate.estimate(capture.sampler.observations) ?: capture.startNs,
        )
        val error = if (event.hasError()) describe(event.error, event.cause) else null
        io.launch { finish(capture, anchors, now, error) }
    }

    private suspend fun finish(capture: Active, anchors: SyncAnchors, finalizeNs: Long, error: String?) {
        TelemetryTap.detach(capture.telemetry)
        val summary = capture.telemetry.stop(finalizeNs)
        val video = VideoProbe.read(capture.files.video)
        val state = when {
            video == null -> CaptureState.FAILED
            error != null -> CaptureState.INTERRUPTED
            else -> CaptureState.READY
        }
        val problems = listOfNotNull(
            error,
            "no playable video".takeIf { video == null },
            summary.error?.let { "telemetry not saved: ${it.message}" },
        ).joinToString("; ").ifEmpty { null }
        val diagNote = clipTelemetryDiagnosis(summary, capture.rejectedAtStart)
        val manifest = capture.manifest.copy(
            state = state,
            anchors = anchors,
            video = video,
            rideSummaryId = capture.manifest.rideSummaryId ?: activeRideId(),
            telemetryFrames = summary.framesWritten,
            telemetryDiagnostic = diagNote,
            error = problems,
        )
        runCatching { store.save(capture.files, manifest) }.onFailure { Log.e(TAG, "manifest not saved", it) }
        val report = SyncReport.from(anchors)
        logFinishedTrip(manifest, summary, video, report)
        val result = Result(
            tripId = manifest.id,
            state = state,
            playable = video != null,
            report = report,
            framesRecorded = summary.framesWritten,
            framesDropped = summary.framesDropped,
            telemetryDiagnostic = diagNote,
            error = problems,
        )
        _liveState.update {
            it.copy(
                phase = Phase.IDLE,
                tripId = null,
                recordedNanos = 0,
                clipFrames = 0,
                clipDropped = 0,
                clipGpsFixes = 0,
                liveGpsSpeedKmh = null,
                clipFamilies = emptyMap(),
                last = result,
            )
        }
    }

    private fun logFinishedTrip(
        manifest: TripManifest,
        summary: RecordingSummary,
        video: VideoInfo?,
        report: SyncReport,
    ) {
        val familiesText = LinkDiagnosticsSnapshot.formatFamilyCounts(summary.familyCounts)
        val videoText = video?.let { "${it.width}x${it.height}r${it.rotationDegrees} ${it.durationUs}us" }
        Log.i(
            TAG,
            "trip ${manifest.id} ${manifest.state} frames=${summary.framesWritten} " +
                "dropped=${summary.framesDropped} gps=${summary.gpsFixesWritten} families=$familiesText " +
                "video=$videoText req=${manifest.requestedQuality}@${manifest.requestedFps}fps " +
                "startup=${report.startupMs}ms startLag=${report.startEventLagMs}ms " +
                "spread=${report.earlySpreadMs}ms drift=${report.driftMs}ms",
        )
    }

    private fun clipTelemetryDiagnosis(summary: RecordingSummary, rejectedAtStart: Long): String? {
        val missing = LinkDiagnosticsSnapshot.CORE_RIDE_FAMILIES.filter { (summary.familyCounts[it] ?: 0) == 0 }
        return when {
            summary.framesWritten == 0 -> zeroFramesDiagnosis(rejectedAtStart)
            missing.isNotEmpty() ->
                "partial stream: missing ${LinkDiagnosticsSnapshot.formatFrameIds(missing)} " +
                    "(received ${LinkDiagnosticsSnapshot.formatFamilyCounts(summary.familyCounts)})"
            else -> null
        }
    }

    private fun zeroFramesDiagnosis(rejectedAtStart: Long): String {
        val diag = Session.linkDiagnostics.value
        val clipRejected = (diag.rejectedCount - rejectedAtStart).coerceAtLeast(0L)
        return when {
            clipRejected > 0L ->
                "$clipRejected non-telemetry packets (${diag.lastRejection?.summary ?: "rejected"})"
            diag.stage == GattStage.DISCONNECTED ->
                diag.lastSetupFailure?.let { "disconnected: $it" } ?: "vehicle was disconnected"
            diag.stage == GattStage.SERVICE_MISSING || diag.stage == GattStage.SUBSCRIBE_FAILED ->
                diag.stageDetail ?: diag.stage.name
            diag.stage == GattStage.SUBSCRIBED ->
                "subscribed, 0 BLE notifications received from bike"
            else ->
                "GATT stuck in ${diag.stage.name.lowercase()}"
        }
    }

    private fun recoverTrips(): List<TripEntry> = store.recoverInterrupted().map { entry ->
        if (entry.manifest.video != null || !entry.files.video.isFile) {
            entry
        } else {
            val probed = VideoProbe.read(entry.files.video)
            if (probed == null) {
                entry
            } else {
                val updated = entry.manifest.copy(video = probed)
                runCatching { store.save(entry.files, updated) }
                entry.copy(manifest = updated)
            }
        }
    }

    private fun abortBeforeRecord(capture: Active) {
        gpsTracker.stop()
        TripRecordingService.stop(app)
        releaseCameraIfNoPreview()
        val now = SystemClock.elapsedRealtimeNanos()
        io.launch {
            finish(capture, SyncAnchors(recordRequestMonoNs = capture.requestNs), now, "stopped before camera started")
        }
    }

    private fun releaseCameraIfNoPreview() {
        if (previewSurface == null) {
            releaseCameraHardware(provider)
        }
    }

    private fun releaseCameraHardware(p: ProcessCameraProvider?) {
        previewUseCase?.setSurfaceProvider(null)
        previewUseCase = null
        runCatching { p?.unbindAll() }
        captureLifecycle.registry.currentState = Lifecycle.State.CREATED
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED

    private fun activeRideId(): String? = Session.rides.value.firstOrNull { it.inProgress }?.startedAt?.toString()

    private fun fail(message: String) {
        _liveState.update { it.copy(phase = Phase.IDLE, tripId = null, error = message) }
    }

    private fun describe(code: Int, cause: Throwable?): String {
        val what = when (code) {
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> "camera closed before Stop"
            VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> "storage full"
            VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED -> "encoder failed"
            VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> "no video data"
            VideoRecordEvent.Finalize.ERROR_RECORDER_ERROR -> "recorder error"
            else -> "CameraX error $code"
        }
        return cause?.message?.let { "$what ($it)" } ?: what
    }

    companion object {
        private const val TAG = "TripCapture"
        private const val TRIPS_DIR = "trips"
        private const val NANOS_PER_SECOND = 1_000_000_000L
        private const val SECONDS_PER_MINUTE = 60L
        private const val SECONDS_PER_HOUR = 3_600L

        private val _liveState = MutableStateFlow(State())

        /**
         * Live capture state observable from Home or notifications without
         * instantiating CameraX or touching disk when idle.
         */
        val liveState: StateFlow<State> = _liveState.asStateFlow()

        val isBusy: Boolean
            get() = _liveState.value.phase != Phase.IDLE

        // Holds only the application context, which lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: TripCaptureController? = null

        fun get(context: Context): TripCaptureController =
            instance ?: synchronized(this) {
                instance ?: TripCaptureController(context.applicationContext).also { instance = it }
            }

        /** Stop an active capture if one is running; safe when never initialized. */
        fun stopActive() {
            instance?.stop()
        }

        private fun TripVideoQuality.toCameraQuality(): Quality = when (this) {
            TripVideoQuality.SD -> Quality.SD
            TripVideoQuality.HD -> Quality.HD
            TripVideoQuality.FHD -> Quality.FHD
            TripVideoQuality.UHD -> Quality.UHD
        }

        private fun fromCameraQuality(quality: Quality): TripVideoQuality? = when (quality) {
            Quality.SD -> TripVideoQuality.SD
            Quality.HD -> TripVideoQuality.HD
            Quality.FHD -> TripVideoQuality.FHD
            Quality.UHD -> TripVideoQuality.UHD
            else -> null
        }

        private fun formatClockSeconds(totalSeconds: Long): String {
            val h = totalSeconds / SECONDS_PER_HOUR
            val m = totalSeconds % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
            val s = totalSeconds % SECONDS_PER_MINUTE
            return if (h > 0) {
                String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.ROOT, "%02d:%02d", m, s)
            }
        }
    }
}
