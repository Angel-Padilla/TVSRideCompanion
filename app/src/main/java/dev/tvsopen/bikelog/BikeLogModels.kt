package dev.tvsopen.bikelog

import java.util.Locale
import org.json.JSONObject

/** Classification of an inbound BLE packet captured during a motorcycle connection session. */
enum class BikePacketStatus(val wireId: String) {
    /** Decoded cleanly by the active [dev.tvsopen.protocol.ProtocolDriver]. */
    ACCEPTED("accepted"),

    /** Cluster handshake challenge answered by the active driver. */
    CHALLENGE("challenge"),

    /** Rejected, non-telemetry ack, or unrecognized frame classified by `FrameInspector`. */
    REJECTED("rejected"),
    ;

    companion object {
        fun fromWire(raw: String?): BikePacketStatus =
            entries.firstOrNull { it.wireId.equals(raw?.trim(), ignoreCase = true) } ?: REJECTED
    }
}

/** First line of a compressed `.jsonl.gz` motorcycle connection log. */
@Suppress("LongParameterList") // immutable session header fields persisted on line 1 of the journal
data class BikeLogHeader(
    val logId: String,
    val address: String,
    val vehicle: String,
    val vehicleDisplayName: String,
    val catalogId: String?,
    val catalogRevision: Int,
    val monoStartNs: Long,
    val wallStartMs: Long,
    val schema: Int = SCHEMA,
) {
    companion object {
        const val SCHEMA = 1
    }
}

/** One timestamped event or inbound packet inside a compressed motorcycle connection log. */
sealed interface BikeLogRecord {
    /** Microseconds since [BikeLogHeader.monoStartNs]. */
    val tUs: Long

    /** Wall-clock epoch milliseconds when the event arrived. */
    val wallMs: Long
}

/** An inbound BLE packet received while connected to the motorcycle. */
@Suppress("LongParameterList") // captures raw bytes, decode status, rejection metadata, and driver fields
class BikePacketRecord(
    override val tUs: Long,
    override val wallMs: Long,
    val status: BikePacketStatus,
    val dataId: Int?,
    bytes: ByteArray,
    val dropKind: String? = null,
    val dropSummary: String? = null,
    val driverFields: Map<String, Long> = emptyMap(),
) : BikeLogRecord {
    private val payload = bytes.copyOf()

    val bytes: ByteArray get() = payload.copyOf()

    internal fun peekBytes(): ByteArray = payload

    override fun equals(other: Any?): Boolean =
        this === other || (
            other is BikePacketRecord &&
                tUs == other.tUs &&
                wallMs == other.wallMs &&
                status == other.status &&
                dataId == other.dataId &&
                payload.contentEquals(other.payload) &&
                dropKind == other.dropKind &&
                dropSummary == other.dropSummary &&
                driverFields == other.driverFields
            )

    override fun hashCode(): Int {
        var result = tUs.hashCode()
        result = HASH_MULT * result + wallMs.hashCode()
        result = HASH_MULT * result + status.hashCode()
        result = HASH_MULT * result + (dataId ?: 0)
        result = HASH_MULT * result + payload.contentHashCode()
        result = HASH_MULT * result + driverFields.hashCode()
        return result
    }

    private companion object {
        const val HASH_MULT = 31
    }
}

/** GATT lifecycle milestone observed during the connection session. */
data class BikeStageRecord(
    override val tUs: Long,
    override val wallMs: Long,
    val stage: String,
    val detail: String? = null,
) : BikeLogRecord

/** Count of inbound packets dropped if the non-blocking recorder queue ever saturated. */
data class BikeGapRecord(
    override val tUs: Long,
    override val wallMs: Long,
    val dropped: Int,
) : BikeLogRecord

/** Closing marker written when the motorcycle disconnects cleanly. */
data class BikeEndRecord(
    override val tUs: Long,
    override val wallMs: Long,
    val reason: String,
    val totalPackets: Int,
    val acceptedPackets: Int,
    val rejectedPackets: Int,
) : BikeLogRecord

/** Lightweight summary of a saved `.jsonl.gz` bike log, cached in `<logId>.meta.json`. */
@Suppress("LongParameterList") // flat persisted index entry for fast list rendering without decompressing
data class BikeLogSummary(
    val logId: String,
    val address: String,
    val vehicle: String,
    val vehicleDisplayName: String,
    val catalogId: String?,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    val durationMs: Long,
    val totalPackets: Int,
    val acceptedPackets: Int,
    val rejectedPackets: Int,
    val droppedPackets: Int,
    val compressedBytes: Long,
    val complete: Boolean,
) {
    /** Tail identifier safe for compact badges (e.g. `••:4F:A2`). */
    val shortAddress: String
        get() = formatShortBikeAddress(address)
}

