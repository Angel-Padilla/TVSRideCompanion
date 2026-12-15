package dev.tvsopen.trip

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import dev.tvsopen.log.Log
import dev.tvsopen.protocol.DriverRegistry
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.GattStage
import dev.tvsopen.session.LinkDiagnosticsSnapshot
import dev.tvsopen.session.Session
import java.io.File
import java.io.IOException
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
 * One foreground trip capture at a time: CameraX preview and recording, the
 * telemetry journal, and the trip's files. Process-scoped (see [get]) so a
 * clip still finalizes when the screen that started it goes away.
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
        val clipFamilies: Map<Int, Int> = emptyMap(),
        val clipRejectedStart: Long = 0L,
        val tripId: String? = null,
        val last: Result? = null,
        /** Camera or storage problem the rider should see. */
        val error: String? = null,
    )

    val store = TripStore(File(app.filesDir, TRIPS_DIR))

    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recovery = io.async { recoverTrips() }
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val recorder = Recorder.Builder().setQualitySelector(QUALITY).build()
    private val videoCapture = VideoCapture.withOutput(recorder)
    private var provider: ProcessCameraProvider? = null
    private var active: Active? = null
    private var bound = false
    private var stopBeforeRecord = false
    private var unbindAfterFinalize = false

    /** Everything one running capture owns. Touched on the main thread. */
    private class Active(
        val files: TripFiles,
        val manifest: TripManifest,
        val telemetry: TelemetryRecorder,
        val requestNs: Long,
        val rejectedAtStart: Long,
    ) {
        val sampler = StatusSampler()
        var startNs: Long? = null
        var recording: Recording? = null
    }

    /** Show the rear camera in [surface] for as long as [owner] is started. */
    fun bind(owner: LifecycleOwner, surface: Preview.SurfaceProvider) {
        bound = true
        val future = ProcessCameraProvider.getInstance(app)
        future.addListener(
            {
                runCatching {
                    if (!bound || owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return@runCatching
                    val p = future.get()
                    provider = p
                    unbindAfterFinalize = false
                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(surface) }
                    p.unbindAll()
                    p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, videoCapture)
                }.onFailure {
                    Log.e(TAG, "camera bind failed", it)
                    _state.update { s -> s.copy(error = "Camera unavailable: ${it.message}") }
                }
            },
            ContextCompat.getMainExecutor(app),
        )
    }

    /**
     * Leave the screen: finalize any clip in progress, then release the
     * camera. Unbinding mid-clip would end it as "camera closed", so the
     * release waits for CameraX to finalize.
     */
    fun unbind() {
        bound = false
        if (active == null && _state.value.phase != Phase.STARTING) {
            provider?.unbindAll()
        } else {
            unbindAfterFinalize = true
            stop()
        }
    }

    /**
     * Start a trip: create its files, start the telemetry journal, then ask
     * CameraX to record. [rotation] is the display's `Surface.ROTATION_*`,
     * which fixes portrait or landscape for the clip.
     */
    fun start(model: VehicleModel, audio: Boolean, vehicleConnected: Boolean, rotation: Int = Surface.ROTATION_0) {
        if (_state.value.phase != Phase.IDLE) return
        stopBeforeRecord = false
        val rejectedBase = Session.linkDiagnostics.value.rejectedCount
        _state.update {
            it.copy(
                phase = Phase.STARTING,
                recordedNanos = 0,
                clipFrames = 0,
                clipDropped = 0,
                clipFamilies = emptyMap(),
                clipRejectedStart = rejectedBase,
                error = null,
            )
        }
        io.launch {
            val prepared = runCatching { prepare(model, audio, vehicleConnected) }
            withContext(Dispatchers.Main) {
                prepared.fold(
                    onSuccess = {
                        if (stopBeforeRecord || !bound) {
                            abortBeforeRecord(it)
                        } else {
                            record(it, audio, rotation)
                        }
                    },
                    onFailure = {
                        releasePendingUnbind()
                        fail("Cannot start the trip: ${it.message}")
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
            _state.update { it.copy(phase = Phase.FINALIZING) }
        } else if (_state.value.phase == Phase.STARTING) {
            stopBeforeRecord = true
            _state.update { it.copy(phase = Phase.FINALIZING) }
        }
    }

    fun clearError() = _state.update { it.copy(error = null) }

    suspend fun list(): List<TripEntry> = withContext(Dispatchers.IO) {
        recovery.await()
        store.list()
    }

    /** Delete a trip; refused for the one being recorded. */
    suspend fun delete(id: String): Boolean = withContext(Dispatchers.IO) {
        id != _state.value.tripId && store.delete(id)
    }

    @Throws(IOException::class)
    private suspend fun prepare(model: VehicleModel, audio: Boolean, connected: Boolean): Active {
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
            rideSummaryId = activeRideId(),
        )
        val files = store.create(manifest)
        // The journal starts immediately before the camera is asked to record.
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
            requestNs = SystemClock.elapsedRealtimeNanos(),
            rejectedAtStart = Session.linkDiagnostics.value.rejectedCount,
        )
    }

    // Audio is enabled only after checking the runtime grant right here.
    @SuppressLint("MissingPermission")
    private fun record(capture: Active, audio: Boolean, rotation: Int) {
        videoCapture.targetRotation = rotation
        val micGranted = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val pending = recorder.prepareRecording(app, FileOutputOptions.Builder(capture.files.video).build())
            .let { if (audio && micGranted) it.withAudioEnabled() else it }
        active = capture
        _state.update { it.copy(tripId = capture.manifest.id) }
        runCatching {
            capture.recording = pending.start(ContextCompat.getMainExecutor(app)) { onEvent(capture, it) }
        }.onFailure {
            Log.e(TAG, "recording did not start", it)
            active = null
            io.launch {
                TelemetryTap.detach(capture.telemetry)
                capture.telemetry.stop(SystemClock.elapsedRealtimeNanos())
                runCatching {
                    store.save(capture.files, capture.manifest.copy(state = CaptureState.FAILED, error = it.message))
                }
            }
            fail("Recording did not start: ${it.message}")
        }
    }

    private fun onEvent(capture: Active, event: VideoRecordEvent) {
        val now = SystemClock.elapsedRealtimeNanos()
        val recorded = event.recordingStats.recordedDurationNanos
        when (event) {
            is VideoRecordEvent.Start -> {
                capture.startNs = now
                _state.update { it.copy(phase = Phase.RECORDING) }
                io.launch {
                    runCatching { store.save(capture.files, capture.manifest.copy(state = CaptureState.RECORDING)) }
                }
            }
            is VideoRecordEvent.Status -> {
                capture.sampler.offer(now, recorded)
                _state.update {
                    it.copy(
                        recordedNanos = recorded,
                        clipFrames = capture.telemetry.liveFramesQueued,
                        clipDropped = capture.telemetry.liveFramesDropped,
                        clipFamilies = capture.telemetry.liveFamilyCounts,
                    )
                }
            }
            is VideoRecordEvent.Finalize -> {
                active = null
                releasePendingUnbind()
                _state.update { it.copy(phase = Phase.FINALIZING) }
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
            else -> Unit
        }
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
        Log.i(
            TAG,
            "trip ${manifest.id} $state frames=${summary.framesWritten} dropped=${summary.framesDropped} " +
                "families=${LinkDiagnosticsSnapshot.formatFamilyCounts(summary.familyCounts)} " +
                "video=${video?.let { "${it.width}x${it.height}r${it.rotationDegrees} ${it.durationUs}us" }} " +
                "startup=${report.startupMs}ms startLag=${report.startEventLagMs}ms " +
                "spread=${report.earlySpreadMs}ms drift=${report.driftMs}ms",
        )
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
        _state.update {
            it.copy(
                phase = Phase.IDLE,
                tripId = null,
                recordedNanos = 0,
                clipFrames = 0,
                clipDropped = 0,
                clipFamilies = emptyMap(),
                last = result,
            )
        }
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
        releasePendingUnbind()
        val now = SystemClock.elapsedRealtimeNanos()
        io.launch {
            finish(capture, SyncAnchors(recordRequestMonoNs = capture.requestNs), now, "stopped before camera started")
        }
    }

    private fun releasePendingUnbind() {
        if (unbindAfterFinalize) {
            unbindAfterFinalize = false
            provider?.unbindAll()
        }
    }

    private fun activeRideId(): String? = Session.rides.value.firstOrNull { it.inProgress }?.startedAt?.toString()

    private fun fail(message: String) {
        _state.update { it.copy(phase = Phase.IDLE, tripId = null, error = message) }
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

        /** 1080p when the camera supports it with preview, else 720p. */
        private val QUALITY = QualitySelector.fromOrderedList(
            listOf(Quality.FHD, Quality.HD),
            FallbackStrategy.lowerQualityOrHigherThan(Quality.HD),
        )

        // Holds only the application context, which lives as long as the process.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: TripCaptureController? = null

        fun get(context: Context): TripCaptureController =
            instance ?: synchronized(this) {
                instance ?: TripCaptureController(context.applicationContext).also { instance = it }
            }
    }
}
