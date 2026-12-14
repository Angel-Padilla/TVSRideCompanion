// Logging for a reverse-engineering tool.
//
// Normal apps log little. This one exists to answer "what did the cluster
// actually send?", so the requirements are different:
//
//   * **Frames are first-class.** Every BLE frame in and out is captured with a
//     timestamp, direction and hex dump. That record is the evidence base for
//     every protocol fix.
//   * **Nothing is lost.** A bounded in-memory ring backs the live UI; an
//     optional rotating file sink survives a crash.
//   * **Cheap.** Logging must never be the reason a GATT write is late.
//     Hex formatting happens once, into a pre-rendered string.

package dev.tvsopen.log

import android.util.Log as AndroidLog
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Level(val short: Char, val androidPriority: Int) {
    VERBOSE('V', AndroidLog.VERBOSE),
    DEBUG('D', AndroidLog.DEBUG),
    INFO('I', AndroidLog.INFO),
    WARN('W', AndroidLog.WARN),
    ERROR('E', AndroidLog.ERROR),
}

/** One captured record. */
data class LogRecord(
    /**
     * Monotonic id, used as the LazyColumn key. Several records can share a
     * millisecond and a message (a burst of identical frames, a clear followed
     * by immediate output), so timestamp+text is not a unique key. Without a
     * stable key Compose rebinds rows when the head of the capped list falls
     * off, which shows up as scroll jumps while capture is running.
     */
    val id: Long,
    val atMillis: Long,
    val level: Level,
    val tag: String,
    val message: String,
    val throwable: String? = null,
) {
    fun format(withTime: Boolean = true): String {
        // SimpleDateFormat is not thread-safe and BLE frames arrive from
        // several threads, hence the ThreadLocal. get() is declared T? even
        // though initialValue() is non-null, so the assertion is what the
        // compiler needs; it can only fail if initialValue() itself throws.
        val fmt = requireNotNull(TIME.get()) { "log time formatter unavailable" }
        val t = if (withTime) "${fmt.format(Date(atMillis))} " else ""
        val x = if (throwable != null) "\n$throwable" else ""
        return "$t${level.short}/$tag: $message$x"
    }

    companion object {
        private val TIME = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue() = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
        }
    }
}

/**
 * Singleton logger: the app-facing facade over one [Logger].
 *
 * Deliberately a singleton with no DI: the BLE callbacks that need it are
 * constructed by the framework, and threading an instance through every GATT
 * callback adds ceremony for no benefit. The behaviour lives in [Logger],
 * which takes its clock and logcat sink as parameters and is what the unit
 * tests exercise; nothing here does more than forward.
 */
object Log {

    private val logger = Logger()

    val records: StateFlow<List<LogRecord>> get() = logger.records

    /** Total frames observed, in + out. */
    val frameCount: StateFlow<Long> get() = logger.frameCount

    /** Point the file sink at a directory. Creates it if needed. */
    fun enableFileSink(dir: File) = logger.enableFileSink(dir)

    /** See [Logger.redact]. */
    internal fun redact(line: String): String = Logger.redact(line)

    /** See [Logger.maskPiiFrame]. */
    internal fun maskPiiFrame(bytes: ByteArray): ByteArray = Logger.maskPiiFrame(bytes)

    /** Default name for an exported bundle, e.g. `tvsride-20261128-142501.log`. */
    fun exportFileName(ext: String = "log"): String = logger.exportFileName(ext)

    /** True once there is a log file worth exporting. */
    fun hasLogFile(): Boolean = logger.hasLogFile()

    /**
     * Write the redacted bundle (rotated files oldest first, then the current
     * one) to [out]. The caller owns [out] and closes it. Returns false when
     * there is no log file yet or the write fails.
     */
    fun exportTo(out: OutputStream): Boolean = logger.exportTo(out)

    fun clear() = logger.clear()

    fun d(tag: String, msg: String) = logger.d(tag, msg)
    fun i(tag: String, msg: String) = logger.i(tag, msg)
    fun w(tag: String, msg: String, t: Throwable? = null) = logger.w(tag, msg, t)
    fun e(tag: String, msg: String, t: Throwable? = null) = logger.e(tag, msg, t)

    /** Record one BLE frame. See [Logger.frame] for collapsing and pacing. */
    fun frame(direction: String, bytes: ByteArray, atMillis: Long = System.currentTimeMillis()) =
        logger.frame(direction, bytes, atMillis)
}
