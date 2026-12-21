package dev.tvsopen.trip

import android.content.Context
import android.net.Uri
import dev.tvsopen.protocol.SignalCatalog
import dev.tvsopen.protocol.SignalDef
import dev.tvsopen.protocol.SignalKind
import java.io.IOException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Output formats supported when exporting a recorded trip's telemetry dataframes. */
enum class DataframeFormat(
    val id: String,
    val extension: String,
    val mimeType: String,
    val label: String,
) {
    CSV("csv", "csv", "text/csv", "CSV"),
    JSON("json", "json", "application/json", "JSON"),
}

/**
 * Streams a recorded trip's inbound telemetry frames and decoded signal values
 * to [DataframeFormat.CSV] or [DataframeFormat.JSON].
 *
 * Writes directly to an [Appendable] so long recordings (tens of thousands of
 * frames) export without building a full in-memory DOM.
 */
@Suppress("TooManyFunctions") // cohesive streaming CSV and JSON dataframe writers and value formatters
object TripDataframeExporter {
    const val JSON_FORMAT_ID = "tvsride-trip-frames"
    const val JSON_FORMAT_VERSION = 1

    private const val NANOS_PER_MICRO = 1_000L
    private const val MICROS_PER_MILLI_DOUBLE = 1_000.0
    private const val MICROS_PER_MILLI_LONG = 1_000L
    private const val BYTE_MASK = 0xFF
    private const val ZERO_EPSILON = 1e-9

    fun suggestedFileName(tripId: String, format: DataframeFormat): String =
        "$tripId-dataframes.${format.extension}"

    /**
     * Write one CSV row per [FrameRecord] in [journal], returning the number of
     * exported frames. Signal columns carry the decoded value for signals owned
     * by that frame's family and stay empty (`""`) for other families.
     */
    @Suppress("LongParameterList") // pure streaming exporter accepting clip metadata, journal, and catalog
    fun writeCsv(
        out: Appendable,
        manifest: TripManifest?,
        journal: Journal,
        catalog: SignalCatalog?,
        hudDelayMs: Long = 0L,
    ): Int {
        val signals = catalog?.signals.orEmpty()
        writeCsvHeader(out, signals)
        val zeroOffsetUs = videoZeroOffsetUs(manifest, journal, hudDelayMs)
        var rowIndex = 0
        for (record in journal.records) {
            if (record is FrameRecord) {
                writeCsvFrameRow(out, rowIndex, record, journal.header.wallStartMs, zeroOffsetUs, catalog, signals)
                rowIndex++
            } else if (record is GpsRecord) {
                writeCsvGpsRow(out, rowIndex, record, journal.header.wallStartMs, zeroOffsetUs, signals.size)
                rowIndex++
            }
        }
        return rowIndex
    }

    /**
     * Write a structured JSON document containing trip metadata, link/gap
     * events, and every [FrameRecord] with raw hex bytes plus decoded signal
     * values, returning the number of exported frames.
     */
    @Suppress("LongParameterList") // pure streaming exporter accepting clip metadata, journal, and catalog
    fun writeJson(
        out: Appendable,
        manifest: TripManifest?,
        journal: Journal,
        catalog: SignalCatalog?,
        hudDelayMs: Long = 0L,
    ): Int {
        val zeroOffsetUs = videoZeroOffsetUs(manifest, journal, hudDelayMs)
        val totalFrames = journal.records.count { it is FrameRecord }
        val totalGpsFixes = journal.records.count { it is GpsRecord }
        val totalDropped = journal.records.filterIsInstance<GapRecord>().sumOf { it.dropped }

        out.append("{\n")
        appendJsonMeta(out, manifest, journal, hudDelayMs, totalFrames, totalGpsFixes, totalDropped)
        appendJsonEvents(out, journal)
        appendJsonGpsFixes(out, journal, zeroOffsetUs)
        out.append("  \"frames\": [")
        var frameIndex = 0
        for (record in journal.records) {
            if (record is FrameRecord) {
                if (frameIndex > 0) out.append(',')
                out.append('\n')
                appendJsonFrame(out, frameIndex, record, journal.header.wallStartMs, zeroOffsetUs, catalog)
                frameIndex++
            }
        }
        if (frameIndex > 0) out.append("\n  ")
        out.append("]\n}\n")
        return frameIndex + totalGpsFixes
    }

