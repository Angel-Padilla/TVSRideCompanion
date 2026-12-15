package dev.tvsopen.session

import dev.tvsopen.protocol.FrameRejection
import java.util.Locale

/** Fine-grained BLE GATT setup stage behind [dev.tvsopen.transport.ConnectionState]. */
enum class GattStage {
    DISCONNECTED,
    CONNECTING,
    GATT_CONNECTED,
    DISCOVERING_SERVICES,
    SERVICE_MISSING,
    SUBSCRIBING,
    SUBSCRIBE_FAILED,
    SUBSCRIBED,
}

/** End-to-end health of inbound vehicle telemetry on the active link. */
enum class TelemetryHealth {
    DISCONNECTED,
    SETTING_UP,
    SETUP_FAILED,
    WAITING_FOR_PACKETS,
    PACKETS_REJECTED,

    /** Valid frames are arriving, but core ride frames (`5A 10` speed/RPM or `5A 11` gear) are absent. */
    PARTIAL_STREAM,
    RECEIVING,
    STALLED,
}

/**
 * Immutable snapshot of BLE GATT setup and inbound frame reception, allowing
 * the rider to tell on the go whether full telemetry is arriving and changing,
 * whether only partial/frozen beacon frames (such as `5A 18` alone) are arriving,
 * or where in the GATT link pipeline traffic stopped.
 */
