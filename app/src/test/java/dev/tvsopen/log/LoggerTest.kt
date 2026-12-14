// Characterisation tests for the logger: what it writes, where, and how often.
//
// The log is the project's evidence base, so its format and its loss
// behaviour (ring eviction, frame pacing, file rotation) are pinned here as
// literals. A change that alters any of them should have to edit this file.

package dev.tvsopen.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.Calendar
import java.util.GregorianCalendar

class LoggerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /**
     * 2026-01-15 12:34:56.789 **in whatever zone this machine is in**.
     *
     * The production format is `HH:mm:ss.SSS` in the default time zone, and
     * its formatter is cached per thread, so a test can neither assume a zone
     * nor safely swap the default. Building the instant from local wall-clock
     * fields instead makes the rendered text the same literal everywhere. No
     * zone has a DST transition at midday in mid-January.
     */
    private val t0: Long =
        GregorianCalendar(2026, Calendar.JANUARY, 15, 12, 34, 56).timeInMillis + 789

    private var now = t0
    private val logcat = ArrayList<Triple<Level, String, String>>()

    private fun logger() = Logger(
        clock = { now },
        logcat = { level, tag, message -> logcat += Triple(level, tag, message) },
    )

    private fun Logger.withSink(dir: File = tmp.newFolder("logs")): File {
        enableFileSink(dir)
        return dir
    }

    private fun File.live() = File(this, "tvsride.log")

    private fun export(log: Logger): String {
        val out = ByteArrayOutputStream()
        assertTrue(log.exportTo(out))
        return out.toString("UTF-8")
    }

    // ---- records ----

    @Test
    fun `a record goes to logcat, the ring and the file in one fixed format`() {
        val log = logger()
        val dir = log.withSink()

        log.i("GATT", "connected")

        assertEquals(listOf(Triple(Level.INFO, "TVSRide/GATT", "connected")), logcat)
        assertEquals("12:34:56.789 I/GATT: connected\n", dir.live().readText())
        val record = log.ringSnapshot().single()
        assertEquals(LogRecord(0, t0, Level.INFO, "GATT", "connected", null), record)
        assertEquals("12:34:56.789 I/GATT: connected", record.format())
        assertEquals("I/GATT: connected", record.format(withTime = false))
    }

    @Test
    fun `each level has its own letter`() {
        val log = logger()
        val dir = log.withSink()

        log.d("t", "debug")
        log.i("t", "info")
        log.w("t", "warn")
        log.e("t", "error")

        assertEquals(
            "12:34:56.789 D/t: debug\n" +
                "12:34:56.789 I/t: info\n" +
                "12:34:56.789 W/t: warn\n" +
                "12:34:56.789 E/t: error\n",
            dir.live().readText(),
        )
        assertEquals(
            listOf(Level.DEBUG, Level.INFO, Level.WARN, Level.ERROR),
            logcat.map { it.first },
        )
    }

    @Test
    fun `a throwable is appended to the file line as a stack trace but not sent to logcat`() {
        val log = logger()
        val dir = log.withSink()

        log.e("GATT", "write failed", IllegalStateException("bad state"))

        val text = dir.live().readText()
        assertTrue(
            text,
            text.startsWith(
                "12:34:56.789 E/GATT: write failed\n" +
                    "java.lang.IllegalStateException: bad state\n\tat ",
            ),
        )
        assertEquals(listOf(Triple(Level.ERROR, "TVSRide/GATT", "write failed")), logcat)
    }

    @Test
    fun `records below the minimum level reach no sink`() {
        val log = logger()
        val dir = log.withSink()

        log.log(Level.VERBOSE, "t", "noise")

        assertEquals(emptyList<LogRecord>(), log.ringSnapshot())
        assertEquals(emptyList<Triple<Level, String, String>>(), logcat)
        assertEquals("", dir.live().readText())
    }

    @Test
    fun `the ring keeps the newest 4000 records and evicts from the oldest end`() {
        val log = logger()

        for (i in 0..4000) log.i("t", "m$i")

        val ring = log.ringSnapshot()
        assertEquals(4000, ring.size)
        assertEquals("m1", ring.first().message)
        assertEquals("m4000", ring.last().message)
        assertEquals((1L..4000L).toList(), ring.map { it.id })
    }

    // ---- UI flow ----

    @Test
    fun `the first record is published to the UI flow immediately`() {
        val log = logger()

        log.i("t", "first")

        assertEquals(listOf("first"), log.records.value.map { it.message })
    }

    @Test
    fun `the head always publishes, then publishing is limited to once per 250 ms`() {
        val log = logger()

        for (i in 1..8) {
            log.i("t", "m$i")
            assertEquals(i, log.records.value.size)
        }
        log.i("t", "m9")
        assertEquals(8, log.records.value.size)

        now = t0 + 249
        log.i("t", "m10")
        assertEquals(8, log.records.value.size)

        now = t0 + 250
        log.i("t", "m11")
        assertEquals(11, log.records.value.size)

        log.i("t", "m12")
        assertEquals(11, log.records.value.size)
    }

    @Test
    fun `a warning or error publishes at once whatever the throttle says`() {
        val log = logger()
        for (i in 1..9) log.i("t", "m$i")
        assertEquals(8, log.records.value.size)

        log.w("t", "warn")
        assertEquals(10, log.records.value.size)

        log.i("t", "quiet")
        log.e("t", "error")
        assertEquals(12, log.records.value.size)
    }

    @Test
    fun `the UI flow is handed only the newest 500 records`() {
        val log = logger()

        for (i in 1..600) log.i("t", "m$i")
        log.w("t", "last")

        val shown = log.records.value
        assertEquals(500, shown.size)
        assertEquals("m102", shown.first().message)
        assertEquals("last", shown.last().message)
        assertEquals(601, log.ringSnapshot().size)
    }

    // ---- frames ----

    private fun frame(id: Int, value: Int) = byteArrayOf(0x5A, id.toByte(), value.toByte())

    private fun Logger.messages() = ringSnapshot().map { it.message }

    @Test
    fun `a frame is dumped as uppercase hex with its byte count at DEBUG under BLE`() {
        val log = logger()
        val dir = log.withSink()

        log.frame("IN ", byteArrayOf(0x5A, 0x10, 0x0A, 0xFF.toByte()), t0)

        assertEquals("12:34:56.789 D/BLE: IN  5A 10 0A FF (4 bytes)\n", dir.live().readText())
        assertEquals(1L, log.frameCount.value)
    }

    @Test
    fun `changing frames of one data id within a second give one dump, then the suppressed count`() {
        val log = logger()

        for (i in 0..4) log.frame("IN ", frame(0x10, i), t0 + i * 100)
        assertEquals(listOf("IN  5A 10 00 (3 bytes)"), log.messages())

        log.frame("IN ", frame(0x10, 5), t0 + 999)
        assertEquals(listOf("IN  5A 10 00 (3 bytes)"), log.messages())

        log.frame("IN ", frame(0x10, 6), t0 + 1000)
        assertEquals(
            listOf("IN  5A 10 00 (3 bytes)", "IN  5A 10 06 (3 bytes) (+5 more)"),
            log.messages(),
        )
        assertEquals(7L, log.frameCount.value)
    }

    @Test
    fun `each data id is paced on its own`() {
        val log = logger()

        log.frame("IN ", frame(0x10, 1), t0)
        log.frame("IN ", frame(0x18, 1), t0)
        log.frame("IN ", frame(0x10, 2), t0 + 500)
        log.frame("IN ", frame(0x18, 2), t0 + 500)
        log.frame("IN ", frame(0x18, 3), t0 + 1000)
        log.frame("IN ", frame(0x10, 3), t0 + 1200)

        assertEquals(
            listOf(
                "IN  5A 10 01 (3 bytes)",
                "IN  5A 18 01 (3 bytes)",
                "IN  5A 18 03 (3 bytes) (+1 more)",
                "IN  5A 10 03 (3 bytes) (+1 more)",
            ),
            log.messages(),
        )
    }

    @Test
    fun `an unchanged payload is dumped once and tallied every 200 occurrences`() {
        val log = logger()

        for (i in 0 until 400) log.frame("IN ", frame(0x18, 1), t0 + i * 2000L)

        assertEquals(
            listOf(
                "IN  5A 18 01 (3 bytes)",
                "IN  … unchanged, x200",
                "IN  … unchanged, x400",
            ),
            log.messages(),
        )
        assertEquals(400L, log.frameCount.value)
    }

    @Test
    fun `a text-bearing outbound frame is logged with its payload masked`() {
        val log = logger()
        val riderName = ByteArray(20) { 'A'.code.toByte() }
        riderName[0] = 0x5B
        riderName[1] = 0x52
        riderName[19] = 0xFF.toByte()

        log.frame("OUT", riderName, t0)

        assertEquals(
            listOf(
                "OUT 5B 52 5B 52 45 44 41 43 54 45 44 5D 00 00 00 00 00 00 00 FF (20 bytes)",
            ),
            log.messages(),
        )
    }

    // ---- file sink ----

    @Test
    fun `without a file sink nothing is written and there is nothing to export`() {
        val log = logger()

        log.i("t", "memory only")

        assertFalse(log.hasLogFile())
        assertFalse(log.exportTo(ByteArrayOutputStream()))
        assertEquals(listOf("memory only"), log.messages())
    }

    @Test
    fun `enabling the sink creates the directory and appends to an existing file`() {
        val dir = File(tmp.root, "a/b/logs")
        dir.mkdirs()
        dir.live().writeText("earlier session\n")
        val log = logger()

        log.withSink(dir)
        assertTrue(log.hasLogFile())
        log.i("t", "this session")

        assertEquals("earlier session\n12:34:56.789 I/t: this session\n", dir.live().readText())

        val fresh = File(tmp.root, "x/y/logs")
        logger().withSink(fresh)
        assertEquals(0L, fresh.live().length())
    }

    @Test
    fun `every line is on disk as soon as the call returns`() {
        val log = logger()
        val dir = log.withSink()

        log.i("t", "one")
        assertEquals("12:34:56.789 I/t: one\n", dir.live().readText())
        now = t0 + 1
        log.i("t", "two")
        assertEquals("12:34:56.789 I/t: one\n12:34:56.790 I/t: two\n", dir.live().readText())
    }

    /** "12:34:56.789 I/t: " is 18 characters, so this makes a 1024-byte line. */
    private fun kilobyteLine(n: Int) = "%06d".format(n) + "x".repeat(999)

    @Test
    fun `the live file rotates once it passes 2 MB and three files are kept`() {
        val log = logger()
        val dir = log.withSink()
        val names = { dir.list()!!.sorted() }
        val firstLine = { f: String -> File(dir, f).useLines { it.first() }.substring(18, 24) }
        var n = 0

        // 2048 lines of 1024 bytes are exactly 2 MB: not *past* the limit yet.
        repeat(2048) { log.i("t", kilobyteLine(n++)) }
        assertEquals(listOf("tvsride.log"), names())
        assertEquals(2L * 1024 * 1024, dir.live().length())

        // The line that crosses the limit goes into the file being rotated out.
        log.i("t", kilobyteLine(n++))
        assertEquals(listOf("tvsride.2.log", "tvsride.log"), names())
        assertEquals(2049L * 1024, File(dir, "tvsride.2.log").length())
        assertEquals(0L, dir.live().length())

        repeat(2049) { log.i("t", kilobyteLine(n++)) }
        assertEquals(listOf("tvsride.2.log", "tvsride.3.log", "tvsride.log"), names())
        assertEquals("000000", firstLine("tvsride.3.log"))
        assertEquals("002049", firstLine("tvsride.2.log"))

        // A third rotation drops the oldest file rather than growing a fourth.
        repeat(2049) { log.i("t", kilobyteLine(n++)) }
        log.i("t", kilobyteLine(n++))
        assertEquals(listOf("tvsride.2.log", "tvsride.3.log", "tvsride.log"), names())
        assertEquals("002049", firstLine("tvsride.3.log"))
        assertEquals("004098", firstLine("tvsride.2.log"))
        assertEquals("006147", firstLine("tvsride.log"))
        assertEquals(1024L, dir.live().length())
    }

    @Test
    fun `an oversized file left by an earlier session is rotated when the sink is enabled`() {
        val dir = tmp.newFolder("logs")
        dir.live().writeText("y".repeat(2 * 1024 * 1024 + 1))
        val log = logger()

        log.withSink(dir)
        log.i("t", "fresh")

        assertEquals(2L * 1024 * 1024 + 1, File(dir, "tvsride.2.log").length())
        assertEquals("12:34:56.789 I/t: fresh\n", dir.live().readText())
    }

    @Test
    fun `rotation counts bytes on disk, not characters`() {
        val log = logger()
        val dir = log.withSink()

        // 1.1 million two-byte characters: under 2 MB as chars, over it as UTF-8.
        log.i("t", "é".repeat(1_100_000))

        assertEquals(2_200_019L, File(dir, "tvsride.2.log").length())
        assertEquals(0L, dir.live().length())
    }

    @Test
    fun `the UTF-8 length matches the encoder for every width of character`() {
        val samples = listOf(
            "",
            "plain ascii",
            "é ñ ü",
            "तुरंत बाएँ मुड़ें",
            "emoji 🛵 pair",
            "lone high \uD83D end",
            "lone low \uDEF5 end",
            "trailing high \uD83D",
        )
        for (s in samples) {
            assertEquals(s, s.toByteArray(Charsets.UTF_8).size, Logger.utf8Length(s))
        }
    }

    @Test
    fun `a file sink that cannot be opened is reported as a warning`() {
        val log = logger()
        val notADirectory = tmp.newFile("occupied")

        log.enableFileSink(File(notADirectory, "logs"))

        val record = log.ringSnapshot().single()
        assertEquals(Level.WARN, record.level)
        assertEquals("log", record.tag)
        assertTrue(record.message, record.message.startsWith("file sink unavailable: "))
        assertEquals(listOf(Triple(Level.WARN, "TVSRide/log", record.message)), logcat)
        assertEquals(listOf(record), log.records.value)

        // And the logger keeps working in memory.
        log.i("t", "still logging")
        assertEquals(2, log.ringSnapshot().size)
    }

    // ---- clear ----

    @Test
    fun `clear empties the ring, the flows and every file, and logging carries on`() {
        val log = logger()
        val dir = tmp.newFolder("logs")
        File(dir, "tvsride.2.log").writeText("older\n")
        File(dir, "tvsride.3.log").writeText("oldest\n")
        log.withSink(dir)
        log.i("t", "before")
        log.frame("IN ", frame(0x10, 1), t0)
        log.frame("IN ", frame(0x10, 2), t0 + 10)

        log.clear()

        assertEquals(emptyList<LogRecord>(), log.ringSnapshot())
        assertEquals(emptyList<LogRecord>(), log.records.value)
        assertEquals(0L, log.frameCount.value)
        assertEquals(listOf("tvsride.log"), dir.list()!!.sorted())
        assertEquals(0L, dir.live().length())

        // Pacing state is gone too: no stale suppression, no stale (+N more).
        log.frame("IN ", frame(0x10, 3), t0 + 20)
        assertEquals("12:34:56.789 D/BLE: IN  5A 10 03 (3 bytes)\n", dir.live().readText())
        assertEquals(1L, log.frameCount.value)
        // Ids are never reused, so list keys in the UI stay unique.
        assertEquals(listOf(2L), log.records.value.map { it.id })
    }

    // ---- export ----

    @Test
    fun `export is redacted and ordered oldest file first`() {
        val log = logger()
        val dir = tmp.newFolder("logs")
        File(dir, "tvsride.3.log").writeText(
            "09:00:00.000 I/Nav: nav from Maps: Turn left on Example Road\n",
        )
        File(dir, "tvsride.2.log").writeText(
            "10:00:00.000 D/BLE: OUT 5B 43 45 78 61 6D 00 FF (20 bytes)\n" +
                "10:00:00.001 I/Call: call from 9000000000\n",
        )
        log.withSink(dir)
        log.i("GATT", "connected to AA:BB:CC:DD:EE:FF")
        log.i("Ride", "odometer 1234.5 km")

        assertEquals(
            "===== tvsride.3.log (older) =====\n" +
                "09:00:00.000 I/Nav: nav from [REDACTED]\n" +
                "===== tvsride.2.log (older) =====\n" +
                "10:00:00.000 D/BLE: OUT 5B 43 [REDACTED] FF\n" +
                "10:00:00.001 I/Call: call from [REDACTED]\n" +
                "===== tvsride.log (current) =====\n" +
                "12:34:56.789 I/GATT: connected to [MAC]\n" +
                "12:34:56.789 I/Ride: odometer 1234.5 km\n",
            export(log),
        )
        // The file itself is left unredacted and untouched.
        assertEquals(
            "12:34:56.789 I/GATT: connected to AA:BB:CC:DD:EE:FF\n" +
                "12:34:56.789 I/Ride: odometer 1234.5 km\n",
            dir.live().readText(),
        )
    }

    @Test
    fun `export with only the live file has just the current section`() {
        val log = logger()
        log.withSink()
        log.i("t", "only")

        assertEquals(
            "===== tvsride.log (current) =====\n12:34:56.789 I/t: only\n",
            export(log),
        )
    }

    @Test
    fun `export reports failure when the destination cannot be written`() {
        val log = logger()
        log.withSink()
        log.i("t", "line")
        val broken = object : OutputStream() {
            override fun write(b: Int) = throw java.io.IOException("disk full")
        }

        assertFalse(log.exportTo(broken))
    }

    @Test
    fun `logging and rotation during a slow export neither block nor alter the bundle`() {
        val log = logger()
        val dir = tmp.newFolder("logs")
        // Large enough that the destination sees its first write while the
        // oldest file is still being copied.
        val oldest = (0 until 5000).joinToString("") { "oldest line %04d\n".format(it) }
        File(dir, "tvsride.3.log").writeText(oldest)
        File(dir, "tvsride.2.log").writeText("older line\n")
        log.withSink(dir)
        log.i("t", "current line")

        var interfered = false
        var loggingBlocked = false
        val sink = ByteArrayOutputStream()
        val slow = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (!interfered) {
                    interfered = true
                    // Another thread logs one line big enough to force a
                    // rotation while this export is mid-copy.
                    val other = Thread { log.i("t", "z".repeat(2 * 1024 * 1024)) }
                    other.start()
                    other.join(20_000)
                    loggingBlocked = other.isAlive
                }
                sink.write(b, off, len)
            }
        }

        assertTrue(log.exportTo(slow))

        assertTrue("the destination was never written mid-copy", interfered)
        assertFalse("export held the logger lock across the copy", loggingBlocked)
        // The rotation really happened underneath the export...
        assertEquals("older line\n", File(dir, "tvsride.3.log").readText())
        assertEquals(0L, dir.live().length())
        // ...and the bundle is still the log as it stood when export began.
        assertEquals(
            "===== tvsride.3.log (older) =====\n" +
                oldest +
                "===== tvsride.2.log (older) =====\n" +
                "older line\n" +
                "===== tvsride.log (current) =====\n" +
                "12:34:56.789 I/t: current line\n",
            sink.toString("UTF-8"),
        )
    }

    @Test
    fun `the export file name carries the clock's local date and time`() {
        val log = logger()

        assertEquals("tvsride-20260115-123456.log", log.exportFileName())
        assertEquals("tvsride-20260115-123456.txt", log.exportFileName("txt"))
    }
}
