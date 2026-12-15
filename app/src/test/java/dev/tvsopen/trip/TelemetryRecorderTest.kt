package dev.tvsopen.trip

import java.io.IOException
import java.io.StringReader
import java.io.StringWriter
import java.io.Writer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryRecorderTest {
    private val startNs = 10_000_000_000L
    private val header = JournalHeader("ronin_u368", "ronin_u368", 1, monoStartNs = startNs, wallStartMs = 42L)
    private val frame = U368Fixture.tripsAndRange

    private val executor = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(executor.asCoroutineDispatcher())

    @After
    fun tearDown() {
        executor.shutdownNow()
    }

    /** Holds the writer thread until [release], so the buffer can be filled deterministically. */
    private fun blockWriterThread(): CountDownLatch {
        val gate = CountDownLatch(1)
        executor.execute { gate.await(5, TimeUnit.SECONDS) }
        return gate
    }

    private fun records(out: StringWriter) =
        requireNotNull(TelemetryJournalReader.read(StringReader(out.toString())))

    @Test
    fun `frames and link edges are written at monotonic offsets from journal start`() = runBlocking<Unit> {
        val out = StringWriter()
        val recorder = TelemetryRecorder(TelemetryJournalWriter(out, header), scope, connectedAtStart = false)

        recorder.onFrame(startNs - 1, frame) // before the journal began: ignored
        recorder.onLink(startNs + 250_000_000L, connected = true)
        recorder.onFrame(startNs + 508_999_000L, frame)
        recorder.onFrame(startNs + 509_000_999L, frame) // sub-microsecond part truncated
        recorder.onLink(startNs + 900_000_000L, connected = false)
        val summary = recorder.stop(startNs + 1_000_000_000L)

        val journal = records(out)
        assertEquals(header, journal.header)
        assertEquals(
            listOf(
                LinkRecord(0, false),
                LinkRecord(250_000, true),
                FrameRecord(508_999, frame),
                FrameRecord(509_000, frame),
                LinkRecord(900_000, false),
                EndRecord(1_000_000),
            ),
            journal.records,
        )
        assertTrue(journal.complete)
        assertEquals(
            RecordingSummary(
                framesWritten = 2,
                framesDropped = 0,
                endUs = 1_000_000,
                error = null,
                familyCounts = mapOf(0x19 to 2),
            ),
            summary,
        )
    }

    @Test
    fun `recorder tracks per-family counts live and in final summary`() = runBlocking<Unit> {
        val out = StringWriter()
        val recorder = TelemetryRecorder(TelemetryJournalWriter(out, header), scope, connectedAtStart = true)
        recorder.onFrame(startNs + 100_000_000L, U368Fixture.engine)
        recorder.onFrame(startNs + 350_000_000L, U368Fixture.engine)
        recorder.onFrame(startNs + 600_000_000L, U368Fixture.speed)
        assertEquals(mapOf(0x18 to 2, 0x10 to 1), recorder.liveFamilyCounts)
        val summary = recorder.stop(startNs + 1_000_000_000L)
        assertEquals(mapOf(0x18 to 2, 0x10 to 1), summary.familyCounts)
    }

    @Test
    fun `records after stop are ignored`() = runBlocking<Unit> {
        val out = StringWriter()
        val recorder = TelemetryRecorder(TelemetryJournalWriter(out, header), scope, connectedAtStart = true)
        recorder.stop(startNs + 1_000L)
        recorder.onFrame(startNs + 2_000L, frame)
        assertEquals(listOf(LinkRecord(0, true), EndRecord(1)), records(out).records)
    }

    @Test
    fun `a full buffer drops frames and marks the loss before the next record`() = runBlocking<Unit> {
        val gate = blockWriterThread()
        val out = LineCountingWriter()
        val recorder = TelemetryRecorder(
            TelemetryJournalWriter(out, header),
            scope,
            connectedAtStart = true,
            capacity = 2,
        )
        // Initial link record plus one frame fill the buffer; two more are lost.
        recorder.onFrame(startNs + 1_000_000L, frame)
        recorder.onFrame(startNs + 2_000_000L, frame)
        recorder.onFrame(startNs + 3_000_000L, frame)
        gate.countDown()
        out.awaitLines(3) // header, link, first frame
        recorder.onFrame(startNs + 4_000_000L, frame)
        val summary = recorder.stop(startNs + 5_000_000L)

        assertEquals(
            listOf(
                LinkRecord(0, true),
                FrameRecord(1_000, frame),
                GapRecord(4_000, dropped = 2),
                FrameRecord(4_000, frame),
                EndRecord(5_000),
            ),
            requireNotNull(TelemetryJournalReader.read(StringReader(out.text()))).records,
        )
        assertEquals(2, summary.framesWritten)
        assertEquals(2, summary.framesDropped)
    }

    @Test
    fun `losses still pending at stop are written before the end marker`() = runBlocking<Unit> {
        val gate = blockWriterThread()
        val out = StringWriter()
        val recorder = TelemetryRecorder(
            TelemetryJournalWriter(out, header),
            scope,
            connectedAtStart = true,
            capacity = 1,
        )
        repeat(3) { recorder.onFrame(startNs + (it + 1) * 1_000_000L, frame) }
        gate.countDown()
        val summary = recorder.stop(startNs + 9_000_000L)

        assertEquals(
            listOf(LinkRecord(0, true), GapRecord(9_000, dropped = 3), EndRecord(9_000)),
            records(out).records,
        )
        assertEquals(3, summary.framesDropped)
        assertEquals(0, summary.framesWritten)
    }

    @Test
    fun `a write failure is reported instead of crashing the recording`() = runBlocking<Unit> {
        val out = FailingWriter(okWrites = 4) // header and its newline, link record and its newline
        val recorder = TelemetryRecorder(TelemetryJournalWriter(out, header), scope, connectedAtStart = true)
        recorder.onFrame(startNs + 1_000L, frame)
        val summary = recorder.stop(startNs + 2_000L)
        assertNotNull(summary.error)
        assertTrue(out.closed)
    }

    @Test
    fun `the tap feeds one attached sink and nothing once detached`() {
        val seen = mutableListOf<String>()
        val sink = object : TelemetrySink {
            override fun onFrame(receivedNanos: Long, frame: ByteArray) {
                seen += "frame@$receivedNanos"
            }

            override fun onLink(atNanos: Long, connected: Boolean) {
                seen += "link@$atNanos=$connected"
            }
        }
        val other = object : TelemetrySink {
            override fun onFrame(receivedNanos: Long, frame: ByteArray) = Unit
            override fun onLink(atNanos: Long, connected: Boolean) = Unit
        }
        TelemetryTap.onFrame(1, frame) // nothing attached: no-op
        assertTrue(TelemetryTap.attach(sink))
        try {
            assertFalse("one recording at a time", TelemetryTap.attach(other))
            TelemetryTap.detach(other) // not the holder: no effect
            TelemetryTap.onFrame(2, frame)
            TelemetryTap.onLink(3, connected = false)
        } finally {
            TelemetryTap.detach(sink)
        }
        TelemetryTap.onFrame(4, frame)
        assertEquals(listOf("frame@2", "link@3=false"), seen)
        assertTrue(TelemetryTap.attach(other))
        TelemetryTap.detach(other)
    }

    private class LineCountingWriter : Writer() {
        private val buffer = StringBuilder()

        override fun write(cbuf: CharArray, off: Int, len: Int) {
            synchronized(buffer) { buffer.appendRange(cbuf, off, off + len) }
        }

        override fun flush() = Unit
        override fun close() = Unit

        fun text(): String = synchronized(buffer) { buffer.toString() }

        fun awaitLines(n: Int) {
            val deadline = System.currentTimeMillis() + 5_000
            while (text().count { it == '\n' } < n) {
                check(System.currentTimeMillis() < deadline) { "timed out waiting for $n lines" }
                Thread.sleep(5)
            }
        }
    }

    private class FailingWriter(private var okWrites: Int) : Writer() {
        var closed = false

        override fun write(cbuf: CharArray, off: Int, len: Int) {
            if (okWrites-- <= 0) throw IOException("No space left on device")
        }

        override fun flush() = Unit

        override fun close() {
            closed = true
        }
    }
}
