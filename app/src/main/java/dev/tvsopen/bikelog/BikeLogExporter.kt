package dev.tvsopen.bikelog

import android.content.Context
import android.net.Uri
import dev.tvsopen.protocol.Field
import dev.tvsopen.protocol.SignalCatalog
import dev.tvsopen.protocol.SignalCatalogs
import dev.tvsopen.protocol.SignalDef
import dev.tvsopen.protocol.SignalKind
import dev.tvsopen.protocol.VehicleModel
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Decompressed file formats offered when exporting a compressed `.jsonl.gz` motorcycle log. */
enum class BikeLogExportFormat(
    val id: String,
    val extension: String,
    val mimeType: String,
    val label: String,
) {
    CSV("csv", "csv", "text/csv", "CSV"),
    JSON("json", "json", "application/json", "JSON"),
    JSONL("jsonl", "jsonl", "application/x-ndjson", "JSONL"),
}

/**
 * Decompresses a stored `.jsonl.gz` motorcycle connection log on the fly and
 * streams it to [BikeLogExportFormat.CSV], [BikeLogExportFormat.JSON], or
 * [BikeLogExportFormat.JSONL] without holding the decompressed session in RAM.
 */
@Suppress("TooManyFunctions") // cohesive streaming CSV, JSON, and JSONL decompressed writers
object BikeLogExporter {
    const val JSON_FORMAT_ID = "tvsride-bike-log"
    const val JSON_FORMAT_VERSION = 1

    private const val MICROS_PER_MILLI_DOUBLE = 1_000.0
    private const val ZERO_EPSILON = 1e-9

    private val NON_META_DRIVER_FIELDS: List<String> = Field.entries
        .filterNot { it == Field.START_BYTE || it == Field.DATA_ID || it == Field.CHECKSUM || it == Field.END_BYTE }
        .map { it.name }

    fun suggestedFileName(logId: String, format: BikeLogExportFormat): String =
        "bikelog-$logId.${format.extension}"

