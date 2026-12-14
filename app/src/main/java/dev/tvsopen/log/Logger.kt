// The logger's implementation, as a class so it can be unit-tested on the JVM.
//
// `object Log` (Log.kt) is the app-facing facade and owns the one production
// instance. Everything here is plain JVM: the clock and the logcat sink are
// injected, the file sink is handed a directory, and export writes to an
// `OutputStream` the caller owns.

package dev.tvsopen.log

import android.util.Log as AndroidLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Ring buffer, rotating file sink, frame pacing and redacted export.
 *
 * **File writes are synchronous on the caller's thread, under [lock].** That is
 * deliberate: a record that has returned from [log] is on disk, so a crash or a
 * force-stop cannot lose it. Do not move the write to a queue or a background
 * thread.
 *
 * @param clock wall clock in epoch milliseconds; stamps records and paces the
 *   UI publish.
 * @param logcat receives every recorded line as (level, full logcat tag,
 *   message). The default forwards to `android.util.Log`, which only exists on
 *   a device — a JVM test must pass its own.
 * @param minLevel records below this level are dropped before any sink.
 */
internal class Logger(
    private val clock: () -> Long = System::currentTimeMillis,
    private val logcat: (level: Level, tag: String, message: String) -> Unit =
        { level, tag, message -> AndroidLog.println(level.androidPriority, tag, message) },
    private val minLevel: Level = Level.DEBUG,
) {

    private val ring = ArrayDeque<LogRecord>(RING_CAPACITY)

    private var lastPublishAt = 0L

    /** Never reset on clear: ids must stay unique across the whole session. */
    private val nextRecordId = java.util.concurrent.atomic.AtomicLong()

    private val frameCounts = HashMap<Int, Int>()

    /**
     * Per data-id pacing state for [frame].
     *
     * Keyed by the frame's data id (byte 1), not by payload: the point is to
     * limit how often *one channel* is written down, no matter how much its
     * contents move.
     */
    private class FrameGate {
        var lastEmitAt = 0L
        var pending = 0
        var lastBytes: ByteArray? = null
    }

    private val frameGates = HashMap<Int, FrameGate>()
    private val lock = Any()

    private val _records = MutableStateFlow<List<LogRecord>>(emptyList())
    val records: StateFlow<List<LogRecord>> = _records.asStateFlow()

    private val _frameCount = MutableStateFlow(0L)
    /** Total frames observed, in + out. Cheap enough to always update. */
    val frameCount: StateFlow<Long> = _frameCount.asStateFlow()

    private var fileDir: File? = null
    private var writer: PrintWriter? = null
    private var fileBytes = 0L

    /**
     * Open the live file for appending.
     *
     * autoFlush: PrintWriter flushes on every println(). Without it the sink
     * only reached disk every few records, and a normal session writes two or
     * three — so force-stopping the app discarded exactly the records you open
     * the log to read. One write() per line is nothing next to a 2 Hz BLE
     * frame, and "the file always matches what happened" is the whole point.
     *
     * UTF-8 is named rather than left to the platform default. On Android the
     * default is UTF-8 anyway, so the bytes on disk are unchanged; naming it
     * keeps the writer, the size count in [log] and the export reader (which
     * decodes UTF-8) in step on any JVM.
     */
    private fun openWriter(dir: File): PrintWriter =
        PrintWriter(
            java.io.BufferedWriter(
                java.io.OutputStreamWriter(
                    java.io.FileOutputStream(File(dir, LIVE_FILE), true),
                    Charsets.UTF_8,
                ),
            ),
            true,
        )

    /** Point the file sink at a directory. Creates it if needed. */
    fun enableFileSink(dir: File) {
        synchronized(lock) {
            // Close a previous sink first: replacing the writer without closing
            // it leaks a file descriptor on every call.
            runCatching { writer?.flush(); writer?.close() }
            writer = null
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                val f = File(dir, LIVE_FILE)
                if (f.exists() && f.length() > FILE_MAX_BYTES) rotate(dir)
                fileDir = dir
                writer = openWriter(dir)
                fileBytes = f.length()
            }.onFailure {
                // WARN, not VERBOSE: below [minLevel] this was dropped before
                // any sink, so a log that never reached disk said nothing.
                w("log", "file sink unavailable: ${it.message}")
            }
        }
    }

    /**
     * Shift the log files down one slot and let the caller start a fresh one.
     *
     * Keeps exactly [FILE_KEEP] files *including* the live one. The obvious
     * `for (i in FILE_KEEP downTo 2)` version quietly produced FILE_KEEP+1 files
     * and never deleted the oldest, because the live file was renamed into slot
     * FILE_KEEP+1 which nothing ever cleaned.
     */
    private fun rotate(dir: File) {
        File(dir, "tvsride.$FILE_KEEP.log").delete()
        for (i in FILE_KEEP - 1 downTo 2) {
            val from = File(dir, "tvsride.$i.log")
            if (from.exists()) from.renameTo(File(dir, "tvsride.${i + 1}.log"))
        }
        File(dir, LIVE_FILE).renameTo(File(dir, "tvsride.2.log"))
    }

    /**
     * Default name for an exported bundle, e.g. `tvsride-20261128-142501.log`.
     * The system picker appends `.txt` to anything saved as text/plain that
     * does not already end in it, so the picker path asks for `txt`.
     */
    fun exportFileName(ext: String = "log"): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
            .format(Date(clock()))
        return "tvsride-$stamp.$ext"
    }

    /** True once there is a log file worth exporting. */
    fun hasLogFile(): Boolean = fileDir?.let { File(it, LIVE_FILE) }?.exists() == true

    /** One file of an export bundle, opened and bounded while [lock] was held. */
    private class ExportSource(val header: String, val stream: InputStream)

    /**
     * Flush, then open every file of the bundle — rotated files oldest first,
     * then the live one. Call under [lock].
     *
     * Opening here rather than during the copy is what lets the copy run
     * without the lock. An open descriptor follows the file, not its name, so
     * a later rotation (rename) or clear (delete) cannot swap or truncate what
     * is read. Rotated files are never written again; the live one is, so it
     * is bounded to its length at this moment, which also stops the copy from
     * ending on half a line.
     *
     * Returns null when there is no log file yet.
     */
    private fun openExportSources(): List<ExportSource>? {
        val dir = fileDir
        val live = dir?.let { File(it, LIVE_FILE) }?.takeIf { it.exists() } ?: return null
        // A buffered writer reports 0 bytes for a log that is actually several
        // hundred lines long, so flush before measuring or copying.
        writer?.let { runCatching { it.flush() } }
        val sources = ArrayList<ExportSource>(FILE_KEEP)
        try {
            (2..FILE_KEEP)
                .map { File(dir, "tvsride.$it.log") }
                .filter { it.exists() }
                .sortedByDescending { it.name }
                .forEach { f ->
                    sources += ExportSource("===== ${f.name} (older) =====\n", FileInputStream(f))
                }
            sources += ExportSource(
                "===== ${live.name} (current) =====\n",
                BoundedInputStream(FileInputStream(live), live.length()),
            )
        } catch (e: Exception) {
            sources.forEach { runCatching { it.stream.close() } }
            throw e
        }
        return sources
    }

    /**
     * Write the redacted bundle (rotated files oldest first, then the current
     * one) to [out]. The caller owns [out] and closes it. Returns false when
     * there is no log file yet or the write fails.
     *
     * The bundle is the log as it stood when this was called. The files are
     * pinned under the lock (see [openExportSources]) and copied outside it,
     * so a slow [out] — a document provider, a cloud folder — does not stall
     * every thread that logs. Records arriving during the copy are simply not
     * in this bundle, exactly as if they had arrived a moment after it.
     */
    fun exportTo(out: OutputStream): Boolean {
        val sources = runCatching { synchronized(lock) { openExportSources() } }
            .getOrNull() ?: return false
        return try {
            runCatching {
                val w = out.bufferedWriter()
                sources.forEach { source ->
                    w.write(source.header)
                    source.stream.bufferedReader().forEachLine { w.write("${redact(it)}\n") }
                }
                w.flush()
                true
            }.getOrDefault(false)
        } finally {
            sources.forEach { runCatching { it.stream.close() } }
        }
    }

    fun clear() {
        synchronized(lock) {
            ring.clear()
            // Payloads seen before the clear must not suppress the first dumps
            // after it, or clearing the log would still open mid-stream.
            frameCounts.clear()
            // The pacing gates must go too: their lastBytes/lastEmitAt belong
            // to the pre-clear stream. Keeping them suppresses the first frames
            // after Clear and prefixes them with a (+N more) from before it.
            frameGates.clear()
            lastPublishAt = 0L
            _records.value = emptyList()
            _frameCount.value = 0L
            // The file is what export reads, so clearing only memory left
            // every pre-clear record in the next export. Truncate the live
            // file and drop the rotated ones, then reopen the sink.
            writer?.let { runCatching { it.flush(); it.close() } }
            writer = null
            fileDir?.let { dir ->
                (1..FILE_KEEP).forEach { i ->
                    val name = if (i == 1) LIVE_FILE else "tvsride.$i.log"
                    runCatching { File(dir, name).delete() }
                }
                runCatching {
                    writer = openWriter(dir)
                    fileBytes = 0
                }
            }
        }
    }

    fun d(tag: String, msg: String) = log(Level.DEBUG, tag, msg, null)
    fun i(tag: String, msg: String) = log(Level.INFO, tag, msg, null)
    fun w(tag: String, msg: String, t: Throwable? = null) = log(Level.WARN, tag, msg, t)
    fun e(tag: String, msg: String, t: Throwable? = null) = log(Level.ERROR, tag, msg, t)

    fun log(level: Level, tag: String, message: String, t: Throwable? = null) {
        if (level < minLevel) return
        val sw = t?.let { StringWriter().also { w -> it.printStackTrace(PrintWriter(w)) }.toString() }
        val record = LogRecord(
            nextRecordId.getAndIncrement(),
            clock(),
            level,
            tag,
            message,
            sw,
        )

        logcat(level, "$TAG/$tag", message)

        synchronized(lock) {
            if (ring.size >= RING_CAPACITY) ring.pollFirst()
            ring.addLast(record)
            // Publish a copy for the UI. Throttled by record count *and* wall
            // clock: the count alone lets a frame burst publish 30 times a
            // second, and the head-of-log rule is kept so a short startup log is
            // never invisible.
            val now = record.atMillis
            if (level >= Level.WARN ||
                ring.size <= PUBLISH_EVERY ||
                now - lastPublishAt >= PUBLISH_MIN_MS
            ) {
                lastPublishAt = now
                _records.value = snapshot()
            }
            writer?.let { w ->
                try {
                    // Format once: this runs for every BLE frame in a burst.
                    val line = record.format()
                    w.println(line)
                    // Bytes, not chars: the limit is a size on disk, and nav
                    // text or a rider name can be two or three bytes a char.
                    fileBytes += utf8Length(line) + 1
                    if (fileBytes > FILE_MAX_BYTES) {
                        w.flush()
                        rotate(fileDir!!)
                        // Close the old writer before replacing it: rotation
                        // used to orphan it, leaking a descriptor per rotation.
                        runCatching { w.close() }
                        writer = openWriter(fileDir!!)
                        fileBytes = 0
                    }
                } catch (e: Exception) {
                    logcat(Level.WARN, TAG, "file write failed: ${e.message}")
                }
            }
        }
    }

    // ---- BLE frames ----

    /**
     * Record one BLE frame.
     *
     * Takes the raw bytes, not a pre-rendered string: the earlier shape took
     * `hex: String` and derived the count as `hex.length / 2`, but a rendered
     * dump is three characters per byte ("XX "), so a 20-byte frame was logged
     * as 29 bytes. Counting the array is exact.
     *
     * **Consecutive identical payloads are collapsed.** The cluster streams
     * `0x10`/`0x11`/`0x16`/`0x18` on a fixed cadence, and a two-minute session
     * produced 501 lines of which ~130 were byte-for-byte repeats of the frame
     * above. A riding session would fill the ring and rotate the log files
     * inside a minute, and each repeat also paid for a hex format and a logcat
     * line.
     *
     * The cadence is not lost: a tally line is emitted every
     * [FRAME_TALLY_EVERY] repeats, timestamped like any other record, so the
     * spacing stays derivable. Only the redundancy goes.
     *
     * **Changing payloads are paced per data id as well.** See
     * [FRAME_MIN_INTERVAL_MS]: a live cluster never repeats a payload, so
     * identical-payload collapsing alone left the full byte stream on screen
     * and in the file.
     */
    fun frame(direction: String, bytes: ByteArray, atMillis: Long = clock()) {
        val logged = maskPiiFrame(bytes)
        // Read-modify-write on a StateFlow: without the lock, concurrent BLE
        // callback threads lose increments and the displayed total undercounts.
        synchronized(lock) {
            _frameCount.value = _frameCount.value + 1
        }
        // contentHashCode compares content, not identity, so this is a genuine
        // payload test; a collision would only merge two already-identical lines.
        val sig = 31 * direction.hashCode() + logged.contentHashCode()
        val id = (bytes.getOrNull(1)?.toInt() ?: -1) and 0xFF

        var seen: Int
        var suppressed = 0
        var emit: Boolean
        synchronized(lock) {
            // **Per payload, not per run.** A first attempt collapsed only
            // *consecutive* repeats, which is nearly useless here: the cluster
            // interleaves 0x18, 0x10, 0x16, 0x11 in rotation, so no two
            // adjacent frames are ever alike and the collapse almost never
            // fired. Counting each distinct payload instead turns 125 copies of
            // one frame into a handful of lines, and still logs every *change*,
            // because a changed payload is a different signature and starts its
            // own count.
            seen = (frameCounts[sig] ?: 0) + 1
            if (frameCounts.size > FRAME_SIG_CAP) frameCounts.clear()
            frameCounts[sig] = seen

            val gate = frameGates.getOrPut(id) { FrameGate() }
            val sameAsLast = gate.lastBytes?.contentEquals(logged) == true
            gate.pending++
            emit = if (sameAsLast) {
                // Already written down: count it instead. The tally below
                // reports it every [FRAME_TALLY_EVERY] occurrences.
                false
            } else {
                // A changed payload is what matters, but writing every one of
                // them is what flooded the log. Pace them. The first frame of a
                // channel is always written, so a test clock starting at zero
                // still sees it.
                gate.lastBytes == null ||
                    atMillis - gate.lastEmitAt >= FRAME_MIN_INTERVAL_MS
            }
            if (emit) {
                suppressed = gate.pending - 1
                gate.pending = 0
                gate.lastEmitAt = atMillis
                gate.lastBytes = logged.copyOf()
            }
        }
        if (!emit) {
            if (seen % FRAME_TALLY_EVERY == 0) {
                log(Level.DEBUG, "BLE", "$direction … unchanged, x$seen")
            }
            return
        }
        val suffix = if (suppressed > 0) " (+$suppressed more)" else ""
        log(Level.DEBUG, "BLE", "$direction ${hex(logged)} (${logged.size} bytes)$suffix")
    }

    /**
     * The tail of the ring, bounded, for the UI.
     *
     * The ring holds [RING_CAPACITY] entries but the screen only ever shows the
     * recent ones, so the published list is capped at [UI_RECORD_CAP].
     *
     * `takeLast` on a copy rather than an indexed walk: `kotlin.collections.
     * ArrayDeque` has no `get(Int)`, and an indexed loop does not compile
     * against it.
     *
     * Call under [lock].
     */
    private fun snapshot(): List<LogRecord> {
        val all = ring.toList()
        if (all.size <= UI_RECORD_CAP) return all
        // Copy the window rather than returning subList's view, which would
        // keep the full 4000-record backing list alive for the sake of 500 rows.
        return ArrayList(all.subList(all.size - UI_RECORD_CAP, all.size))
    }

    /** The whole ring, oldest first. The UI gets the bounded [records] instead. */
    fun ringSnapshot(): List<LogRecord> = synchronized(lock) { ring.toList() }

    /** Reads at most [remaining] bytes of [source], then reports end of stream. */
    private class BoundedInputStream(
        private val source: InputStream,
        private var remaining: Long,
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0) return -1
            val b = source.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = when {
                len == 0 -> 0
                remaining <= 0 -> -1
                else -> source.read(b, off, minOf(len.toLong(), remaining).toInt())
            }
            if (n > 0) remaining -= n
            return n
        }

        override fun close() = source.close()
    }

    companion object {
        private const val TAG = "TVSRide"

        /** First code points that need two and three UTF-8 bytes. */
        private const val UTF8_ONE_BYTE_LIMIT = 0x80
        private const val UTF8_TWO_BYTE_LIMIT = 0x800

        private const val LIVE_FILE = "tvsride.log"

        /** Keep roughly the last few thousand lines in memory for the UI. */
        private const val RING_CAPACITY = 4000

        /** Rotate the file sink once it passes this size. */
        private const val FILE_MAX_BYTES = 2L * 1024 * 1024

        private const val FILE_KEEP = 3

        /**
         * How often the ring is republished to the UI.
         *
         * Emitting on every record would thrash Compose during a frame burst. But a
         * pure modulo is wrong at the start: the first PUBLISH_EVERY-1 records would
         * never be published at all, so a freshly launched app showed "0 records"
         * while logcat plainly had lines. Hence the `ring.size <= PUBLISH_EVERY`
         * term — the head of the log is always current, the tail is sampled.
         *
         * **Time-boxed as well, because a modulo is the wrong clock here.** The
         * record rate is wildly uneven: minutes of nothing, then ~250 frames a
         * minute. Counting every 8 records republished the ring — copying up to
         * [RING_CAPACITY] entries each time — about 31 times a second during a
         * burst. That is the UI freeze. [PUBLISH_MIN_MS] caps it by wall clock
         * however fast frames arrive.
         */
        private const val PUBLISH_EVERY = 8

        /** Floor between two UI publishes, however many records arrive. */
        private const val PUBLISH_MIN_MS = 250L

        /**
         * How much of the ring the UI is handed. The ring itself stays full;
         * the screen never needs four thousand rows to be useful.
         */
        private const val UI_RECORD_CAP = 500

        /** Occurrences between tally lines for an already-counted payload. */
        private const val FRAME_TALLY_EVERY = 200

        /** Ceiling on remembered payloads, so a long ride cannot grow this forever. */
        private const val FRAME_SIG_CAP = 256

        /**
         * Shortest gap between two logged hex dumps of the **same data id**.
         *
         * Collapsing identical payloads is not enough on a live link: the cluster
         * stamps every `0x10` with a moving odometer and every `0x18` with a runtime
         * counter, so no two consecutive frames are byte-identical and nothing ever
         * collapses. A ten-hertz bench feed produced 2337 records in two and a half
         * minutes, which fills the four-thousand-entry ring and rotates the file
         * sink inside ten minutes — losing the start of the ride, which is the part
         * worth keeping.
         *
         * One line per id per second keeps every distinct *change* visible while
         * capping the stream at roughly one line per data id per second. The count
         * of lines this dropped is appended to the next one, so nothing is
         * silently lost.
         */
        private const val FRAME_MIN_INTERVAL_MS = 1000L

        private val MAC_RE = Regex("""\b(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\b""")
        private val HEX_PII_RE = Regex("""\b(OUT|IN)\s+5B\s+(43|4C|4F|50|52|53|61|62|63|65)\b.*""")

        /**
         * The log records nav maneuver text verbatim, caller numbers and the
         * cluster MAC. An unredacted export is a route and a contact list, so
         * strip those before writing a shareable bundle.
         */
        fun redact(line: String): String {
            var out = MAC_RE.replace(line, "[MAC]")
            // Older logs contain raw rider-name / alert hex; scrub them too.
            out = HEX_PII_RE.replace(out) { m ->
                "${m.groupValues[1]} 5B ${m.groupValues[2]} [REDACTED] FF"
            }
            if ("nav from " in out) {
                out = out.substringBefore("nav from ") + "nav from [REDACTED]"
            }
            val marker = when {
                // Voice guidance used to log the full instruction (street
                // names) after this prefix; older files still carry it.
                "announce bucket" in out -> "announce bucket"
                "call from " in out -> "call from "
                "call alert:" in out -> "call alert:"
                "message alert:" in out -> "message alert:"
                // The producer logs the full (optionally body-bearing) message
                // under "message from", and every notification title at DEBUG.
                "message from " in out -> "message from "
                "notification posted " in out -> "notification posted "
                "parked spot saved:" in out -> "parked spot saved:"
                else -> null
            }
            if (marker != null) out = out.substringBefore(marker) + marker + "[REDACTED]"
            return out
        }

        /**
         * Data IDs whose payload is human-readable text: caller info (0x43),
         * plain text rows (0x4C/0x63), navigation text (0x4F/0x50), rider name
         * (0x52), SMS (0x53) and media metadata (0x61/0x62/0x65). Their hex is
         * plain ASCII, so logging the payload would undo every redaction
         * applied to the higher-level log lines.
         */
        private val PII_DATA_IDS: Set<Int> =
            setOf(0x43, 0x4C, 0x4F, 0x50, 0x52, 0x53, 0x61, 0x62, 0x63, 0x65)

        /**
         * Mask a PII-bearing outbound frame's payload for logging.
         *
         * Keeps start byte, data id, frame length and terminator so byte-count
         * and pacing diagnostics stay honest; overwrites only the text region.
         * Non-text frames pass through unchanged.
         */
        fun maskPiiFrame(bytes: ByteArray): ByteArray {
            if (bytes.size < 2) return bytes
            if ((bytes[0].toInt() and 0xFF) != 0x5B) return bytes
            if ((bytes[1].toInt() and 0xFF) !in PII_DATA_IDS) return bytes
            val masked = bytes.copyOf()
            val tag = "[REDACTED]".toByteArray()
            for (i in 2 until minOf(19, masked.size)) {
                masked[i] = tag.getOrNull(i - 2) ?: 0
            }
            return masked
        }

        /**
         * How many bytes [s] occupies once the file writer has encoded it as
         * UTF-8, without allocating the encoded copy: this runs per record.
         * An unpaired surrogate counts 1, because the encoder writes `?`.
         */
        fun utf8Length(s: String): Int {
            var n = 0
            var i = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    c.code < UTF8_ONE_BYTE_LIMIT -> n += 1
                    c.code < UTF8_TWO_BYTE_LIMIT -> n += 2
                    Character.isHighSurrogate(c) &&
                        i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> {
                        n += 4
                        i++
                    }
                    Character.isSurrogate(c) -> n += 1
                    else -> n += 3
                }
                i++
            }
            return n
        }

        private val HEX = "0123456789ABCDEF".toCharArray()

        /** `5B 4A 03 00 …` — uppercase, space separated, two digits per byte. */
        private fun hex(bytes: ByteArray, limit: Int = 64): String {
            val sb = StringBuilder(bytes.size * 3)
            for (i in bytes.indices) {
                if (i >= limit) { sb.append(" …+").append(bytes.size - limit); break }
                if (i > 0) sb.append(' ')
                val b = bytes[i].toInt() and 0xFF
                sb.append(HEX[b ushr 4]).append(HEX[b and 0x0F])
            }
            return sb.toString()
        }
    }
}
