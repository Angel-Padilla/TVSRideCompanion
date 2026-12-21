package dev.tvsopen.trip

import dev.tvsopen.protocol.Wire
import java.io.BufferedReader
import java.io.Closeable
import java.io.Reader
import java.io.Writer
import org.json.JSONObject

/**
 * `telemetry.jsonl`: one JSON object per line, a header and then records in
 * arrival order. Times are microseconds since [JournalHeader.monoStartNs] on
 * the phone's monotonic clock (`SystemClock.elapsedRealtimeNanos`), the clock
 * the video anchor uses. Frames are the decoded 20 bytes the driver accepted,
 * so a later catalog can read fields the recording-time HUD never showed.
 *
 * ```
 * {"type":"header","schema":1,"vehicle":"ronin_u368","catalog":"ronin_u368",...}
 * {"type":"link","t":0,"connected":true}
 * {"type":"frame","t":508999,"id":24,"hex":"5A1800000000003F3E0302..."}
 * {"type":"gap","t":612000,"dropped":3}
 * {"type":"end","t":66500000}
 * ```
 */
data class JournalHeader(
    val vehicle: String,
    val catalogId: String,
    val catalogRevision: Int,
    /** Monotonic time of journal start; record times are offsets from it. */
    val monoStartNs: Long,
    /** Local wall-clock start, for the recordings list only. */
    val wallStartMs: Long,
    val schema: Int = SCHEMA,
    val frameFormat: String = FRAME_FORMAT,
) {
    companion object {
        const val SCHEMA = 1
        const val FRAME_FORMAT = "decoded-20"
    }
}

/** One journal line after the header. */
sealed interface JournalRecord {
    /** Microseconds since [JournalHeader.monoStartNs]. */
    val tUs: Long
}

/** An accepted telemetry frame, as decoded bytes. */
class FrameRecord(override val tUs: Long, bytes: ByteArray) : JournalRecord {
    private val data = bytes.copyOf()
    val bytes: ByteArray get() = data.copyOf()
    val frameId: Int get() = data[1].toInt() and BYTE_MASK

    /** Read without copying; callers must not keep or modify the array. */
    internal fun peek(): ByteArray = data

    override fun equals(other: Any?) =
        this === other || (other is FrameRecord && tUs == other.tUs && data.contentEquals(other.data))

    override fun hashCode() = tUs.hashCode() * 31 + data.contentHashCode()

    override fun toString() = "FrameRecord(tUs=$tUs, hex=${hex(data)})"
}

/** The vehicle link came up or went down. A sample never carries across a down edge. */
data class LinkRecord(override val tUs: Long, val connected: Boolean) : JournalRecord

/** [dropped] frames were lost to a full recording buffer just before [tUs]. */
data class GapRecord(override val tUs: Long, val dropped: Int) : JournalRecord

/**
 * One phone GNSS fix stamped on the same monotonic clock (`elapsedRealtimeNanos`)
 * as video and BLE frames. [speedMps] is ground speed in m/s (`null` when the fix
 * lacks a usable speed measurement).
 */
data class GpsRecord(
    override val tUs: Long,
    val latitude: Double,
    val longitude: Double,
    val speedMps: Float? = null,
    val bearingDeg: Float? = null,
    val altitudeM: Double? = null,
    val accuracyM: Float? = null,
) : JournalRecord

/** One phone barometer pressure reading in hPa stamped on the monotonic clock. */
data class BaroRecord(
    override val tUs: Long,
    val pressureHpa: Float,
) : JournalRecord

/** Written on a clean stop. A journal without one was interrupted. */
data class EndRecord(override val tUs: Long) : JournalRecord

/** A journal as read back, with what recovery had to skip. */
data class Journal(
    val header: JournalHeader,
    val records: List<JournalRecord>,
    /** True when an [EndRecord] closed the journal. */
    val complete: Boolean,
    /** Lines that did not parse: a torn last line after a crash, or corruption. */
    val skippedLines: Int,
)

internal object JournalCodec {
    private const val TYPE = "type"
    private const val T = "t"

    fun encode(header: JournalHeader): String = JSONObject()
        .put(TYPE, "header")
        .put("schema", header.schema)
        .put("vehicle", header.vehicle)
        .put("catalog", header.catalogId)
        .put("catalogRevision", header.catalogRevision)
        .put("frameFormat", header.frameFormat)
        .put("monoStartNs", header.monoStartNs)
        .put("wallStartMs", header.wallStartMs)
        .toString()

    fun encode(record: JournalRecord): String {
        val o = JSONObject().put(T, record.tUs)
        when (record) {
            is FrameRecord -> o.put(TYPE, "frame").put("id", record.frameId).put("hex", hex(record.peek()))
            is LinkRecord -> o.put(TYPE, "link").put("connected", record.connected)
            is GapRecord -> o.put(TYPE, "gap").put("dropped", record.dropped)
            is GpsRecord -> encodeGpsRecord(o, record)
            is BaroRecord -> o.put(TYPE, "baro").put("hpa", record.pressureHpa.toDouble())
            is EndRecord -> o.put(TYPE, "end")
        }
        return o.toString()
    }

    private fun encodeGpsRecord(o: JSONObject, record: GpsRecord) {
        o.put(TYPE, "gps")
            .put("lat", record.latitude)
            .put("lon", record.longitude)
        record.speedMps?.let { o.put("spd", it.toDouble()) }
        record.bearingDeg?.let { o.put("brg", it.toDouble()) }
        record.altitudeM?.let { o.put("alt", it) }
        record.accuracyM?.let { o.put("acc", it.toDouble()) }
    }