/** Live counters published at ~1 Hz while an active connection log is being recorded. */
@Suppress("LongParameterList") // immutable UI status snapshot for an active connection recording
data class ActiveBikeLogStatus(
    val logId: String,
    val address: String,
    val vehicle: String,
    val vehicleDisplayName: String,
    val startedAtMs: Long,
    val totalPackets: Int,
    val acceptedPackets: Int,
    val rejectedPackets: Int,
    val compressedBytes: Long,
) {
    val shortAddress: String
        get() = formatShortBikeAddress(address)
}

fun formatShortBikeAddress(address: String): String {
    val trimmed = address.trim().uppercase(Locale.ROOT)
    return if (trimmed.length >= SHORT_MAC_TAIL_LEN) {
        "••:${trimmed.takeLast(SHORT_MAC_TAIL_LEN)}"
    } else {
        trimmed
    }
}

private const val SHORT_MAC_TAIL_LEN = 5

/** JSON Lines encoder/decoder for `.jsonl.gz` records and `.meta.json` sidecar summaries. */
@Suppress("TooManyFunctions") // cohesive JSONL codec for header, records, hex helpers, and summary sidecar
internal object BikeLogCodec {
    private const val KEY_TYPE = "type"
    private const val KEY_T = "t"
    private const val KEY_WALL = "wallMs"
    private const val BYTE_MASK = 0xFF
    private const val HEX_RADIX = 16
    private const val HEX_PAIR_CHARS = 2
    private const val NIBBLE_SHIFT = 4
    private const val LOW_NIBBLE_MASK = 0x0F
    private const val HEX_DIGITS = "0123456789ABCDEF"

    fun encodeHeader(header: BikeLogHeader): String = JSONObject()
        .put(KEY_TYPE, "header")
        .put("schema", header.schema)
        .put("logId", header.logId)
        .put("address", header.address)
        .put("vehicle", header.vehicle)
        .put("vehicleDisplayName", header.vehicleDisplayName)
        .put("catalogRevision", header.catalogRevision)
        .put("monoStartNs", header.monoStartNs)
        .put("wallStartMs", header.wallStartMs)
        .apply { header.catalogId?.let { put("catalog", it) } }
        .toString()

    fun decodeHeader(line: String): BikeLogHeader? = parseJson(line)
        ?.takeIf { it.optString(KEY_TYPE) == "header" && it.has("logId") }
        ?.let { o ->
            BikeLogHeader(
                logId = o.getString("logId"),
                address = o.optString("address", ""),
                vehicle = o.optString("vehicle", "UNKNOWN"),
                vehicleDisplayName = o.optString("vehicleDisplayName", "Unknown"),
                catalogId = o.optString("catalog", "").ifEmpty { null },
                catalogRevision = o.optInt("catalogRevision", 0),
                monoStartNs = o.optLong("monoStartNs", 0L),
                wallStartMs = o.optLong("wallStartMs", 0L),
                schema = o.optInt("schema", BikeLogHeader.SCHEMA),
            )
        }

    fun encodeRecord(record: BikeLogRecord): String {
        val o = JSONObject()
            .put(KEY_T, record.tUs)
            .put(KEY_WALL, record.wallMs)
        when (record) {
            is BikePacketRecord -> encodePacket(o, record)
            is BikeStageRecord -> {
                o.put(KEY_TYPE, "stage").put("stage", record.stage)
                record.detail?.let { o.put("detail", it) }
            }
            is BikeGapRecord -> o.put(KEY_TYPE, "gap").put("dropped", record.dropped)
            is BikeEndRecord -> o.put(KEY_TYPE, "end")
                .put("reason", record.reason)
                .put("totalPackets", record.totalPackets)
                .put("acceptedPackets", record.acceptedPackets)
                .put("rejectedPackets", record.rejectedPackets)
        }
        return o.toString()
    }

    private fun encodePacket(o: JSONObject, record: BikePacketRecord) {
        o.put(KEY_TYPE, "packet")
            .put("status", record.status.wireId)
            .put("hex", toHex(record.peekBytes()))
        record.dataId?.let { o.put("id", it) }
        record.dropKind?.let { o.put("dropKind", it) }
        record.dropSummary?.let { o.put("dropSummary", it) }
        if (record.driverFields.isNotEmpty()) {
            val fieldsObj = JSONObject()
            for ((k, v) in record.driverFields) {
                fieldsObj.put(k, v)
            }
            o.put("fields", fieldsObj)
        }
    }

