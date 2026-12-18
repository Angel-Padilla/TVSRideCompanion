package dev.tvsopen.bikelog

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException

/**
 * On-disk repository of compressed `.jsonl.gz` motorcycle connection logs under
 * `<filesDir>/bike_logs/`.
 *
 * Streams `.jsonl.gz` entries without loading entire sessions into memory, and
 * automatically recovers interrupted `.jsonl.gz` files (e.g. if the phone lost
 * power mid-ride before disconnect) using their `SYNC_FLUSH` DEFLATE blocks.
 */
class BikeLogStore(val rootDir: File) {

    fun gzFile(logId: String): File = File(rootDir, "$logId$GZ_SUFFIX")

    fun metaFile(logId: String): File = File(rootDir, "$logId$META_SUFFIX")

    /**
     * List all completed (or crash-recovered) logs sorted newest-first,
     * excluding [activeLogId] if a session is currently open and writing.
     */
    fun listSummaries(activeLogId: String? = null): List<BikeLogSummary> {
        if (!rootDir.isDirectory) return emptyList()
        val gzFiles = rootDir.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(GZ_SUFFIX) }
        return gzFiles.mapNotNull { file ->
            val logId = file.name.removeSuffix(GZ_SUFFIX)
            if (logId == activeLogId) {
                null
            } else {
                loadOrRecoverSummary(logId, file)
            }
        }.sortedByDescending { it.startedAtMs }
    }

    fun delete(logId: String): Boolean {
        val clean = sanitizeToken(logId)
        if (clean.isEmpty()) return false
        val gz = gzFile(clean)
        val meta = metaFile(clean)
        val deletedGz = !gz.exists() || gz.delete()
        val deletedMeta = !meta.exists() || meta.delete()
        return deletedGz && deletedMeta
    }

    private fun loadOrRecoverSummary(logId: String, gz: File): BikeLogSummary? {
        val meta = metaFile(logId)
        val cached = if (meta.isFile) {
            runCatching {
                BikeLogCodec.decodeSummary(meta.readText(StandardCharsets.UTF_8), gz.length())
            }.getOrNull()
        } else {
            null
        }
        return cached ?: recoverSummary(gz, meta)
    }

    private fun recoverSummary(gz: File, meta: File): BikeLogSummary? {
        var header: BikeLogHeader? = null
        var total = 0
        var accepted = 0
        var rejected = 0
        var dropped = 0
        var lastWallMs = 0L
        var lastOffsetUs = 0L
        var complete = false

        val ok = BikeLogReader.stream(
            gzFile = gz,
            onHeader = { header = it },
            onRecord = { record ->
                if (record.wallMs > lastWallMs) lastWallMs = record.wallMs
                if (record.tUs > lastOffsetUs) lastOffsetUs = record.tUs
                when (record) {
                    is BikePacketRecord -> {
                        total++
                        if (record.status == BikePacketStatus.ACCEPTED) accepted++ else rejected++
                    }
                    is BikeGapRecord -> dropped += record.dropped
                    is BikeEndRecord -> complete = true
                    is BikeStageRecord -> Unit
                }
            },
        )
        val h = header
        if (!ok || h == null) return null
        val fallbackEndMs = h.wallStartMs + (lastOffsetUs / MICROS_PER_MILLI)
        val endedMs = maxOf(h.wallStartMs, lastWallMs, fallbackEndMs)
        val summary = BikeLogSummary(
            logId = h.logId,
            address = h.address,
            vehicle = h.vehicle,
            vehicleDisplayName = h.vehicleDisplayName,
            catalogId = h.catalogId,
            startedAtMs = h.wallStartMs,
            endedAtMs = endedMs,
            durationMs = (endedMs - h.wallStartMs).coerceAtLeast(0L),
            totalPackets = total,
            acceptedPackets = accepted,
            rejectedPackets = rejected,
            droppedPackets = dropped,
            compressedBytes = gz.length(),
            complete = complete,
        )
        runCatching { meta.writeText(BikeLogCodec.encodeSummary(summary) + "\n", StandardCharsets.UTF_8) }
        return summary
    }

    companion object {
        const val GZ_SUFFIX = ".jsonl.gz"
        const val META_SUFFIX = ".meta.json"
        private const val MICROS_PER_MILLI = 1_000L
        private const val MAC_TAIL_CHARS = 4

        fun generateLogId(wallStartMs: Long, vehicle: String, address: String): String {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(Date(wallStartMs))
            val vehicleSlug = sanitizeToken(vehicle.lowercase(Locale.ROOT)).ifEmpty { "bike" }
            val addrTail = address.filter { it.isLetterOrDigit() }.lowercase(Locale.ROOT).takeLast(MAC_TAIL_CHARS)
                .ifEmpty { "0000" }
            return "$stamp-$vehicleSlug-$addrTail"
        }

        private fun sanitizeToken(raw: String): String =
            raw.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
    }
}