    suspend fun exportToUri(
        context: Context,
        manager: BikeLogManager,
        logId: String,
        format: BikeLogExportFormat,
        uri: Uri,
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            manager.flushIfActive(logId)
            val gzFile = manager.store.gzFile(logId)
            if (!gzFile.isFile) throw IOException("Compressed bike log not found: $logId")
            val out = context.contentResolver.openOutputStream(uri)
                ?: throw IOException("Cannot open export destination")
            out.use { stream -> exportDecompressed(gzFile, format, stream) }
        }
    }

    @Throws(IOException::class)
    fun exportDecompressed(gzFile: File, format: BikeLogExportFormat, out: OutputStream): Int {
        val writer = BufferedWriter(OutputStreamWriter(out, StandardCharsets.UTF_8))
        val exported = when (format) {
            BikeLogExportFormat.JSONL -> writeDecompressedJsonl(gzFile, writer)
            BikeLogExportFormat.CSV -> writeDecompressedCsv(gzFile, writer)
            BikeLogExportFormat.JSON -> writeDecompressedJson(gzFile, writer)
        }
        writer.flush()
        return exported
    }

    private fun writeDecompressedJsonl(gzFile: File, out: Appendable): Int {
        var catalog: SignalCatalog? = null
        var count = 0
        val ok = BikeLogReader.stream(
            gzFile = gzFile,
            onHeader = { h ->
                catalog = resolveCatalog(h)
                out.append(BikeLogCodec.encodeHeader(h)).append('\n')
            },
            onRecord = { r ->
                out.append(encodeEnrichedJsonlRecord(r, catalog)).append('\n')
                count++
            },
        )
        if (!ok) throw IOException("Corrupt or empty compressed bike log")
        return count
    }

    private fun encodeEnrichedJsonlRecord(record: BikeLogRecord, catalog: SignalCatalog?): String {
        if (record !is BikePacketRecord || record.status != BikePacketStatus.ACCEPTED || catalog == null) {
            return BikeLogCodec.encodeRecord(record)
        }
        val base = JSONObject(BikeLogCodec.encodeRecord(record))
        val signalsObj = buildDecodedSignalsJson(record, catalog)
        if (signalsObj.length() > 0) {
            base.put("signals", signalsObj)
        }
        return base.toString()
    }

    private fun writeDecompressedCsv(gzFile: File, out: Appendable): Int {
        var catalog: SignalCatalog? = null
        var signals: List<SignalDef> = emptyList()
        var rowIndex = 0
        val ok = BikeLogReader.stream(
            gzFile = gzFile,
            onHeader = { h ->
                catalog = resolveCatalog(h)
                signals = catalog?.signals.orEmpty()
                writeCsvHeader(out, signals)
            },
            onRecord = { r ->
                writeCsvRow(out, rowIndex, r, catalog, signals)
                rowIndex++
            },
        )
        if (!ok) throw IOException("Corrupt or empty compressed bike log")
        return rowIndex
    }

    private fun writeCsvHeader(out: Appendable, signals: List<SignalDef>) {
        out.append("index,t_us,elapsed_ms,wall_time_ms,record_type,status,frame_id_hex,raw_hex,detail")
        if (signals.isNotEmpty()) {
            for (sig in signals) {
                out.append(',').append(csvEscape(sig.id))
            }
        } else {
            for (field in NON_META_DRIVER_FIELDS) {
                out.append(',').append(field.lowercase(Locale.ROOT))
            }
        }
        out.append('\n')
    }

    private fun writeCsvRow(
        out: Appendable,
        rowIndex: Int,
        record: BikeLogRecord,
        catalog: SignalCatalog?,
        signals: List<SignalDef>,
    ) {
        val elapsedMs = String.format(Locale.US, "%.3f", record.tUs / MICROS_PER_MILLI_DOUBLE)
        out.append(rowIndex.toString()).append(',')
            .append(record.tUs.toString()).append(',')
            .append(elapsedMs).append(',')
            .append(record.wallMs.toString()).append(',')

        when (record) {
            is BikePacketRecord -> appendCsvPacketColumns(out, record, catalog, signals)
            is BikeStageRecord -> {
                out.append("stage,").append(csvEscape(record.stage)).append(",,,")
                    .append(csvEscape(record.detail.orEmpty()))
                appendBlankColumns(out, trailingColumnCount(signals))
            }
            is BikeGapRecord -> {
                out.append("gap,overflow,,,").append("dropped=").append(record.dropped.toString())
                appendBlankColumns(out, trailingColumnCount(signals))
            }
            is BikeEndRecord -> {
                out.append("end,").append(csvEscape(record.reason)).append(",,,")
                    .append("packets=").append(record.totalPackets.toString())
                appendBlankColumns(out, trailingColumnCount(signals))
            }
        }
        out.append('\n')
    }

    private fun appendCsvPacketColumns(
        out: Appendable,
        record: BikePacketRecord,
        catalog: SignalCatalog?,
        signals: List<SignalDef>,
    ) {
        val idHex = record.dataId?.let { String.format(Locale.ROOT, "0x%02X", it) }.orEmpty()
        val detail = record.dropSummary ?: record.dropKind.orEmpty()
        out.append("packet,")
            .append(record.status.wireId).append(',')
            .append(idHex).append(',')
            .append(BikeLogCodec.toHex(record.peekBytes())).append(',')
            .append(csvEscape(detail))

        if (signals.isNotEmpty()) {
            appendCatalogSignalCsvCells(out, record, catalog, signals)
        } else {
            for (fieldName in NON_META_DRIVER_FIELDS) {
                out.append(',')
                record.driverFields[fieldName]?.let { out.append(it.toString()) }
            }
        }
    }

    private fun appendCatalogSignalCsvCells(
        out: Appendable,
        record: BikePacketRecord,
        catalog: SignalCatalog?,
        signals: List<SignalDef>,
    ) {
        val bytes = record.peekBytes()
        val accepted = record.status == BikePacketStatus.ACCEPTED && catalog?.accepts(bytes) == true
        for (sig in signals) {
            out.append(',')
            val raw = if (accepted && sig.frameId == record.dataId) sig.rawFrom(bytes) else null
            if (raw != null) out.append(csvEscape(formatSignalCsvText(sig, raw)))
        }
    }

    private fun writeDecompressedJson(gzFile: File, out: Appendable): Int {
        var header: BikeLogHeader? = null
        var catalog: SignalCatalog? = null
        val events = ArrayList<String>()
        var packetCount = 0

        val ok = BikeLogReader.stream(
            gzFile = gzFile,
            onHeader = { h ->
                header = h
                catalog = resolveCatalog(h)
                out.append("{\n")
                out.append("  \"format\": ").append(JSONObject.quote(JSON_FORMAT_ID)).append(",\n")
                out.append("  \"version\": ").append(JSON_FORMAT_VERSION.toString()).append(",\n")
                appendJsonHeaderMeta(out, h)
                out.append("  \"packets\": [")
            },
            onRecord = { r ->
                if (r is BikePacketRecord) {
                    out.append(if (packetCount == 0) "\n    " else ",\n    ")
                    out.append(encodePacketJson(packetCount, r, catalog))
                    packetCount++
                } else {
                    events += BikeLogCodec.encodeRecord(r)
                }
            },
        )
        if (!ok || header == null) throw IOException("Corrupt or empty compressed bike log")
        if (packetCount > 0) out.append('\n').append("  ")
        out.append("],\n")
        appendJsonEventsArray(out, events)
        out.append("}\n")
        return packetCount + events.size
    }

    private fun appendJsonHeaderMeta(out: Appendable, h: BikeLogHeader) {
        val meta = JSONObject()
            .put("logId", h.logId)
            .put("address", h.address)
            .put("vehicle", h.vehicle)
            .put("vehicleDisplayName", h.vehicleDisplayName)
            .put("catalogRevision", h.catalogRevision)
            .put("monoStartNs", h.monoStartNs)
            .put("wallStartMs", h.wallStartMs)
            .apply { h.catalogId?.let { put("catalog", it) } }
        out.append("  \"metadata\": ").append(meta.toString()).append(",\n")
    }

    private fun appendJsonEventsArray(out: Appendable, events: List<String>) {
        out.append("  \"events\": [")
        events.forEachIndexed { idx, json ->
            out.append(if (idx == 0) "\n    " else ",\n    ")
            out.append(json)
        }
        if (events.isNotEmpty()) out.append('\n').append("  ")
        out.append("]\n")
    }

    private fun encodePacketJson(index: Int, record: BikePacketRecord, catalog: SignalCatalog?): String {
        val obj = JSONObject()
            .put("index", index)
            .put("tUs", record.tUs)
            .put("wallMs", record.wallMs)
            .put("status", record.status.wireId)
            .put("rawHex", BikeLogCodec.toHex(record.peekBytes()))
        record.dataId?.let {
            obj.put("frameId", it)
            obj.put("frameIdHex", String.format(Locale.ROOT, "0x%02X", it))
        }
        record.dropKind?.let { obj.put("dropKind", it) }
        record.dropSummary?.let { obj.put("dropSummary", it) }
        if (record.driverFields.isNotEmpty()) {
            val fieldsObj = JSONObject()
            for ((k, v) in record.driverFields) fieldsObj.put(k, v)
            obj.put("fields", fieldsObj)
        }
        if (record.status == BikePacketStatus.ACCEPTED && catalog != null) {
            val signalsObj = buildDecodedSignalsJson(record, catalog)
            if (signalsObj.length() > 0) obj.put("signals", signalsObj)
        }
        return obj.toString()
    }

    private fun buildDecodedSignalsJson(record: BikePacketRecord, catalog: SignalCatalog): JSONObject {
        val signalsObj = JSONObject()
        val bytes = record.peekBytes()
        val frameId = record.dataId
        if (!catalog.accepts(bytes) || frameId == null) return signalsObj
        for (sig in catalog.signalsFor(frameId)) {
            val raw = sig.rawFrom(bytes)
            if (raw != null) {
                putSignalJsonValue(signalsObj, sig, raw)
            }
        }
        return signalsObj
    }

    private fun putSignalJsonValue(target: JSONObject, sig: SignalDef, raw: Long) {
        when (sig.kind) {
            SignalKind.FLAG -> target.put(sig.id, raw != 0L)
            SignalKind.CLOCK -> target.put(sig.id, formatClock(sig, raw))
            SignalKind.CODE -> {
                target.put(sig.id, raw)
                sig.codeLabel(raw)?.let { target.put("${sig.id}_label", it) }
            }
            SignalKind.NUMBER -> {
                val v = sig.value(raw)
                val rounded = v.roundToLong()
                if (abs(v - rounded.toDouble()) < ZERO_EPSILON) {
                    target.put(sig.id, rounded)
                } else {
                    target.put(sig.id, cleanDecimal(v).toDouble())
                }
            }
        }
    }

    private fun formatSignalCsvText(sig: SignalDef, raw: Long): String = when (sig.kind) {
        SignalKind.FLAG -> if (raw != 0L) "1" else "0"
        SignalKind.CLOCK -> formatClock(sig, raw)
        SignalKind.CODE -> sig.codeLabel(raw)?.let { "$raw ($it)" } ?: raw.toString()
        SignalKind.NUMBER -> cleanDecimal(sig.value(raw))
    }

    private fun formatClock(sig: SignalDef, raw: Long): String {
        val parts = sig.clockParts(raw)
        return parts.mapIndexed { idx, part ->
            if (idx == 0) part.toString() else String.format(Locale.US, "%02d", part)
        }.joinToString(":")
    }

    private fun cleanDecimal(value: Double): String {
        val rounded = value.roundToLong()
        return if (abs(value - rounded.toDouble()) < ZERO_EPSILON) {
            rounded.toString()
        } else {
            String.format(Locale.US, "%.4f", value).trimEnd('0').trimEnd('.')
        }
    }

    private fun trailingColumnCount(signals: List<SignalDef>): Int =
        if (signals.isNotEmpty()) signals.size else NON_META_DRIVER_FIELDS.size

    private fun appendBlankColumns(out: Appendable, count: Int) {
        repeat(count) { out.append(',') }
    }

    private val CSV_SPECIAL_CHARS = charArrayOf(',', '"', '\n', '\r')

    private fun csvEscape(value: String): String =
        if (value.any(CSV_SPECIAL_CHARS::contains)) {
            "\"${value.replace("\"", "\"\"")}\""
        } else {
            value
        }

    private fun resolveCatalog(header: BikeLogHeader): SignalCatalog? {
        val byId = header.catalogId?.let(SignalCatalogs::forId)
        if (byId != null) return byId
        val model = runCatching { VehicleModel.valueOf(header.vehicle) }.getOrNull()
        return model?.let(SignalCatalogs::forModel)
    }
}