@Suppress("LongParameterList") // immutable diagnostic snapshot assembled via copy()
data class LinkDiagnosticsSnapshot(
    val stage: GattStage = GattStage.DISCONNECTED,
    val stageDetail: String? = null,
    /** Preserved across an immediate disconnect when discovery or subscription failed. */
    val lastSetupFailure: String? = null,
    val rawInboundCount: Long = 0L,
    val acceptedCount: Long = 0L,
    val rejectedCount: Long = 0L,
    val firstAcceptedAtMs: Long = 0L,
    val lastRawAtMs: Long = 0L,
    val lastAcceptedAtMs: Long = 0L,
    val familyCounts: Map<Int, Int> = emptyMap(),
    val recentAcceptedMs: List<Long> = emptyList(),
    val lastPayloadHash: Int? = null,
    val unchangedStreak: Long = 0L,
    val lastRejection: FrameRejection? = null,
) {
    fun health(nowMs: Long): TelemetryHealth = when (stage) {
        GattStage.DISCONNECTED -> TelemetryHealth.DISCONNECTED
        GattStage.CONNECTING,
        GattStage.GATT_CONNECTED,
        GattStage.DISCOVERING_SERVICES,
        GattStage.SUBSCRIBING,
        -> TelemetryHealth.SETTING_UP
        GattStage.SERVICE_MISSING,
        GattStage.SUBSCRIBE_FAILED,
        -> TelemetryHealth.SETUP_FAILED
        GattStage.SUBSCRIBED -> subscribedHealth(nowMs)
    }

    private fun subscribedHealth(nowMs: Long): TelemetryHealth = when {
        acceptedCount > 0L && nowMs - lastAcceptedAtMs > LIVE_FRESH_MS -> TelemetryHealth.STALLED
        isPartialStream(nowMs) -> TelemetryHealth.PARTIAL_STREAM
        acceptedCount > 0L -> TelemetryHealth.RECEIVING
        rawInboundCount > 0L -> TelemetryHealth.PACKETS_REJECTED
        else -> TelemetryHealth.WAITING_FOR_PACKETS
    }

    private fun isPartialStream(nowMs: Long): Boolean {
        val ready = acceptedCount >= PARTIAL_CHECK_MIN_FRAMES &&
            firstAcceptedAtMs > 0L &&
            nowMs - firstAcceptedAtMs >= PARTIAL_GRACE_MS
        return ready && missingCoreFamilies().isNotEmpty()
    }

    /** Core HUD frame IDs (`0x10` speed/RPM, `0x11` gear/status) not yet seen on this connection. */
    fun missingCoreFamilies(): List<Int> = CORE_RIDE_FAMILIES.filter { (familyCounts[it] ?: 0) == 0 }

    /** Rolling accepted-frame rate over the last [RATE_WINDOW_MS] milliseconds. */
    fun framesPerSecond(nowMs: Long): Double {
        val cutoff = nowMs - RATE_WINDOW_MS
        val inWindow = recentAcceptedMs.count { it in cutoff..nowMs }
        return inWindow / (RATE_WINDOW_MS / MILLIS_PER_SEC)
    }

    /** Seconds since the last accepted telemetry frame, or null if none arrived yet. */
    fun secondsSinceLastValid(nowMs: Long): Long? =
        if (lastAcceptedAtMs > 0L) ((nowMs - lastAcceptedAtMs).coerceAtLeast(0L)) / MILLIS_PER_SEC.toLong() else null

    fun familyBreakdownText(): String = formatFamilyCounts(familyCounts)

    internal fun onStage(newStage: GattStage, detail: String?): LinkDiagnosticsSnapshot = when (newStage) {
        GattStage.CONNECTING -> LinkDiagnosticsSnapshot(
            stage = GattStage.CONNECTING,
            stageDetail = detail,
            lastSetupFailure = lastSetupFailure,
        )
        GattStage.SERVICE_MISSING, GattStage.SUBSCRIBE_FAILED -> copy(
            stage = newStage,
            stageDetail = detail,
            lastSetupFailure = detail ?: newStage.name,
        )
        GattStage.SUBSCRIBED -> copy(
            stage = newStage,
            stageDetail = detail,
            lastSetupFailure = null,
        )
        else -> copy(stage = newStage, stageDetail = detail)
    }

    internal fun onAccepted(dataId: Int, payloadHash: Int, atMillis: Long): LinkDiagnosticsSnapshot {
        val updatedFamilies = LinkedHashMap(familyCounts).apply {
            put(dataId, (get(dataId) ?: 0) + 1)
        }
        val cutoff = atMillis - RATE_WINDOW_MS
        val recent = (recentAcceptedMs.filter { it >= cutoff } + atMillis).takeLast(MAX_RECENT_SAMPLES)
        val streak = if (lastPayloadHash == payloadHash) unchangedStreak + 1L else 1L
        val firstAt = if (firstAcceptedAtMs > 0L) firstAcceptedAtMs else atMillis
        return copy(
            stage = if (stage == GattStage.DISCONNECTED) stage else GattStage.SUBSCRIBED,
            rawInboundCount = rawInboundCount + 1L,
            acceptedCount = acceptedCount + 1L,
            firstAcceptedAtMs = firstAt,
            lastRawAtMs = atMillis,
            lastAcceptedAtMs = atMillis,
            familyCounts = updatedFamilies,
            recentAcceptedMs = recent,
            lastPayloadHash = payloadHash,
            unchangedStreak = streak,
            lastSetupFailure = null,
        )
    }

    internal fun onRejected(rejection: FrameRejection, atMillis: Long): LinkDiagnosticsSnapshot = copy(
        rawInboundCount = rawInboundCount + 1L,
        rejectedCount = rejectedCount + 1L,
        lastRawAtMs = atMillis,
        lastRejection = rejection,
    )

    companion object {
        const val LIVE_FRESH_MS = 3_000L
        const val RATE_WINDOW_MS = 5_000L
        const val PARTIAL_CHECK_MIN_FRAMES = 8L
        const val PARTIAL_GRACE_MS = 1_500L
        val CORE_RIDE_FAMILIES: List<Int> = listOf(0x10, 0x11)
        private const val MILLIS_PER_SEC = 1_000.0
        private const val MAX_RECENT_SAMPLES = 64

        fun formatFrameIds(ids: Iterable<Int>): String =
            ids.joinToString(", ") { String.format(Locale.ROOT, "5A %02X", it) }

        fun formatFamilyCounts(counts: Map<Int, Int>): String =
            if (counts.isEmpty()) {
                "none"
            } else {
                counts.entries
                    .sortedBy { it.key }
                    .joinToString(" · ") { (id, count) ->
                        String.format(Locale.ROOT, "5A %02X:%d", id, count)
                    }
            }
    }
}
