package dev.tvsopen.bikelog

import java.io.BufferedOutputStream
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Non-blocking compressed session recorder writing one motorcycle connection's
 * inbound BLE stream to `<logId>.jsonl.gz`.
 *
 * Uses `GZIPOutputStream(out, syncFlush = true)` and flushes periodically so:
 * 1. Disk space shrinks by ~85-92% compared to plain JSONL/CSV logs.
 * 2. Even an unexpected battery loss or `kill -9` leaves readable DEFLATE sync
 *    blocks on disk up to the most recent flush.
 */
@Suppress("TooManyFunctions") // cohesive non-blocking channel producer, gzip drain loop, and summary builder
class BikeLogRecorder(
    val header: BikeLogHeader,
    private val store: BikeLogStore,
    scope: CoroutineScope,
    capacity: Int = DEFAULT_CAPACITY,
    private val flushEvery: Int = DEFAULT_FLUSH_EVERY,
    private val onProgress: (ActiveBikeLogStatus) -> Unit = {},
) {
    private val gzFile: File = store.gzFile(header.logId)
    private val metaFile: File = store.metaFile(header.logId)
    private val channel = Channel<DrainCommand>(capacity)
    private val lock = Any()

    // Guarded by lock.
    private var stopped = false
    private var pendingDrops = 0
    private var totalDrops = 0

    // Owned exclusively by drain coroutine, published via @Volatile on completion.
    @Volatile private var writtenTotal = 0
    @Volatile private var writtenAccepted = 0
    @Volatile private var writtenRejected = 0
    @Volatile private var finalSummary: BikeLogSummary? = null

    private val job: Job = scope.launch { drain() }

    /** Enqueue one inbound BLE packet without blocking the GATT collector thread. */
    @Suppress("LongParameterList") // internal non-blocking packet enqueue from RideService
    fun onPacket(
        receivedMonoNs: Long,
        wallMs: Long,
        status: BikePacketStatus,
        dataId: Int?,
        bytes: ByteArray,
        dropKind: String? = null,
        dropSummary: String? = null,
        driverFields: Map<String, Long> = emptyMap(),
    ) {
        val tUs = offsetUs(receivedMonoNs)
        enqueueRecord(
            BikePacketRecord(
                tUs = tUs,
                wallMs = wallMs,
                status = status,
                dataId = dataId,
                bytes = bytes,
                dropKind = dropKind,
                dropSummary = dropSummary,
                driverFields = driverFields,
            ),
        )
    }

    /** Enqueue one GATT stage transition during this connection. */
    fun onStage(atMonoNs: Long, wallMs: Long, stage: String, detail: String? = null) {
        enqueueRecord(BikeStageRecord(offsetUs(atMonoNs), wallMs, stage, detail))
    }

    /** Request an immediate `SYNC_FLUSH` of buffered compressed blocks (e.g. before mid-ride export). */
    suspend fun flushNow() {
        val ack = kotlinx.coroutines.CompletableDeferred<Unit>()
        val sent = synchronized(lock) {
            if (stopped) false else channel.trySend(DrainCommand.Flush(ack)).isSuccess
        }
        if (sent) ack.await()
    }

    /** Drain remaining packets, write the closing marker + GZIP trailer + `.meta.json`, and close. */
    suspend fun stop(endMonoNs: Long, endWallMs: Long, reason: String = "disconnected"): BikeLogSummary {
        val trailingDrops = synchronized(lock) {
            if (stopped) -1 else {
                stopped = true
                pendingDrops.also { pendingDrops = 0 }
            }
        }
        if (trailingDrops >= 0) {
            stopEndTUs = offsetUs(endMonoNs)
            stopEndWallMs = endWallMs
            stopReason = reason
            stopTrailingDrops = trailingDrops
            channel.close()
        }
        job.join()
        return finalSummary ?: buildSummary(endWallMs, complete = false)
    }

    @Volatile private var stopEndTUs = 0L
    @Volatile private var stopEndWallMs = header.wallStartMs
    @Volatile private var stopReason = "disconnected"
    @Volatile private var stopTrailingDrops = 0

    private fun offsetUs(monoNs: Long): Long =
        ((monoNs - header.monoStartNs) / NANOS_PER_MICRO).coerceAtLeast(0L)

    private fun enqueueRecord(record: BikeLogRecord) {
        synchronized(lock) {
            if (stopped) return
            if (pendingDrops > 0) {
                val gap = DrainCommand.Record(BikeGapRecord(record.tUs, record.wallMs, pendingDrops))
                if (channel.trySend(gap).isFailure) {
                    if (record is BikePacketRecord) {
                        pendingDrops++
                        totalDrops++
                    }
                    return
                }
                pendingDrops = 0
            }
            if (channel.trySend(DrainCommand.Record(record)).isFailure && record is BikePacketRecord) {
                pendingDrops++
                totalDrops++
            }
        }
    }

    private suspend fun drain() {
        gzFile.parentFile?.mkdirs()
        runCatching {
            GZIPOutputStream(BufferedOutputStream(FileOutputStream(gzFile)), true).use { gzip ->
                BufferedWriter(OutputStreamWriter(gzip, StandardCharsets.UTF_8)).use { writer ->
                    writer.write(BikeLogCodec.encodeHeader(header))
                    writer.newLine()
                    writer.flush()
                    publishStatus()
                    drainLoop(writer)
                    finalizeStream(writer, gzip)
                }
            }
        }
        val endMs = stopEndWallMs.coerceAtLeast(header.wallStartMs)
        val summary = buildSummary(endMs, complete = gzFile.isFile && gzFile.length() > 0L)
        runCatching { metaFile.writeText(BikeLogCodec.encodeSummary(summary) + "\n", StandardCharsets.UTF_8) }
        finalSummary = summary
    }

    private suspend fun drainLoop(writer: BufferedWriter) {
        var unflushed = 0
        var lastFlushNs = System.nanoTime()
        var lastPublishNs = lastFlushNs
        for (cmd in channel) {
            when (cmd) {
                is DrainCommand.Flush -> {
                    writer.flush()
                    unflushed = 0
                    lastFlushNs = System.nanoTime()
                    publishStatus()
                    cmd.ack.complete(Unit)
                }
                is DrainCommand.Record -> {
                    writeDrainRecord(writer, cmd.record)
                    unflushed++
                    val now = System.nanoTime()
                    if (unflushed >= flushEvery || now - lastFlushNs >= FLUSH_INTERVAL_NANOS) {
                        writer.flush()
                        unflushed = 0
                        lastFlushNs = now
                    }
                    if (writtenTotal == 1 || now - lastPublishNs >= PROGRESS_INTERVAL_NANOS) {
                        lastPublishNs = now
                        publishStatus()
                    }
                }
            }
        }
    }

    private fun writeDrainRecord(writer: BufferedWriter, record: BikeLogRecord) {
        if (record is BikePacketRecord) {
            writtenTotal++
            if (record.status == BikePacketStatus.ACCEPTED) writtenAccepted++ else writtenRejected++
        }
        writer.write(BikeLogCodec.encodeRecord(record))
        writer.newLine()
    }

    private fun finalizeStream(writer: BufferedWriter, gzip: GZIPOutputStream) {
        if (stopTrailingDrops > 0) {
            writer.write(BikeLogCodec.encodeRecord(BikeGapRecord(stopEndTUs, stopEndWallMs, stopTrailingDrops)))
            writer.newLine()
        }
        val endRecord = BikeEndRecord(
            tUs = stopEndTUs,
            wallMs = stopEndWallMs,
            reason = stopReason,
            totalPackets = writtenTotal,
            acceptedPackets = writtenAccepted,
            rejectedPackets = writtenRejected,
        )
        writer.write(BikeLogCodec.encodeRecord(endRecord))
        writer.newLine()
        writer.flush()
        gzip.finish()
    }

    private fun publishStatus() {
        onProgress(
            ActiveBikeLogStatus(
                logId = header.logId,
                address = header.address,
                vehicle = header.vehicle,
                vehicleDisplayName = header.vehicleDisplayName,
                startedAtMs = header.wallStartMs,
                totalPackets = writtenTotal,
                acceptedPackets = writtenAccepted,
                rejectedPackets = writtenRejected,
                compressedBytes = if (gzFile.isFile) gzFile.length() else 0L,
            ),
        )
    }

    private fun buildSummary(endedWallMs: Long, complete: Boolean): BikeLogSummary {
        val drops = synchronized(lock) { totalDrops }
        val duration = (endedWallMs - header.wallStartMs).coerceAtLeast(0L)
        return BikeLogSummary(
            logId = header.logId,
            address = header.address,
            vehicle = header.vehicle,
            vehicleDisplayName = header.vehicleDisplayName,
            catalogId = header.catalogId,
            startedAtMs = header.wallStartMs,
            endedAtMs = endedWallMs,
            durationMs = duration,
            totalPackets = writtenTotal,
            acceptedPackets = writtenAccepted,
            rejectedPackets = writtenRejected,
            droppedPackets = drops,
            compressedBytes = if (gzFile.isFile) gzFile.length() else 0L,
            complete = complete,
        )
    }

    private sealed interface DrainCommand {
        data class Record(val record: BikeLogRecord) : DrainCommand
        data class Flush(val ack: kotlinx.coroutines.CompletableDeferred<Unit>) : DrainCommand
    }

    companion object {
        const val DEFAULT_CAPACITY = 4096
        const val DEFAULT_FLUSH_EVERY = 64
        private const val NANOS_PER_MICRO = 1_000L
        private const val FLUSH_INTERVAL_NANOS = 1_000_000_000L
        private const val PROGRESS_INTERVAL_NANOS = 1_000_000_000L
    }
}