/**
 * Streaming decompressor for `.jsonl.gz` motorcycle logs.
 *
 * Gracefully stops on a truncated trailing `EOFException` / `ZipException` so a
 * log interrupted by power loss before `GZIPOutputStream.finish()` still yields
 * every flushed record.
 */
internal object BikeLogReader {
    private const val READ_BUF_BYTES = 4096
    private const val LF_BYTE: Byte = '\n'.code.toByte()
    private const val CR_BYTE: Byte = '\r'.code.toByte()

    fun stream(
        gzFile: File,
        onHeader: (BikeLogHeader) -> Unit,
        onRecord: (BikeLogRecord) -> Unit,
    ): Boolean {
        if (!gzFile.isFile || gzFile.length() == 0L) return false
        val dispatcher = LineDispatcher(onHeader, onRecord)
        val lineBuf = ByteArrayOutputStream()
        try {
            GZIPInputStream(BufferedInputStream(FileInputStream(gzFile))).use { gis ->
                val chunk = ByteArray(READ_BUF_BYTES)
                var read = gis.read(chunk)
                while (read >= 0 && !dispatcher.aborted) {
                    consumeChunk(chunk, read, lineBuf, dispatcher::dispatch)
                    read = gis.read(chunk)
                }
            }
        } catch (_: EOFException) {
            // Interrupted mid-session before GZIP trailer was written; keep all flushed records.
        } catch (_: ZipException) {
            // Torn trailing DEFLATE block on power loss; keep all decoded records so far.
        }
        if (lineBuf.size() > 0 && !dispatcher.aborted) {
            dispatcher.dispatch(lineBuf.toByteArray())
        }
        return dispatcher.sawHeader
    }

    private class LineDispatcher(
        private val onHeader: (BikeLogHeader) -> Unit,
        private val onRecord: (BikeLogRecord) -> Unit,
    ) {
        var sawHeader = false
            private set
        var aborted = false
            private set

        fun dispatch(rawBytes: ByteArray) {
            if (aborted || rawBytes.isEmpty()) return
            val line = String(rawBytes, StandardCharsets.UTF_8)
            if (!sawHeader) {
                val header = BikeLogCodec.decodeHeader(line)
                if (header == null) {
                    aborted = true
                } else {
                    sawHeader = true
                    onHeader(header)
                }
            } else {
                BikeLogCodec.decodeRecord(line)?.let(onRecord)
            }
        }
    }

    private inline fun consumeChunk(
        chunk: ByteArray,
        length: Int,
        lineBuf: ByteArrayOutputStream,
        onLine: (ByteArray) -> Unit,
    ) {
        for (i in 0 until length) {
            val b = chunk[i]
            if (b == LF_BYTE) {
                onLine(lineBuf.toByteArray())
                lineBuf.reset()
            } else if (b != CR_BYTE) {
                lineBuf.write(b.toInt())
            }
        }
    }
}
