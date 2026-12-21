package dev.tvsopen.trip

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.Surface
import androidx.camera.core.Preview
import androidx.camera.video.ExperimentalPersistentRecording
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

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
        val mode: TripCaptureMode = TripCaptureMode.RECORD_VIDEO,
        val telemetryDiagnostic: String? = null,
        val error: String?,
    )

    data class State(
        val phase: Phase = Phase.IDLE,
        val mode: TripCaptureMode = TripCaptureMode.RECORD_VIDEO,
        val recordedNanos: Long = 0,
        val clipFrames: Int = 0,
        val clipDropped: Int = 0,
        val clipGpsFixes: Int = 0,
        val clipBaroSamples: Int = 0,
        val liveGpsSpeedKmh: Double? = null,
        val liveTopSpeedKmh: Double? = null,
        val liveAltitudeM: Double? = null,
        val clipFamilies: Map<Int, Int> = emptyMap(),
        val clipRejectedStart: Long = 0L,
        val midLogSnapshots: Int = 0,
        val midLogClips: Int = 0,
        val midLogClipRecording: Boolean = false,
        val midLogMessage: String? = null,
        val tripId: String? = null,
        val last: Result? = null,
        /** Camera or storage problem the rider should see. */
        val error: String? = null,
    )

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
        var logTickerJob: Job? = null
        var lastNotifiedSecond: Long = -1L
        var baroAnchorOffsetM: Double? = null
        var lastGpsAltitudeM: Double? = null
    }

    val store = TripStore(File(app.filesDir, TRIPS_DIR))
    val state: StateFlow<State> get() = liveState

    private val prefs = RidePrefs.load(app)
    val roninKeepaliveFlow: StateFlow<Boolean> get() = prefs.roninKeepaliveFlow

    fun setRoninKeepalive(enabled: Boolean) {
        prefs.roninKeepalive = enabled
    }
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recovery = io.async { TripCaptureReporting.recoverTrips(store) }

    private val _videoSettings = MutableStateFlow(
        TripVideoSettings(
            quality = TripVideoQuality.fromId(prefs.tripVideoQuality),
            frameRate = TripFrameRate.fromFps(prefs.tripFrameRate),
            lensId = prefs.tripCameraLensId,
        ),
    )
    val videoSettings: StateFlow<TripVideoSettings> = _videoSettings.asStateFlow()

    private val cameraBinder = TripCameraBinder(app, ::reportCameraError)
    val capabilities: StateFlow<SupportedVideoCapabilities> get() = cameraBinder.capabilities

    private val _captureMode = MutableStateFlow(TripCaptureMode.fromIdOrName(prefs.tripCaptureMode))
    val captureMode: StateFlow<TripCaptureMode> = _captureMode.asStateFlow()

    private val gpsTracker = TripGpsTracker(app)
    private val barometerTracker = TripBarometerTracker(app)
    private val midLogCamera = TripMidLogCamera(app, store, io, cameraBinder)
    private var active: Active? = null
    private var stopBeforeRecord = false

    private val isIdle: Boolean
        get() = active == null && _liveState.value.phase == Phase.IDLE

    /** Attach the viewfinder surface; safe both while idle and mid-recording. */
    fun attachPreview(surface: Preview.SurfaceProvider) {
        cameraBinder.previewSurface = surface
        if (_captureMode.value == TripCaptureMode.LOG_ONLY && isIdle) {
            cameraBinder.releaseCameraHardware()
            return
        }
        cameraBinder.withCameraProvider { p ->
            probeIfNeeded(p)
            val settings = _videoSettings.value
            val vc = cameraBinder.ensureVideoCapture(settings)
            val activeSurface = cameraBinder.previewSurface
            if (activeSurface != null && (_captureMode.value == TripCaptureMode.RECORD_VIDEO || !isIdle)) {
                cameraBinder.setLifecycleResumed()
                if (isIdle) {
                    cameraBinder.bindIdlePreviewAndVideo(p, vc, activeSurface, settings)
                } else {
                    cameraBinder.reattachPreviewDuringRecording(p, vc, activeSurface, settings)
                }
            } else if (isIdle) {
                cameraBinder.releaseCameraHardware(p)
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
    fun detachPreview() = cameraBinder.detachPreview(isIdle)

    fun setQuality(quality: TripVideoQuality) {
        if (isIdle) applySettings(_videoSettings.value.copy(quality = quality))
    }

    fun setFrameRate(frameRate: TripFrameRate) {
        if (isIdle) applySettings(_videoSettings.value.copy(frameRate = frameRate))
    }

    fun setLens(lensId: String) {
        if (!isIdle) return
        cameraBinder.cameraSystem?.let { sys -> cameraBinder.refreshLensCapabilities(sys, lensId) }
        applySettings(_videoSettings.value.copy(lensId = lensId), forceRebind = true)
    }

    fun setCaptureMode(mode: TripCaptureMode) {
        if (!isIdle || _captureMode.value == mode) return
        _captureMode.value = mode
        prefs.tripCaptureMode = mode.id
        _liveState.update { it.copy(mode = mode, error = null) }
        if (mode == TripCaptureMode.LOG_ONLY) {
            cameraBinder.releaseCameraHardware()
        } else {
            cameraBinder.previewSurface?.let(::attachPreview)
        }
    }

    /**
     * Start a trip: create its files, start the telemetry journal, then either
     * record CameraX video ([TripCaptureMode.RECORD_VIDEO]) or run telemetry-only
     * logging ([TripCaptureMode.LOG_ONLY]) under [TripRecordingService].
     */
    fun start(
        model: VehicleModel,
        audio: Boolean,
        vehicleConnected: Boolean,
        rotation: Int = Surface.ROTATION_0,
        gps: Boolean = true,
    ) {
        if (_liveState.value.phase != Phase.IDLE) return
        val mode = _captureMode.value
        val chosen = _videoSettings.value
        stopBeforeRecord = false
        val rejectedBase = Session.linkDiagnostics.value.rejectedCount
        _liveState.update {
            it.copy(
                phase = Phase.STARTING,
                mode = mode,
                recordedNanos = 0,
                clipFrames = 0,
                clipDropped = 0,
                clipGpsFixes = 0,
                clipBaroSamples = 0,
                liveGpsSpeedKmh = null,
                liveTopSpeedKmh = null,
                liveAltitudeM = null,
                clipFamilies = emptyMap(),
                clipRejectedStart = rejectedBase,
                midLogSnapshots = 0,
                midLogClips = 0,
                midLogClipRecording = false,
                midLogMessage = null,
                error = null,
            )
        }
        io.launch {
            val prepared = runCatching { prepare(model, audio, vehicleConnected, chosen, mode) }
            withContext(Dispatchers.Main) {
                prepared.fold(
                    onSuccess = { capture ->
                        if (stopBeforeRecord) {
                            abortBeforeRecord(capture)
                        } else if (mode == TripCaptureMode.LOG_ONLY) {
                            startLogOnlySession(capture, gps)
                        } else {
                            startCameraRecording(capture, audio, gps, rotation)
                        }
                    },
                    onFailure = { err ->
                        cameraBinder.releaseIfNoPreview()
                        fail("Cannot start the trip: ${err.message}")
                    },
                )
            }
        }
    }

    /** Stop the active video recording or trip log. The result arrives as [State.last]. */
    fun stop() {
        val capture = active
        if (capture != null && capture.manifest.mode == TripCaptureMode.LOG_ONLY) {
            stopLogOnlySession(capture)
        } else if (capture != null) {
            capture.recording?.stop()
            _liveState.update { it.copy(phase = Phase.FINALIZING) }
        } else if (_liveState.value.phase == Phase.STARTING) {
            stopBeforeRecord = true
            _liveState.update { it.copy(phase = Phase.FINALIZING) }
        }
    }

    /** Capture a timestamped photo onto `summary.json` while a [TripCaptureMode.LOG_ONLY] trip is active. */
    fun snapMidLogPhoto(rotation: Int = Surface.ROTATION_0) {
        val capture = active?.takeIf { it.manifest.mode == TripCaptureMode.LOG_ONLY } ?: return
        _liveState.update { it.copy(midLogMessage = "Capturing snapshot…") }
        cameraBinder.withCameraProvider { p ->
            val ctx = prepareMidLogContext(p, capture, rotation)
            midLogCamera.snapPhoto(ctx) { result ->
                cameraBinder.setLifecycleCreated()
                _liveState.update { s ->
                    result.fold(
                        onSuccess = { item ->
                            s.copy(midLogSnapshots = s.midLogSnapshots + 1, midLogMessage = "${item.label} pinned")
                        },
                        onFailure = { err -> s.copy(midLogMessage = "Snapshot failed: ${err.message}") },
                    )
                }
            }
        }
    }

    /** Start or stop a short timestamped video clip while a [TripCaptureMode.LOG_ONLY] trip is active. */
    fun toggleMidLogClip(withAudio: Boolean = false, rotation: Int = Surface.ROTATION_0) {
        val capture = active?.takeIf { it.manifest.mode == TripCaptureMode.LOG_ONLY } ?: return
        if (midLogCamera.isRecordingShortClip) {
            midLogCamera.stopShortClipIfActive()
            return
        }
        _liveState.update { it.copy(midLogMessage = "Starting short clip…") }
        cameraBinder.withCameraProvider { p ->
            val ctx = prepareMidLogContext(p, capture, rotation)
            midLogCamera.startShortClip(
                ctx = ctx,
                settings = _videoSettings.value,
                aeRanges = cameraBinder.cameraAeRanges,
                withAudio = withAudio,
                onStarted = {
                    _liveState.update { it.copy(midLogClipRecording = true, midLogMessage = "Recording short clip…") }
                },
                onFinished = { result ->
                    cameraBinder.setLifecycleCreated()
                    _liveState.update { s ->
                        result.fold(
                            onSuccess = { item ->
                                s.copy(
                                    midLogClipRecording = false,
                                    midLogClips = s.midLogClips + 1,
                                    midLogMessage = "${item.label} synced",
                                )
                            },
                            onFailure = { err ->
                                s.copy(midLogClipRecording = false, midLogMessage = "Clip failed: ${err.message}")
                            },
                        )
                    }
                },
            )
        }
    }

    private fun prepareMidLogContext(
        provider: androidx.camera.lifecycle.ProcessCameraProvider,
        capture: Active,
        rotation: Int,
    ): MidLogCaptureContext {
        probeIfNeeded(provider)
        cameraBinder.setLifecycleResumed()
        val lens = cameraBinder.currentLens(_videoSettings.value)
        return MidLogCaptureContext(
            provider = provider,
            files = capture.files,
            monoStartNs = capture.telemetry.monoStartNs,
            lens = lens,
            pinPhysical = cameraBinder.shouldPinPhysical(lens),
            rotation = rotation,
        )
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

    private fun applySettings(desired: TripVideoSettings, forceRebind: Boolean = false) {
        val caps = capabilities.value
        val next = if (caps.probed) caps.resolve(desired) else desired
        prefs.tripVideoQuality = next.quality.id
        prefs.tripFrameRate = next.frameRate.fps
        prefs.tripCameraLensId = next.lensId
        if (forceRebind || next != _videoSettings.value || cameraBinder.videoCapture == null) {
            _videoSettings.value = next
            val vc = cameraBinder.rebuildVideoCapture(next)
            val p = cameraBinder.provider
            val surface = cameraBinder.previewSurface
            if (p != null && surface != null && _captureMode.value == TripCaptureMode.RECORD_VIDEO) {
                cameraBinder.setLifecycleResumed()
                cameraBinder.bindIdlePreviewAndVideo(p, vc, surface, next)
            }
        }
    }

    private fun reportCameraError(err: Throwable) {
        Log.e(TAG, "camera bind failed", err)
        _liveState.update { s -> s.copy(error = "Camera unavailable: ${err.message}") }
    }

    private fun probeIfNeeded(p: androidx.camera.lifecycle.ProcessCameraProvider) {
        cameraBinder.probeCapabilitiesIfNeeded(p, _videoSettings.value, isIdle) { resolved ->
            prefs.tripCameraLensId = resolved.lensId
            if (resolved != _videoSettings.value && isIdle) {
                _videoSettings.value = resolved
            }
        }
    }

    private fun startCameraRecording(capture: Active, audio: Boolean, gps: Boolean, rotation: Int) {
        if (!hasPermission(Manifest.permission.CAMERA)) {
            abortWithFailure(capture, "Camera permission is required to record")
            return
        }
        cameraBinder.withCameraProvider { p ->
            probeIfNeeded(p)
            val settings = _videoSettings.value
            var vc = cameraBinder.ensureVideoCapture(settings)
            cameraBinder.setLifecycleResumed()
            if (!p.isBound(vc)) {
                val surface = cameraBinder.previewSurface
                if (surface != null) {
                    cameraBinder.bindIdlePreviewAndVideo(p, vc, surface, settings)
                    vc = cameraBinder.ensureVideoCapture(settings)
                } else {
                    val lens = cameraBinder.currentLens(settings)
                    p.unbindAll()
                    p.bindToLifecycle(cameraBinder, TripCameraLensHardware.selectorFor(lens), vc)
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
        mode: TripCaptureMode,
    ): Active {
        recovery.await()
        if (!store.hasCaptureSpace()) throw IOException("not enough free storage to start recording")
        val wallMs = System.currentTimeMillis()
        val catalog = DriverRegistry.forModel(model).signalCatalog
        val isVideo = mode == TripCaptureMode.RECORD_VIDEO
        val manifest = TripManifest(
            id = TripStore.newId(wallMs),
            vehicle = model.id,
            catalogId = catalog?.id,
            catalogRevision = catalog?.revision,
            createdWallMs = wallMs,
            state = CaptureState.PREPARING,
            audioRequested = audio && isVideo,
            mode = mode,
            requestedQuality = settings.quality.id.takeIf { isVideo },
            requestedFps = settings.frameRate.fps.takeIf { isVideo },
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
            startGpsAndBarometer(capture)
        } else {
            startBarometerOnly(capture)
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
            barometerTracker.stop()
            TripRecordingService.stop(app)
            abortWithFailure(capture, "Recording did not start: ${err.message}")
        }
    }

    private fun startGpsAndBarometer(capture: Active) {
        gpsTracker.start(minMonoNanos = capture.telemetry.monoStartNs) { fix ->
            capture.telemetry.onGpsFix(fix)
            fix.altitudeM?.let { capture.lastGpsAltitudeM = it }
            val spd = capture.telemetry.liveGpsSpeedKmh
            _liveState.update { s ->
                s.copy(
                    clipGpsFixes = capture.telemetry.liveGpsFixesQueued,
                    liveGpsSpeedKmh = spd,
                    liveTopSpeedKmh = spd?.let { max(s.liveTopSpeedKmh ?: it, it) } ?: s.liveTopSpeedKmh,
                    liveAltitudeM = s.liveAltitudeM ?: fix.altitudeM,
                )
            }
        }
        startBarometerOnly(capture)
    }

    private fun startBarometerOnly(capture: Active) {
        barometerTracker.start(minMonoNanos = capture.telemetry.monoStartNs) { stampNs, hpa ->
            capture.telemetry.onBaroSample(stampNs, hpa)
            val isaM = BaroAltitudeFuser.pressureToIsaAltitudeM(hpa)
            val gpsAlt = capture.lastGpsAltitudeM
            if (gpsAlt != null) {
                val prevOff = capture.baroAnchorOffsetM
                capture.baroAnchorOffsetM = if (prevOff == null) {
                    gpsAlt - isaM
                } else {
                    prevOff + LIVE_BARO_OFFSET_ALPHA * ((gpsAlt - isaM) - prevOff)
                }
            }
            val liveAlt = isaM + (capture.baroAnchorOffsetM ?: 0.0)
            _liveState.update {
                it.copy(
                    clipBaroSamples = capture.telemetry.liveBaroSamplesQueued,
                    liveAltitudeM = liveAlt,
                )
            }
        }
    }

    private fun startLogOnlySession(capture: Active, gps: Boolean) {
        cameraBinder.releaseCameraHardware()
        val gpsGranted = gps && gpsTracker.hasLocationPermission()
        TripRecordingService.start(
            context = app,
            withAudio = false,
            statusText = "00:00 · Trip log",
            withGps = gpsGranted,
            withCamera = false,
        )
        if (gpsGranted) startGpsAndBarometer(capture) else startBarometerOnly(capture)
        val startNs = SystemClock.elapsedRealtimeNanos()
        capture.startNs = startNs
        active = capture
        _liveState.update { it.copy(phase = Phase.RECORDING, tripId = capture.manifest.id) }
        io.launch {
            runCatching { store.save(capture.files, capture.manifest.copy(state = CaptureState.RECORDING)) }
        }
        capture.logTickerJob = CoroutineScope(Dispatchers.Main).launch {
            while (isActive && active === capture) {
                val elapsed = (SystemClock.elapsedRealtimeNanos() - startNs).coerceAtLeast(0L)
                val clusterSpd = Session.telemetry.value.speedKmh?.toDouble()
                _liveState.update { s ->
                    val bestSpd = capture.telemetry.liveGpsSpeedKmh ?: clusterSpd
                    s.copy(
                        recordedNanos = elapsed,
                        clipFrames = capture.telemetry.liveFramesQueued,
                        clipDropped = capture.telemetry.liveFramesDropped,
                        clipGpsFixes = capture.telemetry.liveGpsFixesQueued,
                        clipBaroSamples = capture.telemetry.liveBaroSamplesQueued,
                        liveTopSpeedKmh = bestSpd?.let { max(s.liveTopSpeedKmh ?: it, it) } ?: s.liveTopSpeedKmh,
                        clipFamilies = capture.telemetry.liveFamilyCounts,
                    )
                }
                notifyElapsedSecond(capture, elapsed, "Trip log")
                delay(LOG_TICK_MS)
            }
        }
    }

    private fun stopLogOnlySession(capture: Active) {
        active = null
        capture.logTickerJob?.cancel()
        capture.logTickerJob = null
        midLogCamera.stopShortClipIfActive()
        gpsTracker.stop()
        barometerTracker.stop()
        TripRecordingService.stop(app)
        cameraBinder.releaseCameraHardware()
        _liveState.update { it.copy(phase = Phase.FINALIZING, midLogClipRecording = false) }
        val now = SystemClock.elapsedRealtimeNanos()
        val anchors = SyncAnchors(
            recordRequestMonoNs = capture.requestNs,
            startEventMonoNs = capture.startNs,
            finalizeEventMonoNs = now,
            videoZeroMonoNs = capture.telemetry.monoStartNs,
        )
        io.launch { finish(capture, anchors, now, error = null) }
    }

    private fun abortWithFailure(capture: Active, uiMessage: String) {
        gpsTracker.stop()
        barometerTracker.stop()
        cameraBinder.releaseIfNoPreview()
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

    private fun notifyElapsedSecond(
        capture: Active,
        recordedNanos: Long,
        label: String = capture.settings.summaryLabel,
    ) {
        val seconds = recordedNanos.coerceAtLeast(0L) / NANOS_PER_SECOND
        if (seconds != capture.lastNotifiedSecond) {
            capture.lastNotifiedSecond = seconds
            TripRecordingService.updateNotification(
                context = app,
                statusText = "${TripCaptureReporting.formatClockSeconds(seconds)} · $label",
            )
        }
    }

    private fun handleFinalize(capture: Active, event: VideoRecordEvent.Finalize, now: Long) {
        active = null
        gpsTracker.stop()
        barometerTracker.stop()
        TripRecordingService.stop(app)
        cameraBinder.releaseIfNoPreview()
        _liveState.update { it.copy(phase = Phase.FINALIZING) }
        val anchors = SyncAnchors(
            recordRequestMonoNs = capture.requestNs,
            startEventMonoNs = capture.startNs,
            finalizeEventMonoNs = now,
            status = capture.sampler.observations,
            videoZeroMonoNs = VideoZeroEstimate.estimate(capture.sampler.observations) ?: capture.startNs,
        )
        val error = if (event.hasError()) TripCaptureReporting.describeError(event.error, event.cause) else null
        io.launch { finish(capture, anchors, now, error) }
    }

    private suspend fun finish(capture: Active, anchors: SyncAnchors, finalizeNs: Long, error: String?) {
        TelemetryTap.detach(capture.telemetry)
        val summary = capture.telemetry.stop(finalizeNs)
        val result = TripCaptureReporting.finalizeAndSave(
            tag = TAG,
            store = store,
            files = capture.files,
            baseManifest = capture.manifest,
            anchors = anchors,
            summary = summary,
            rejectedAtStart = capture.rejectedAtStart,
            fallbackRideId = activeRideId(),
            error = error,
        )
        _liveState.update {
            State(
                phase = Phase.IDLE,
                mode = _captureMode.value,
                last = result,
            )
        }
    }

    private fun abortBeforeRecord(capture: Active) {
        gpsTracker.stop()
        barometerTracker.stop()
        TripRecordingService.stop(app)
        cameraBinder.releaseIfNoPreview()
        val now = SystemClock.elapsedRealtimeNanos()
        io.launch {
            finish(capture, SyncAnchors(recordRequestMonoNs = capture.requestNs), now, "stopped before camera started")
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(app, permission) == PackageManager.PERMISSION_GRANTED

    private fun activeRideId(): String? = Session.rides.value.firstOrNull { it.inProgress }?.startedAt?.toString()

    private fun fail(message: String) {
        _liveState.update { it.copy(phase = Phase.IDLE, tripId = null, error = message) }
    }

    companion object {
        private const val TAG = "TripCapture"
        private const val TRIPS_DIR = "trips"
        private const val NANOS_PER_SECOND = 1_000_000_000L
        private const val LOG_TICK_MS = 500L
        private const val LIVE_BARO_OFFSET_ALPHA = 0.12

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
    }
}

private object TripCaptureReporting {
    private const val SECONDS_PER_MINUTE = 60L
    private const val SECONDS_PER_HOUR = 3_600L

    @Suppress("LongParameterList") // assembles, saves, and logs finished video or log-only trip result
    fun finalizeAndSave(
        tag: String,
        store: TripStore,
        files: TripFiles,
        baseManifest: TripManifest,
        anchors: SyncAnchors,
        summary: RecordingSummary,
        rejectedAtStart: Long,
        fallbackRideId: String?,
        error: String?,
    ): TripCaptureController.Result {
        val isLogOnly = baseManifest.mode == TripCaptureMode.LOG_ONLY
        val video = if (isLogOnly) null else VideoProbe.read(files.video)
        val state = when {
            !isLogOnly && video == null -> CaptureState.FAILED
            error != null -> CaptureState.INTERRUPTED
            summary.error != null && isLogOnly -> CaptureState.FAILED
            else -> CaptureState.READY
        }
        val problems = listOfNotNull(
            error,
            "no playable video".takeIf { !isLogOnly && video == null },
            summary.error?.let { "telemetry not saved: ${it.message}" },
        ).joinToString("; ").ifEmpty { null }
        val diagNote = clipTelemetryDiagnosis(summary, rejectedAtStart)
        val manifest = baseManifest.copy(
            state = state,
            durationUs = summary.endUs.takeIf { isLogOnly },
            anchors = anchors,
            video = video,
            rideSummaryId = baseManifest.rideSummaryId ?: fallbackRideId,
            telemetryFrames = summary.framesWritten,
            telemetryDiagnostic = diagNote,
            error = problems,
        )
        runCatching { store.save(files, manifest) }.onFailure { Log.e(tag, "manifest not saved", it) }
        val report = SyncReport.from(anchors)
        logFinishedTrip(tag, manifest, summary, video, report)
        return TripCaptureController.Result(
            tripId = manifest.id,
            state = state,
            playable = if (isLogOnly) state != CaptureState.FAILED else video != null,
            report = report,
            framesRecorded = summary.framesWritten,
            framesDropped = summary.framesDropped,
            mode = manifest.mode,
            telemetryDiagnostic = diagNote,
            error = problems,
        )
    }

    fun recoverTrips(store: TripStore): List<TripEntry> = store.recoverInterrupted().map { entry ->
        if (entry.manifest.mode == TripCaptureMode.LOG_ONLY) {
            recoverLogOnlyDuration(store, entry)
        } else if (entry.manifest.video != null || !entry.files.video.isFile) {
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

    private fun recoverLogOnlyDuration(store: TripStore, entry: TripEntry): TripEntry {
        val durUs = if (entry.manifest.durationUs == null && entry.files.telemetry.isFile) {
            runCatching {
                entry.files.telemetry.bufferedReader().use(TelemetryJournalReader::read)
            }.getOrNull()?.records?.maxOfOrNull { it.tUs }
        } else {
            null
        }
        return if (durUs == null) {
            entry
        } else {
            val updated = entry.manifest.copy(durationUs = durUs)
            runCatching { store.save(entry.files, updated) }
            entry.copy(manifest = updated)
        }
    }

    fun logFinishedTrip(
        tag: String,
        manifest: TripManifest,
        summary: RecordingSummary,
        video: VideoInfo?,
        report: SyncReport,
    ) {
        val familiesText = LinkDiagnosticsSnapshot.formatFamilyCounts(summary.familyCounts)
        val videoText = video?.let { "${it.width}x${it.height}r${it.rotationDegrees} ${it.durationUs}us" }
        Log.i(
            tag,
            "trip ${manifest.id} ${manifest.state} frames=${summary.framesWritten} " +
                "dropped=${summary.framesDropped} gps=${summary.gpsFixesWritten} families=$familiesText " +
                "video=$videoText req=${manifest.requestedQuality}@${manifest.requestedFps}fps " +
                "startup=${report.startupMs}ms startLag=${report.startEventLagMs}ms " +
                "spread=${report.earlySpreadMs}ms drift=${report.driftMs}ms",
        )
    }

    fun clipTelemetryDiagnosis(summary: RecordingSummary, rejectedAtStart: Long): String? {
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

    fun describeError(code: Int, cause: Throwable?): String {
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

    fun formatClockSeconds(totalSeconds: Long): String {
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