    fun decodeHeader(line: String): JournalHeader? = parse(line)
        ?.takeIf { it.optString(TYPE) == "header" }
        ?.let {
            JournalHeader(
                vehicle = it.getString("vehicle"),
                catalogId = it.getString("catalog"),
                catalogRevision = it.getInt("catalogRevision"),
                monoStartNs = it.getLong("monoStartNs"),
                wallStartMs = it.getLong("wallStartMs"),
                schema = it.getInt("schema"),
                frameFormat = it.getString("frameFormat"),
            )
        }

    fun decodeRecord(line: String): JournalRecord? {
        val o = parse(line) ?: return null
        val t = o.optLong(T, -1)
        return if (t < 0) null else decodeTypedRecord(o.optString(TYPE), t, o)
    }

    private fun decodeTypedRecord(type: String, t: Long, o: JSONObject): JournalRecord? = when (type) {
        "frame" -> decodeJournalFrameRecord(t, o)
        "link" -> if (o.has("connected")) LinkRecord(t, o.getBoolean("connected")) else null
        "gap" -> GapRecord(t, o.optInt("dropped"))
        "gps" -> if (o.has("lat") && o.has("lon")) decodeGpsRecord(t, o) else null
        "baro" -> decodeJournalBaroRecord(t, o)
        "end" -> EndRecord(t)
        else -> null
    }

    private fun decodeGpsRecord(t: Long, o: JSONObject): GpsRecord? = runCatching {
        val lat = o.getDouble("lat")
        val lon = o.getDouble("lon")
        if (!GpsSpeedResolver.hasValidCoordinates(lat, lon)) {
            null
        } else {
            GpsRecord(
                tUs = t,
                latitude = lat,
                longitude = lon,
                speedMps = optFiniteFloat(o, "spd"),
                bearingDeg = optFiniteFloat(o, "brg"),
                altitudeM = optFiniteDouble(o, "alt"),
                accuracyM = optFiniteFloat(o, "acc"),
            )
        }
    }.getOrNull()

    internal fun optFiniteFloat(o: JSONObject, key: String): Float? =
        if (o.has(key) && !o.isNull(key)) o.getDouble(key).toFloat().takeIf(Float::isFinite) else null

    private fun optFiniteDouble(o: JSONObject, key: String): Double? =
        if (o.has(key) && !o.isNull(key)) o.getDouble(key).takeIf(Double::isFinite) else null

    private fun parse(line: String): JSONObject? = runCatching { JSONObject(line) }.getOrNull()
}

private fun decodeJournalFrameRecord(t: Long, o: JSONObject): FrameRecord? =
    unhex(o.optString("hex"))
        ?.takeIf { it.size == FRAME_SIZE && (it[1].toInt() and BYTE_MASK) == o.optInt("id", -1) }
        ?.let { FrameRecord(t, it) }

private fun decodeJournalBaroRecord(t: Long, o: JSONObject): BaroRecord? =
    if (o.has("hpa")) {
        JournalCodec.optFiniteFloat(o, "hpa")?.takeIf(BaroAltitudeFuser::isPlausiblePressure)?.let { BaroRecord(t, it) }
    } else {
        null
    }

/**
 * Appends journal lines to [out]. Not thread-safe: one writer coroutine owns it
 * (see [TelemetryRecorder]). The header is written on construction.
 */
class TelemetryJournalWriter(private val out: Writer, val header: JournalHeader) : Closeable {
    private var closed = false

    init {
        line(JournalCodec.encode(header))
    }

    fun append(record: JournalRecord) {
        check(!closed) { "journal closed" }
        line(JournalCodec.encode(record))
    }

    fun flush() = out.flush()

    /** Write the [EndRecord] and close. Later calls do nothing. */
    fun finish(endUs: Long) {
        if (closed) return
        append(EndRecord(endUs))
        close()
    }

    override fun close() {
        if (closed) return
        closed = true
        out.flush()
        out.close()
    }

    private fun line(text: String) {
        out.write(text)
        out.write("\n")
    }
}

object TelemetryJournalReader {
    /**
     * Read a journal, keeping every record that parses. A torn final line from
     * an interrupted recording is skipped, so the usable prefix survives.
     * Null when there is no readable header.
     */
    fun read(input: Reader): Journal? {
        val lines = BufferedReader(input).useLines { it.filter(String::isNotBlank).toList() }
        val header = lines.firstOrNull()?.let(JournalCodec::decodeHeader) ?: return null
        var skipped = 0
        val records = ArrayList<JournalRecord>(lines.size)
        for (line in lines.drop(1)) {
            val record = JournalCodec.decodeRecord(line)
            if (record == null) skipped++ else records += record
        }
        return Journal(header, records, complete = records.lastOrNull() is EndRecord, skippedLines = skipped)
    }
}

private const val FRAME_SIZE = Wire.FRAME_SIZE
private const val BYTE_MASK = Wire.BYTE_MASK
private const val HEX_RADIX = 16
private const val NIBBLE = 4
private const val NIBBLE_MASK = 0x0F
private const val HEX_DIGITS = "0123456789ABCDEF"

internal fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
    for (b in bytes) {
        val v = b.toInt() and BYTE_MASK
        append(HEX_DIGITS[v shr NIBBLE])
        append(HEX_DIGITS[v and NIBBLE_MASK])
    }
}

internal fun unhex(text: String): ByteArray? {
    if (text.length % 2 != 0 || text.any { Character.digit(it, HEX_RADIX) < 0 }) return null
    return ByteArray(text.length / 2) { i ->
        ((Character.digit(text[2 * i], HEX_RADIX) shl NIBBLE) or Character.digit(text[2 * i + 1], HEX_RADIX)).toByte()
    }
}
