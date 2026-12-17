package dev.tvsopen.trip

import java.io.StringReader
import java.io.StringWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryJournalTest {
    private val header = JournalHeader(
        vehicle = "ronin_u368",
        catalogId = "ronin_u368",
        catalogRevision = 1,
        monoStartNs = 123_456_789_000L,
        wallStartMs = 1_797_000_000_000L,
    )

    private val engine = U368Fixture.engine

    private fun write(records: List<JournalRecord>, end: Long? = null): String {
        val out = StringWriter()
        val writer = TelemetryJournalWriter(out, header)
        records.forEach(writer::append)
        if (end != null) writer.finish(end) else writer.flush()
        return out.toString()
    }

    private fun read(text: String) = requireNotNull(TelemetryJournalReader.read(StringReader(text)))

    @Test
    fun `header and every record type survive a round trip`() {
        val records = listOf(
            LinkRecord(0, connected = true),
            FrameRecord(508_999, engine),
            GpsRecord(
                tUs = 550_000,
                latitude = 19.432608,
                longitude = -99.133209,
                speedMps = 18.5f,
                bearingDeg = 271.5f,
                altitudeM = 2240.25,
                accuracyM = 3.5f,
            ),
            GapRecord(612_000, dropped = 3),
            LinkRecord(700_000, connected = false),
        )
        val journal = read(write(records, end = 900_000))

        assertEquals(header, journal.header)
        assertEquals(records + EndRecord(900_000), journal.records)
        assertTrue(journal.complete)
        assertEquals(0, journal.skippedLines)
        val frame = journal.records[1] as FrameRecord
        assertEquals(0x18, frame.frameId)
        assertArrayEquals(engine, frame.bytes)
    }

    @Test
    fun `frame lines carry the frame id and decoded bytes as hex`() {
        val line = write(listOf(FrameRecord(5, engine))).lines()[1]
        assertTrue(line, line.contains("\"type\":\"frame\""))
        assertTrue(line, line.contains("\"id\":24"))
        assertTrue(line, line.contains("\"hex\":\"${hex(engine)}\""))
        assertTrue(line, line.contains("\"t\":5"))
    }

    @Test
    fun `a torn last line is skipped and the prefix is kept`() {
        val text = write(listOf(LinkRecord(0, true), FrameRecord(10, engine), FrameRecord(20, engine)))
        val torn = text.substring(0, text.trimEnd().length - 15)
        val journal = read(torn)

        assertEquals(listOf(LinkRecord(0, true), FrameRecord(10, engine)), journal.records)
        assertFalse("no end marker", journal.complete)
        assertEquals(1, journal.skippedLines)
    }

    @Test
    fun `corrupt lines in the middle are skipped`() {
        val lines = write(listOf(FrameRecord(10, engine), FrameRecord(20, engine)), end = 30).lines().toMutableList()
        lines.add(2, "{\"type\":\"frame\",\"t\":15,\"id\":25,\"hex\":\"${hex(engine)}\"}") // id disagrees
        lines.add(2, "{\"type\":\"frame\",\"t\":16,\"id\":24,\"hex\":\"5A18\"}") // short
        lines.add(2, "garbage")
        val journal = read(lines.joinToString("\n"))

        assertEquals(listOf(FrameRecord(10, engine), FrameRecord(20, engine), EndRecord(30)), journal.records)
        assertEquals(3, journal.skippedLines)
        assertTrue(journal.complete)
    }

    @Test
    fun `no readable header means no journal`() {
        assertNull(TelemetryJournalReader.read(StringReader("")))
        assertNull(TelemetryJournalReader.read(StringReader("{\"type\":\"frame\",\"t\":1}")))
        assertNotNull(TelemetryJournalReader.read(StringReader(write(emptyList()))))
    }

    @Test
    fun `frame records copy their bytes`() {
        val bytes = engine.copyOf()
        val record = FrameRecord(1, bytes)
        bytes[5] = 0
        record.bytes[6] = 0
        assertArrayEquals(engine, record.bytes)
    }

    @Test
    fun `hex helpers round trip and reject malformed text`() {
        assertEquals("5A18FF00", hex(byteArrayOf(0x5A, 0x18, -1, 0)))
        assertArrayEquals(byteArrayOf(0x5A, 0x18, -1, 0), unhex("5a18ff00"))
        assertNull(unhex("5A1"))
        assertNull(unhex("5AZZ"))
    }
}
