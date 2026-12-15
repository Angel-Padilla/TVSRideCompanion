package dev.tvsopen.transport

import dev.tvsopen.protocol.FrameCodec
import dev.tvsopen.protocol.FrameWriter
import dev.tvsopen.session.GattStage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Fine-grained GATT setup milestone emitted by a [ClusterTransport]. */
data class TransportStageEvent(val stage: GattStage, val detail: String? = null)

/**
 * What [LinkController] needs from one link to one cluster.
 *
 * [ScooterBleService] is the real implementation; a JVM test drives a fake.
 * The contract is the BLE class's own, unchanged:
 *
 *  - [connect] returns false when the link could not even be started (no
 *    adapter, bad address, a link already CONNECTING or CONNECTED); on true the
 *    state is already CONNECTING when it returns.
 *  - [state] reaches CONNECTED at the GATT connect, *before* service discovery.
 *  - [disconnect] closes the client (there is no separate close: the GATT
 *    client is released here) and publishes DISCONNECTED.
 *  - [write] never throws; false means the frame was not written.
 */
interface ClusterTransport : FrameWriter {
    val state: StateFlow<ConnectionState>
    val frames: SharedFlow<BleFrame>
    val stageEvents: SharedFlow<TransportStageEvent>
        get() = IDLE_STAGE_EVENTS

    /** False when the phone has no Bluetooth adapter; names a connect failure. */
    val hasAdapter: Boolean

    /**
     * The connected model's on-air transform, set before [connect]. [write]
     * encodes with it and [frames] carry decoded frames, so everything above
     * the transport only ever sees plain bytes.
     */
    var codec: FrameCodec

    fun connect(address: String): Boolean

    suspend fun disconnect()
}

private val IDLE_STAGE_EVENTS: StateFlow<TransportStageEvent> =
    MutableStateFlow(TransportStageEvent(GattStage.DISCONNECTED))
