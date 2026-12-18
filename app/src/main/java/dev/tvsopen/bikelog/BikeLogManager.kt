package dev.tvsopen.bikelog

import android.content.Context
import android.os.SystemClock
import dev.tvsopen.log.Log
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.prefs.isBikeAutoLogEnabled
import dev.tvsopen.protocol.DecodedFrame
import dev.tvsopen.protocol.DriverRegistry
import dev.tvsopen.protocol.FrameRejection
import dev.tvsopen.protocol.SignalCatalogs
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.GattStage
import dev.tvsopen.transport.ConnectionState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Process-wide coordinator for automatic per-motorcycle compressed BLE logging.
 *
 * When a motorcycle whose BLE address is enabled in [RidePrefs.autoLogBikes]
 * reaches [ConnectionState.CONNECTED], starts a background [BikeLogRecorder]
 * writing `<filesDir>/bike_logs/<logId>.jsonl.gz`. Automatically closes and
 * indexes the log when that motorcycle disconnects (or if the user turns off
 * auto-logging for that bike mid-session).
 */
@Suppress("TooManyFunctions") // cohesive lifecycle coordinator across connection, prefs, BLE packets, and UI state
class BikeLogManager(
    val store: BikeLogStore,
    private val prefs: RidePrefs,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val monoClockNs: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val wallClockMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    // Guarded by lock; volatile copy allows O(1) lock-free packet checks when idle.
    @Volatile private var activeRecorder: BikeLogRecorder? = null
    private var currentState: ConnectionState = ConnectionState.DISCONNECTED
    private var currentAddress: String? = null
    private var currentModel: VehicleModel = VehicleModel.UNKNOWN

    private val _activeLog = MutableStateFlow<ActiveBikeLogStatus?>(null)
    val activeLog: StateFlow<ActiveBikeLogStatus?> = _activeLog.asStateFlow()

    private val _savedLogs = MutableStateFlow<List<BikeLogSummary>>(emptyList())
    val savedLogs: StateFlow<List<BikeLogSummary>> = _savedLogs.asStateFlow()

    init {
        refreshSavedLogsAsync()
        scope.launch {
            prefs.autoLogBikesFlow.collect {
                reconcileSession(reasonIfStopping = "disabled_by_user")
            }
        }
    }

    /** Notify the coordinator that the motorcycle BLE link changed state or target device. */
    fun onConnectionChanged(state: ConnectionState, model: VehicleModel, address: String?) {
        val normAddr = RidePrefs.normalizeBikeAddress(address)
        val stopRecorder: BikeLogRecorder?
        val startRecorder: BikeLogRecorder?
        synchronized(lock) {
            currentState = state
            currentModel = model
            currentAddress = normAddr
            val pair = computeTransitionLocked()
            stopRecorder = pair.first
            startRecorder = pair.second
        }
        finalizeStoppedAsync(stopRecorder, reason = "disconnected")
        if (startRecorder != null) {
            Log.i(
                TAG,
                "bike log started for ${model.displayName} " +
                    "(${formatShortBikeAddress(startRecorder.header.address)})",
            )
        }
    }

    /** Record one accepted inbound BLE frame when a session is active for the connected bike. */
    fun onAcceptedFrame(receivedMonoNs: Long, wallMs: Long, bytes: ByteArray, decoded: DecodedFrame) {
        val recorder = activeRecorder ?: return
        recorder.onPacket(
            receivedMonoNs = receivedMonoNs,
            wallMs = wallMs,
            status = BikePacketStatus.ACCEPTED,
            dataId = decoded.dataId,
            bytes = bytes,
            driverFields = extractDriverFields(decoded),
        )
    }

    private fun extractDriverFields(decoded: DecodedFrame): Map<String, Long> {
        if (decoded.values.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, Long>()
        for ((offset, value) in decoded.values) {
            decoded.fields[offset]?.let { field -> out.putIfAbsent(field.name, value) }
        }
        return out
    }

    /** Record one inbound cluster handshake challenge packet. */
    fun onChallengeFrame(receivedMonoNs: Long, wallMs: Long, bytes: ByteArray) {
        val recorder = activeRecorder ?: return
        val dataId = bytes.getOrNull(1)?.let { it.toInt() and BYTE_MASK }
        recorder.onPacket(
            receivedMonoNs = receivedMonoNs,
            wallMs = wallMs,
            status = BikePacketStatus.CHALLENGE,
            dataId = dataId,
            bytes = bytes,
        )
    }

    /** Record one rejected / non-telemetry inbound BLE packet with its diagnostic classification. */
    fun onRejectedFrame(receivedMonoNs: Long, wallMs: Long, bytes: ByteArray, rejection: FrameRejection) {
        val recorder = activeRecorder ?: return
        val dataId = bytes.getOrNull(1)?.let { it.toInt() and BYTE_MASK }
        recorder.onPacket(
            receivedMonoNs = receivedMonoNs,
            wallMs = wallMs,
            status = BikePacketStatus.REJECTED,
            dataId = dataId,
            bytes = bytes,
            dropKind = rejection.kind.name,
            dropSummary = rejection.summary,
        )
    }

    /** Record one GATT setup/teardown milestone on the active log. */
    fun onGattStage(atMonoNs: Long, wallMs: Long, stage: GattStage, detail: String?) {
        activeRecorder?.onStage(atMonoNs, wallMs, stage.name, detail)
    }

    /** Flush buffered DEFLATE blocks if [logId] is currently being recorded. */
    suspend fun flushIfActive(logId: String) {
        val current = activeRecorder
        if (current != null && current.header.logId == logId) {
            current.flushNow()
        }
    }

    /** Delete a saved bike log and refresh [savedLogs]. */
    suspend fun deleteLog(logId: String): Boolean = withContext(Dispatchers.IO) {
        val ok = store.delete(logId)
        val activeId = activeRecorder?.header?.logId
        _savedLogs.value = store.listSummaries(activeLogId = activeId)
        ok
    }

    /** Force-refresh [savedLogs] from disk. */
    fun refreshSavedLogsAsync() {
        scope.launch {
            val activeId = activeRecorder?.header?.logId
            _savedLogs.value = store.listSummaries(activeLogId = activeId)
        }
    }

    /** Synchronously finalize any active log (used primarily in deterministic unit tests). */
    internal fun stopActiveBlocking(reason: String = "stopped") {
        val toStop = synchronized(lock) {
            currentState = ConnectionState.DISCONNECTED
            activeRecorder.also {
                activeRecorder = null
                _activeLog.value = null
            }
        } ?: return
        runBlocking {
            toStop.stop(monoClockNs(), wallClockMs(), reason)
            _savedLogs.value = store.listSummaries(activeLogId = activeRecorder?.header?.logId)
        }
    }

    private fun reconcileSession(reasonIfStopping: String) {
        val stopRecorder: BikeLogRecorder?
        val startRecorder: BikeLogRecorder?
        val modelSnapshot: VehicleModel
        synchronized(lock) {
            modelSnapshot = currentModel
            val pair = computeTransitionLocked()
            stopRecorder = pair.first
            startRecorder = pair.second
        }
        finalizeStoppedAsync(stopRecorder, reason = reasonIfStopping)
        if (startRecorder != null) {
            Log.i(
                TAG,
                "bike log started for ${modelSnapshot.displayName} " +
                    "(${formatShortBikeAddress(startRecorder.header.address)})",
            )
        }
    }

    private fun computeTransitionLocked(): Pair<BikeLogRecorder?, BikeLogRecorder?> {
        val addr = currentAddress
        val shouldRecord = currentState == ConnectionState.CONNECTED &&
            addr != null &&
            prefs.isBikeAutoLogEnabled(addr)
        val existing = activeRecorder
        val sameSession = existing != null && shouldRecord && existing.header.address == addr &&
            existing.header.vehicle == currentModel.name
        if (sameSession) return null to null

        val stopped = existing?.also {
            activeRecorder = null
            _activeLog.value = null
        }
        val started = if (shouldRecord) {
            createRecorderLocked(checkNotNull(addr), currentModel).also { activeRecorder = it }
        } else {
            null
        }
        return stopped to started
    }

    private fun createRecorderLocked(address: String, model: VehicleModel): BikeLogRecorder {
        val wallMs = wallClockMs()
        val monoNs = monoClockNs()
        val catalog = SignalCatalogs.forModel(model) ?: DriverRegistry.forModel(model).signalCatalog
        val logId = BikeLogStore.generateLogId(wallMs, model.name, address)
        val header = BikeLogHeader(
            logId = logId,
            address = address,
            vehicle = model.name,
            vehicleDisplayName = model.displayName,
            catalogId = catalog?.id,
            catalogRevision = catalog?.revision ?: 0,
            monoStartNs = monoNs,
            wallStartMs = wallMs,
        )
        return BikeLogRecorder(
            header = header,
            store = store,
            scope = scope,
            onProgress = { status ->
                if (activeRecorder?.header?.logId == status.logId) {
                    _activeLog.value = status
                }
            },
        )
    }

    private fun finalizeStoppedAsync(stopped: BikeLogRecorder?, reason: String) {
        if (stopped == null) return
        val endMonoNs = monoClockNs()
        val endWallMs = wallClockMs()
        scope.launch {
            val summary = stopped.stop(endMonoNs, endWallMs, reason)
            Log.i(
                TAG,
                "bike log saved (${summary.totalPackets} packets, ${summary.compressedBytes} B gz)",
            )
            _savedLogs.value = store.listSummaries(activeLogId = activeRecorder?.header?.logId)
        }
    }

    companion object {
        private const val TAG = "BikeLog"
        private const val BYTE_MASK = 0xFF
        private const val DIR_NAME = "bike_logs"

        @Volatile
        private var sharedInstance: BikeLogManager? = null

        fun shared(context: Context): BikeLogManager {
            sharedInstance?.let { return it }
            return synchronized(this) {
                sharedInstance ?: BikeLogManager(
                    store = BikeLogStore(File(context.applicationContext.filesDir, DIR_NAME)),
                    prefs = RidePrefs.load(context.applicationContext),
                ).also { sharedInstance = it }
            }
        }
    }
}