    fun decodeRecord(line: String): BikeLogRecord? {
        val o = parseJson(line)
        val t = o?.optLong(KEY_T, -1L) ?: -1L
        if (o == null || t < 0L) return null
        val wall = o.optLong(KEY_WALL, 0L)
        return when (o.optString(KEY_TYPE)) {
            "packet" -> decodePacket(t, wall, o)
            "stage" -> BikeStageRecord(
                tUs = t,
                wallMs = wall,
                stage = o.optString("stage", ""),
                detail = o.optString("detail", "").ifEmpty { null },
            )
            "gap" -> o.optInt("dropped", 0).takeIf { it > 0 }?.let { BikeGapRecord(t, wall, it) }
            "end" -> BikeEndRecord(
                tUs = t,
                wallMs = wall,
                reason = o.optString("reason", "disconnected"),
                totalPackets = o.optInt("totalPackets", 0),
                acceptedPackets = o.optInt("acceptedPackets", 0),
                rejectedPackets = o.optInt("rejectedPackets", 0),
            )
            else -> null
        }
    }

    private fun decodePacket(t: Long, wall: Long, o: JSONObject): BikePacketRecord? {
        val bytes = fromHex(o.optString("hex", "")) ?: return null
        val fieldsObj = o.optJSONObject("fields")
        val fields = if (fieldsObj == null) {
            emptyMap()
        } else {
            val map = LinkedHashMap<String, Long>()
            for (key in fieldsObj.keys()) {
                map[key] = fieldsObj.optLong(key, 0L)
            }
            map
        }
        val dataId = if (o.has("id")) {
            o.optInt("id")
        } else {
            bytes.getOrNull(1)?.let { it.toInt() and BYTE_MASK }
        }
        return BikePacketRecord(
            tUs = t,
            wallMs = wall,
            status = BikePacketStatus.fromWire(o.optString("status", "")),
            dataId = dataId,
            bytes = bytes,
            dropKind = o.optString("dropKind", "").ifEmpty { null },
            dropSummary = o.optString("dropSummary", "").ifEmpty { null },
            driverFields = fields,
        )
    }

    fun encodeSummary(summary: BikeLogSummary): String = JSONObject()
        .put("logId", summary.logId)
        .put("address", summary.address)
        .put("vehicle", summary.vehicle)
        .put("vehicleDisplayName", summary.vehicleDisplayName)
        .put("startedAtMs", summary.startedAtMs)
        .put("durationMs", summary.durationMs)
        .put("totalPackets", summary.totalPackets)
        .put("acceptedPackets", summary.acceptedPackets)
        .put("rejectedPackets", summary.rejectedPackets)
        .put("droppedPackets", summary.droppedPackets)
        .put("compressedBytes", summary.compressedBytes)
        .put("complete", summary.complete)
        .apply {
            summary.catalogId?.let { put("catalog", it) }
            summary.endedAtMs?.let { put("endedAtMs", it) }
        }
        .toString()

    fun decodeSummary(json: String, actualCompressedBytes: Long? = null): BikeLogSummary? =
        parseJson(json)?.takeIf { it.has("logId") }?.let { o ->
            BikeLogSummary(
                logId = o.getString("logId"),
                address = o.optString("address", ""),
                vehicle = o.optString("vehicle", "UNKNOWN"),
                vehicleDisplayName = o.optString("vehicleDisplayName", "Unknown"),
                catalogId = o.optString("catalog", "").ifEmpty { null },
                startedAtMs = o.optLong("startedAtMs", 0L),
                endedAtMs = if (o.has("endedAtMs") && !o.isNull("endedAtMs")) o.optLong("endedAtMs") else null,
                durationMs = o.optLong("durationMs", 0L),
                totalPackets = o.optInt("totalPackets", 0),
                acceptedPackets = o.optInt("acceptedPackets", 0),
                rejectedPackets = o.optInt("rejectedPackets", 0),
                droppedPackets = o.optInt("droppedPackets", 0),
                compressedBytes = actualCompressedBytes ?: o.optLong("compressedBytes", 0L),
                complete = o.optBoolean("complete", false),
            )
        }

    fun toHex(bytes: ByteArray): String = buildString(bytes.size * HEX_PAIR_CHARS) {
        for (b in bytes) {
            val v = b.toInt() and BYTE_MASK
            append(HEX_DIGITS[v ushr NIBBLE_SHIFT])
            append(HEX_DIGITS[v and LOW_NIBBLE_MASK])
        }
    }

    fun fromHex(hex: String): ByteArray? {
        if (hex.isEmpty() || hex.length % HEX_PAIR_CHARS != 0) return null
        return runCatching {
            ByteArray(hex.length / HEX_PAIR_CHARS) { idx ->
                hex.substring(idx * HEX_PAIR_CHARS, idx * HEX_PAIR_CHARS + HEX_PAIR_CHARS)
                    .toInt(HEX_RADIX)
                    .toByte()
            }
        }.getOrNull()
    }

    private fun parseJson(text: String): JSONObject? =
        if (text.isBlank()) null else runCatching { JSONObject(text) }.getOrNull()
}
