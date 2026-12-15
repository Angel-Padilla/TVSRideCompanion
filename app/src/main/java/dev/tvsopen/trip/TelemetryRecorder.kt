package dev.tvsopen.trip

import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Receives accepted inbound telemetry frames and link edges, each stamped with
 * `SystemClock.elapsedRealtimeNanos()` at receipt. Called from the ride
 * service's collectors, so an implementation must return quickly.
 */
interface TelemetrySink {
    fun onFrame(receivedNanos: Long, frame: ByteArray)
    fun onLink(atNanos: Long, connected: Boolean)
}

/**
 * Hook from the BLE receive path to the trip recording, when one is running.
 * With nothing attached each call is a single volatile read.
 */
object TelemetryTap {
    private val sink = AtomicReference<TelemetrySink?>(null)

    /** Attach [target]; false when another recording already holds the tap. */
    fun attach(target: TelemetrySink): Boolean = sink.compareAndSet(null, target)

    fun detach(target: TelemetrySink) {
        sink.compareAndSet(target, null)
    }

    fun onFrame(receivedNanos: Long, frame: ByteArray) {
        sink.get()?.onFrame(receivedNanos, frame)
    }

    fun onLink(atNanos: Long, connected: Boolean) {
        sink.get()?.onLink(atNanos, connected)
    }
}

/** What a stopped recording wrote. */
data class RecordingSummary(
    val framesWritten: Int,
    /** Frames lost to a full buffer; each loss is also a [GapRecord] in the journal. */
    val framesDropped: Int,
    val endUs: Long,
    /** Set when the journal could not be written, e.g. on low storage. */
    val error: IOException?,
)

/**
 * Writes one trip's telemetry journal off the BLE path.
 *
 * Producers enqueue into a bounded buffer and never block; a single coroutine
 * on [scope] drains it into [writer], flushing every [flushEvery] records or
 * [FLUSH_INTERVAL_NANOS], so an interruption loses at most the unflushed tail.
 * When the buffer is full the frame is counted and the next record that fits is
 * preceded by a [GapRecord] carrying the count.
 */
class TelemetryRecorder(
    private val writer: TelemetryJournalWriter,
    scope: CoroutineScope,
    connectedAtStart: Boolean,
    capacity: Int = DEFAULT_CAPACITY,
    private val flushEvery: Int = DEFAULT_FLUSH_EVERY,
    private val clockNanos: () -> Long = System::nanoTime,
) : TelemetrySink {
    private val monoStartNs = writer.header.monoStartNs
    private val channel = Channel<JournalRecord>(capacity)
    private val lock = Any()

    // Guarded by lock.
    private var pendingDrops = 0
    private var totalDrops = 0
    private var stopped = false

    // Written before the channel closes, read by the writer after its loop ends.
    @Volatile private var endUs = 0L

    @Volatile private var finalDrops = 0

    @Volatile private var framesWritten = 0

    @Volatile private var error: IOException? = null

    private val job: Job = scope.launch { drain() }

    init {
        offer(LinkRecord(0, connectedAtStart))
    }

    override fun onFrame(receivedNanos: Long, frame: ByteArray) {
        offsetUs(receivedNanos)?.let { offer(FrameRecord(it, frame)) }
    }

    override fun onLink(atNanos: Long, connected: Boolean) {
        offsetUs(atNanos)?.let { offer(LinkRecord(it, connected)) }
    }

    /** Stop accepting records, write what is buffered and the end marker, and close. */
    suspend fun stop(endNanos: Long): RecordingSummary {
        val drops = synchronized(lock) {
            stopped = true
            pendingDrops.also { pendingDrops = 0 }
        }
        val end = offsetUs(endNanos) ?: 0L
        endUs = end
        finalDrops = drops
        channel.close()
        job.join()
        return RecordingSummary(framesWritten, synchronized(lock) { totalDrops }, end, error)
    }

    /** Microseconds since journal start, or null for a stamp from before it. */
    private fun offsetUs(nanos: Long): Long? =
        (nanos - monoStartNs).takeIf { it >= 0 }?.div(NANOS_PER_MICRO)

    private fun offer(record: JournalRecord) = synchronized(lock) {
        if (stopped) return@synchronized
        val gapSent = pendingDrops == 0 || channel.trySend(GapRecord(record.tUs, pendingDrops)).isSuccess
        if (gapSent) pendingDrops = 0
        if (!gapSent || channel.trySend(record).isFailure) {
            pendingDrops++
            totalDrops++
        }
    }

    private suspend fun drain() {
        var sinceFlush = 0
        var lastFlush = clockNanos()
        try {
            for (record in channel) {
                writer.append(record)
                if (record is FrameRecord) framesWritten++
                val now = clockNanos()
                if (++sinceFlush >= flushEvery || now - lastFlush >= FLUSH_INTERVAL_NANOS) {
                    writer.flush()
                    sinceFlush = 0
                    lastFlush = now
                }
            }
            if (finalDrops > 0) writer.append(GapRecord(endUs, finalDrops))
            writer.finish(endUs)
        } catch (e: IOException) {
            error = e
            channel.cancel()
            runCatching { writer.close() }
        }
    }

    companion object {
        /** About four minutes of U368 traffic at four frames a second. */
        const val DEFAULT_CAPACITY = 1024
        const val DEFAULT_FLUSH_EVERY = 32
        const val FLUSH_INTERVAL_NANOS = 1_000_000_000L
        private const val NANOS_PER_MICRO = 1_000L
    }
}