    /** Export [journal] to a user-chosen document [uri] on [Dispatchers.IO]. */
    @Suppress("LongParameterList") // IO bridge forwarding review snapshot fields to the streaming writers
    suspend fun exportToUri(
        context: Context,
        uri: Uri,
        format: DataframeFormat,
        manifest: TripManifest?,
        journal: Journal,
        catalog: SignalCatalog?,
        hudDelayMs: Long,
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val stream = context.applicationContext.contentResolver.openOutputStream(uri)
                ?: throw IOException("Cannot open destination file")
            stream.bufferedWriter(Charsets.UTF_8).use { writer ->
                when (format) {
                    DataframeFormat.CSV -> writeCsv(writer, manifest, journal, catalog, hudDelayMs)
                    DataframeFormat.JSON -> writeJson(writer, manifest, journal, catalog, hudDelayMs)
                }
            }
        }
    }

    private fun writeCsvHeader(out: Appendable, signals: List<SignalDef>) {
        out.append("frame_index,journal_time_us,video_time_ms,wall_time_ms,frame_family,raw_hex")
        for (sig in signals) {
            out.append(',').append(csvCell(sig.id))
        }
        out.append(",gps.speed,gps.latitude,gps.longitude,gps.bearing_deg,gps.altitude_m,gps.accuracy_m\n")
    }

    @Suppress("LongParameterList") // single CSV row emitter over pre-resolved offsets and signal columns
    private fun writeCsvFrameRow(
        out: Appendable,
        frameIndex: Int,
        record: FrameRecord,
        wallStartMs: Long,
        zeroOffsetUs: Long,
        catalog: SignalCatalog?,
        signals: List<SignalDef>,
    ) {
        val bytes = record.peek()
        val decodedMap = decodeById(catalog, bytes)
        val videoTimeMs = (record.tUs - zeroOffsetUs) / MICROS_PER_MILLI_DOUBLE
        val wallTimeMs = wallStartMs + record.tUs / MICROS_PER_MILLI_LONG

        out.append(frameIndex.toString()).append(',')
        out.append(record.tUs.toString()).append(',')
        out.append(String.format(Locale.ROOT, "%.1f", videoTimeMs)).append(',')
        out.append(wallTimeMs.toString()).append(',')
        out.append(csvCell(frameFamilyLabel(bytes))).append(',')
        out.append(csvCell(formatHex(bytes)))

        for (sig in signals) {
            out.append(',')
            val raw = decodedMap[sig.id]
            if (raw != null) {
                out.append(csvCell(formatCsvSignalValue(sig, raw)))
            }
        }
        out.append(",,,,,,\n")
    }

    @Suppress("LongParameterList") // single CSV GPS fix row emitter
    private fun writeCsvGpsRow(
        out: Appendable,
        rowIndex: Int,
        record: GpsRecord,
        wallStartMs: Long,
        zeroOffsetUs: Long,
        bleSignalCount: Int,
    ) {
        val videoTimeMs = (record.tUs - zeroOffsetUs) / MICROS_PER_MILLI_DOUBLE
        val wallTimeMs = wallStartMs + record.tUs / MICROS_PER_MILLI_LONG
        out.append(rowIndex.toString()).append(',')
        out.append(record.tUs.toString()).append(',')
        out.append(String.format(Locale.ROOT, "%.1f", videoTimeMs)).append(',')
        out.append(wallTimeMs.toString()).append(",GPS,")
        repeat(bleSignalCount) { out.append(',') }
        out.append(',')
        record.speedMps?.let { out.append(String.format(Locale.ROOT, "%.1f", it * GpsSpeedResolver.MPS_TO_KMH)) }
        out.append(',').append(String.format(Locale.ROOT, "%.6f", record.latitude))
        out.append(',').append(String.format(Locale.ROOT, "%.6f", record.longitude))
        out.append(',')
        record.bearingDeg?.let { out.append(String.format(Locale.ROOT, "%.1f", it)) }
        out.append(',')
        record.altitudeM?.let { out.append(String.format(Locale.ROOT, "%.1f", it)) }
        out.append(',')
        record.accuracyM?.let { out.append(String.format(Locale.ROOT, "%.1f", it)) }
        out.append('\n')
    }

    @Suppress("LongParameterList") // top-level JSON metadata writer
    private fun appendJsonMeta(
        out: Appendable,
        manifest: TripManifest?,
        journal: Journal,
        hudDelayMs: Long,
        totalFrames: Int,
        totalGpsFixes: Int,
        totalDropped: Int,
    ) {
        out.append("  \"format\": ").append(JSONObject.quote(JSON_FORMAT_ID)).append(",\n")
        out.append("  \"version\": ").append(JSON_FORMAT_VERSION.toString()).append(",\n")
        out.append("  \"tripId\": ").append(manifest?.id?.let(JSONObject::quote) ?: "null").append(",\n")
        out.append("  \"vehicle\": ").append(JSONObject.quote(journal.header.vehicle)).append(",\n")
        out.append("  \"catalogId\": ").append(JSONObject.quote(journal.header.catalogId)).append(",\n")
        out.append("  \"catalogRevision\": ").append(journal.header.catalogRevision.toString()).append(",\n")
        out.append("  \"monoStartNs\": ").append(journal.header.monoStartNs.toString()).append(",\n")
        out.append("  \"wallStartMs\": ").append(journal.header.wallStartMs.toString()).append(",\n")
        out.append("  \"hudDelayMs\": ").append(hudDelayMs.toString()).append(",\n")
        out.append("  \"complete\": ").append(journal.complete.toString()).append(",\n")
        out.append("  \"frameCount\": ").append(totalFrames.toString()).append(",\n")
        out.append("  \"gpsFixCount\": ").append(totalGpsFixes.toString()).append(",\n")
        out.append("  \"droppedFrames\": ").append(totalDropped.toString()).append(",\n")
    }

    private fun appendJsonEvents(out: Appendable, journal: Journal) {
        out.append("  \"events\": [")
        var count = 0
        for (record in journal.records) {
            val line = when (record) {
                is LinkRecord ->
                    "{\"type\":\"link\",\"journalTimeUs\":${record.tUs},\"connected\":${record.connected}}"
                is GapRecord ->
                    "{\"type\":\"gap\",\"journalTimeUs\":${record.tUs},\"dropped\":${record.dropped}}"
                is EndRecord ->
                    "{\"type\":\"end\",\"journalTimeUs\":${record.tUs}}"
                is BaroRecord ->
                    String.format(
                        Locale.ROOT,
                        "{\"type\":\"baro\",\"journalTimeUs\":%d,\"pressureHpa\":%.2f}",
                        record.tUs,
                        record.pressureHpa,
                    )
                is FrameRecord, is GpsRecord -> null
            }
            if (line != null) {
                if (count > 0) out.append(',')
                out.append("\n    ").append(line)
                count++
            }
        }
        if (count > 0) out.append("\n  ")
        out.append("],\n")
    }

    private fun appendJsonGpsFixes(out: Appendable, journal: Journal, zeroOffsetUs: Long) {
        out.append("  \"gpsFixes\": [")
        var count = 0
        for (record in journal.records) {
            if (record is GpsRecord) {
                if (count > 0) out.append(',')
                val videoTimeMs = (record.tUs - zeroOffsetUs) / MICROS_PER_MILLI_DOUBLE
                val wallTimeMs = journal.header.wallStartMs + record.tUs / MICROS_PER_MILLI_LONG
                out.append("\n    {")
                out.append("\"journalTimeUs\":").append(record.tUs.toString())
                out.append(",\"videoTimeMs\":").append(String.format(Locale.ROOT, "%.1f", videoTimeMs))
                out.append(",\"wallTimeMs\":").append(wallTimeMs.toString())
                out.append(",\"latitude\":").append(String.format(Locale.ROOT, "%.6f", record.latitude))
                out.append(",\"longitude\":").append(String.format(Locale.ROOT, "%.6f", record.longitude))
                record.speedMps?.let { mps ->
                    out.append(",\"speedMps\":").append(String.format(Locale.ROOT, "%.2f", mps))
                    out.append(",\"speedKmh\":")
                        .append(String.format(Locale.ROOT, "%.1f", mps * GpsSpeedResolver.MPS_TO_KMH))
                }
                record.bearingDeg?.let { out.append(",\"bearingDeg\":").append(String.format(Locale.ROOT, "%.1f", it)) }
                record.altitudeM?.let { out.append(",\"altitudeM\":").append(String.format(Locale.ROOT, "%.1f", it)) }
                record.accuracyM?.let { out.append(",\"accuracyM\":").append(String.format(Locale.ROOT, "%.1f", it)) }
                out.append('}')
                count++
            }
        }
        if (count > 0) out.append("\n  ")
        out.append("],\n")
    }

    @Suppress("LongParameterList") // single JSON frame object emitter
    private fun appendJsonFrame(
        out: Appendable,
        frameIndex: Int,
        record: FrameRecord,
        wallStartMs: Long,
        zeroOffsetUs: Long,
        catalog: SignalCatalog?,
    ) {
        val bytes = record.peek()
        val frameId = if (bytes.size >= 2) bytes[1].toInt() and BYTE_MASK else -1
        val videoTimeMs = (record.tUs - zeroOffsetUs) / MICROS_PER_MILLI_DOUBLE
        val wallTimeMs = wallStartMs + record.tUs / MICROS_PER_MILLI_LONG
        val decoded = catalog?.decode(bytes).orEmpty()

        out.append("    {")
        out.append("\"index\":").append(frameIndex.toString())
        out.append(",\"journalTimeUs\":").append(record.tUs.toString())
        out.append(",\"videoTimeMs\":").append(String.format(Locale.ROOT, "%.1f", videoTimeMs))
        out.append(",\"wallTimeMs\":").append(wallTimeMs.toString())
        out.append(",\"frameId\":").append(frameId.toString())
        out.append(",\"frameFamily\":").append(JSONObject.quote(frameFamilyLabel(bytes)))
        out.append(",\"rawHex\":").append(JSONObject.quote(formatHex(bytes)))
        out.append(",\"signals\":{")
        decoded.forEachIndexed { idx, (sig, raw) ->
            if (idx > 0) out.append(',')
            out.append(JSONObject.quote(sig.id)).append(':').append(formatJsonSignalLiteral(sig, raw))
        }
        out.append("}}")
    }

    private fun decodeById(catalog: SignalCatalog?, bytes: ByteArray): Map<String, Long> =
        catalog?.decode(bytes)?.associate { (def, raw) -> def.id to raw }.orEmpty()

    private fun videoZeroOffsetUs(manifest: TripManifest?, journal: Journal, hudDelayMs: Long): Long {
        val monoStartNs = journal.header.monoStartNs
        val videoZeroNs = manifest?.anchors?.videoZeroMonoNs ?: monoStartNs
        return Math.floorDiv(videoZeroNs - monoStartNs, NANOS_PER_MICRO) - hudDelayMs * MICROS_PER_MILLI_LONG
    }

    private fun formatCsvSignalValue(signal: SignalDef, raw: Long): String = when (signal.kind) {
        SignalKind.NUMBER -> formatNumericLiteral(signal, raw)
        SignalKind.FLAG -> if (raw != 0L) "1" else "0"
        SignalKind.CODE -> signal.codeLabel(raw) ?: raw.toString()
        SignalKind.CLOCK -> formatClock(signal, raw)
    }

    private fun formatJsonSignalLiteral(signal: SignalDef, raw: Long): String = when (signal.kind) {
        SignalKind.NUMBER -> formatNumericLiteral(signal, raw)
        SignalKind.FLAG -> if (raw != 0L) "true" else "false"
        SignalKind.CODE -> signal.codeLabel(raw)?.let(JSONObject::quote) ?: raw.toString()
        SignalKind.CLOCK -> JSONObject.quote(formatClock(signal, raw))
    }

    private fun formatNumericLiteral(signal: SignalDef, raw: Long): String {
        val v = signal.value(raw)
        val clean = if (abs(v) < ZERO_EPSILON) 0.0 else v
        return if (!signal.truncate && signal.scale < 1.0) {
            String.format(Locale.ROOT, "%.1f", clean)
        } else {
            clean.roundToLong().toString()
        }
    }

    private fun formatClock(signal: SignalDef, raw: Long): String =
        signal.clockParts(raw).joinToString(":") { String.format(Locale.ROOT, "%02d", it) }

    private fun frameFamilyLabel(bytes: ByteArray): String =
        if (bytes.size >= 2) {
            String.format(Locale.ROOT, "%02X %02X", bytes[0].toInt() and BYTE_MASK, bytes[1].toInt() and BYTE_MASK)
        } else {
            ""
        }

    private fun formatHex(bytes: ByteArray): String =
        bytes.joinToString(" ") { String.format(Locale.ROOT, "%02X", it.toInt() and BYTE_MASK) }

    private const val CSV_QUOTE_TRIGGERS = ",\"\n\r"

    private fun csvCell(value: String): String =
        if (value.any(CSV_QUOTE_TRIGGERS::contains)) {
            "\"${value.replace("\"", "\"\"")}\""
        } else {
            value
        }
}
