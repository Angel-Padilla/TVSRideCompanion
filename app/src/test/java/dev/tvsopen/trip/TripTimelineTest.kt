package dev.tvsopen.trip

import dev.tvsopen.protocol.Checksum
import dev.tvsopen.protocol.RoninU368Signals
import java.io.StringReader
import java.io.StringWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class TripTimelineTest {
    private val catalog = RoninU368Signals.catalog
    private val speed = requireNotNull(catalog.signal("u368.10.speed"))
    private val gear = requireNotNull(catalog.signal("u368.11.gear"))
    private val battery = requireNotNull(catalog.signal("u368.18.battery_voltage"))

    private val header = JournalHeader("ronin_u368", catalog.id, catalog.revision, monoStartNs = 5_000_000_000L, 0L)

    private val speedFrame = U368Fixture.speed

    private fun speedFrame(kmh: Int) = speedFrame.copyOf().also {
        it[2] = kmh.toByte()
        Checksum.apply(it)
    }

    /** Through the real writer and reader, as a stored trip would be. */
    private fun timeline(records: List<JournalRecord>): TripTimeline {
        val out = StringWriter()
        TelemetryJournalWriter(out, header).apply {
            records.forEach(::append)
            finish(records.maxOfOrNull { it.tUs } ?: 0L)
        }
        return TripTimeline.build(requireNotNull(TelemetryJournalReader.read(StringReader(out.toString()))), catalog)
    }

    private fun replay(notifications: List<U368Fixture.Notification>) =
        timeline(listOf(LinkRecord(0, true)) + notifications.map { FrameRecord(it.tUs, it.plain) })

    private val parked: TripTimeline by lazy { replay(U368Fixture.opening) }

    @Test
    fun `parked opening samples every received family and none of the lap fields`() {
        for (def in catalog.signals) {
            val expected = def.frameId != 0x16
            assertEquals(def.id, expected, parked.hasSamples(def.id))
        }
        assertEquals(1, parked.sampleCount(speed.id))
        assertEquals(0, parked.rejectedFrames)
        assertEquals(0, parked.droppedFrames)
        assertEquals(1_019_301L, parked.endUs)
    }

    @Test
    fun `optional local replay samples the whole parked session`() {
        val all = U368Fixture.timedReplay
        assumeTrue(U368Fixture.REPLAY_HINT, all != null)
        val t = replay(requireNotNull(all))
        for (def in catalog.signals) assertEquals(def.id, def.frameId != 0x16, t.hasSamples(def.id))
        assertEquals(68, t.sampleCount(speed.id))
        assertEquals(44, t.sampleCount(gear.id))
        assertEquals(54, t.sampleCount(battery.id))
        assertEquals(0, t.rejectedFrames)
        assertEquals(66_271_221L, t.endUs)
        val last = all.last { it.plain[1] == 0x10.toByte() }.tUs
        assertEquals(0.0, t.valueAt(speed, last)!!, 0.0)
    }

    @Test
    fun `a field is missing until its first sample, then held`() {
        // First 5A 18 at 508999 us, first 5A 10 at 691103 us.
        assertNull(parked.valueAt(battery, 508_998))
        assertEquals(12.5, parked.valueAt(battery, 508_999)!!, 1e-9)
        assertNull(parked.valueAt(speed, 691_102))
        assertEquals(0.0, parked.valueAt(speed, 691_103)!!, 0.0)
        assertEquals(1.0, parked.valueAt(gear, 1_500_000)!!, 0.0)
    }

    @Test
    fun `a held sample persists across packet loss while connected`() {
        val last = U368Fixture.opening.last { it.plain[1] == 0x10.toByte() }.tUs
        val longGapUs = speed.freshnessMillis * 1_000 * 5
        assertEquals(0.0, parked.valueAt(speed, last + longGapUs)!!, 0.0)
    }

    @Test
    fun `equal timestamps keep journal order`() {
        val t = timeline(listOf(FrameRecord(1_000, speedFrame(40)), FrameRecord(1_000, speedFrame(41))))
        assertEquals(41.0, t.valueAt(speed, 1_000)!!, 0.0)
        assertEquals(2, t.sampleCount(speed.id))
    }

    @Test
    fun `a disconnect stops held values until each field has a fresh sample`() {
        val t = timeline(
            listOf(
                LinkRecord(0, true),
                FrameRecord(1_000_000, speedFrame(30)),
                LinkRecord(1_500_000, false),
                LinkRecord(2_200_000, true),
                FrameRecord(2_600_000, speedFrame(35)),
            ),
        )
        assertEquals(30.0, t.valueAt(speed, 1_499_999)!!, 0.0)
        assertNull("down edge breaks the hold", t.valueAt(speed, 1_500_000))
        assertNull("reconnect alone does not resume", t.valueAt(speed, 2_500_000))
        assertEquals(35.0, t.valueAt(speed, 2_600_000)!!, 0.0)
    }

    @Test
    fun `a frame stamped at the same time as a later down edge is still broken by it`() {
        val t = timeline(listOf(FrameRecord(1_000_000, speedFrame(30)), LinkRecord(1_000_000, false)))
        assertNull(t.valueAt(speed, 1_000_000))
    }

    @Test
    fun `lost frames keep the last values on screen`() {
        val t = timeline(
            listOf(
                FrameRecord(1_000_000, U368Fixture.engine),
                FrameRecord(1_100_000, speedFrame(30)),
                GapRecord(1_200_000, dropped = 2),
                FrameRecord(1_200_000, U368Fixture.status),
            ),
        )
        assertEquals(12.5, t.valueAt(battery, 1_300_000)!!, 1e-9)
        assertEquals(30.0, t.valueAt(speed, 1_300_000)!!, 0.0)
        assertEquals(2, t.droppedFrames)
        // Packet loss or delayed packets without a link-down break keep the last packet's values,
        // while flagging that the held reading is spanning lost frames until a new packet arrives.
        assertFalse(t.isHeldAcrossLossAt(speed, 1_150_000))
        assertTrue("gap record marks held speed as lost-frame hold", t.isHeldAcrossLossAt(speed, 1_300_000))
        val overdueT = 1_100_000 + speed.freshnessMillis * 1_000 + 5_000_000
        assertEquals(30.0, t.valueAt(speed, overdueT)!!, 0.0)
        assertTrue(t.isHeldAcrossLossAt(speed, overdueT))
    }

    @Test
    fun `a frame written after its gap marker replaces the held value`() {
        val t = timeline(
            listOf(
                FrameRecord(1_000_000, speedFrame(30)),
                GapRecord(1_400_000, dropped = 2),
                FrameRecord(1_400_000, speedFrame(31)),
            ),
        )
        assertEquals(30.0, t.valueAt(speed, 1_399_999)!!, 0.0)
        assertEquals(31.0, t.valueAt(speed, 1_400_000)!!, 0.0)
        assertFalse("fresh packet after gap clears lost-frame flag", t.isHeldAcrossLossAt(speed, 1_400_000))
    }

    @Test
    fun `frames that fail validation on replay are counted and not sampled`() {
        val corrupt = speedFrame(50).also { it[2] = 51 } // checksum no longer matches
        val t = timeline(listOf(FrameRecord(1_000, corrupt), FrameRecord(2_000, speedFrame(52))))
        assertEquals(1, t.rejectedFrames)
        assertEquals(1, t.sampleCount(speed.id))
        assertNull(t.valueAt(speed, 1_500))
    }

    @Test
    fun `a truncated journal still replays its usable prefix`() {
        val out = StringWriter()
        TelemetryJournalWriter(out, header).apply {
            append(LinkRecord(0, true))
            append(FrameRecord(1_000_000, speedFrame(30)))
            append(FrameRecord(1_900_000, speedFrame(33)))
            flush()
        }
        val text = out.toString().let { it.substring(0, it.trimEnd().length - 10) }
        val journal = requireNotNull(TelemetryJournalReader.read(StringReader(text)))
        assertFalse(journal.complete)
        val t = TripTimeline.build(journal, catalog)
        assertEquals(30.0, t.valueAt(speed, 1_950_000)!!, 0.0)
        assertEquals(1, t.sampleCount(speed.id))
    }

    @Test
    fun `video time maps through the anchor and the signed HUD delay`() {
        val start = header.monoStartNs
        val clock = TripClock(videoZeroMonoNs = start + 2_000_000_000L)
        assertEquals(2_000_000L, clock.journalUs(0, start))
        assertEquals(2_500_000L, clock.journalUs(500_000, start))
        // Positive delay shows older telemetry, so the HUD moves later.
        assertEquals(1_500_000L, clock.copy(hudDelayMs = 500).journalUs(0, start))
        assertEquals(2_250_000L, clock.copy(hudDelayMs = -250).journalUs(0, start))
        // Video that started before the journal maps to negative journal time: no samples.
        val early = TripClock(videoZeroMonoNs = start - 1_000_000_000L)
        assertEquals(-1_000_000L, early.journalUs(0, start))
        assertNull(parked.valueAt(speed, early.journalUs(0, start)))
    }

    @Test
    fun `video zero estimate is the median of the first recorded-time observations`() {
        fun obs(callback: Long, recorded: Long) = VideoZeroEstimate.Observation(callback, recorded)
        assertNull(VideoZeroEstimate.estimate(emptyList()))
        assertNull(VideoZeroEstimate.estimate(listOf(obs(100, 0))))
        val estimate = VideoZeroEstimate.estimate(
            listOf(
                obs(1_000, 0), // not yet recording
                obs(1_120, 100), // 1020
                obs(1_240, 200), // 1040
                obs(1_330, 300), // 1030
                obs(9_999, 400), // 9599, a late callback
                obs(1_525, 500), // 1025
                obs(1_000_000, 600), // past the window
            ),
        )
        assertEquals(1_030L, estimate)
        assertEquals(1_025L, VideoZeroEstimate.estimate(listOf(obs(1_120, 100), obs(1_130, 100))))
    }

    @Test
    fun `ephemeral alpha fades in quickly on turn-on and fades out quickly on turn-off or disconnect`() {
        val leftTurn = requireNotNull(catalog.signal("u368.11.left_turn"))
        fun turnFrame(on: Boolean) = U368Fixture.status.copyOf().also {
            val mask = 1 shl 1 // bit 1 of byte 13 is left_turn
            it[13] = if (on) ((it[13].toInt() or mask).toByte()) else ((it[13].toInt() and mask.inv()).toByte())
            Checksum.apply(it)
        }
        val t = timeline(
            listOf(
                LinkRecord(0, true),
                FrameRecord(500_000, turnFrame(false)),
                FrameRecord(1_000_000, turnFrame(true)),
                FrameRecord(2_000_000, turnFrame(false)),
            ),
        )
        // Steady OFF before 1.0s -> strictly invisible (0f)
        assertEquals(0f, t.ephemeralAlphaAt(leftTurn, 800_000L), 1e-6f)
        // Exact ON edge at 1.0s starts appearing (> 0f, < 0.2f), mid-fade at 1.1s is ~0.5f, settled at 1.2s is 1f
        val edgeOn = t.ephemeralAlphaAt(leftTurn, 1_000_000L)
        val midIn = t.ephemeralAlphaAt(leftTurn, 1_100_000L)
        assertTrue("edgeOn=$edgeOn", edgeOn > 0f && edgeOn < 0.2f)
        assertEquals(0.5f, midIn, 0.05f)
        assertEquals(1f, t.ephemeralAlphaAt(leftTurn, 1_200_000L), 1e-6f)
        assertEquals(1f, t.ephemeralAlphaAt(leftTurn, 1_800_000L), 1e-6f)

        // Exact OFF edge at 2.0s starts fading (< 1f), mid-fade at 2.1s is ~0.5f, settled at 2.2s is 0f
        val edgeOff = t.ephemeralAlphaAt(leftTurn, 2_000_000L)
        val midOut = t.ephemeralAlphaAt(leftTurn, 2_100_000L)
        assertTrue("edgeOff=$edgeOff", edgeOff < 1f && edgeOff > 0.8f)
        assertEquals(0.5f, midOut, 0.05f)
        assertEquals(0f, t.ephemeralAlphaAt(leftTurn, 2_200_000L), 1e-6f)

        // Inverted boolean flag: stays unlit (0f) before first sample, lights up while raw==0, fades out when raw==1
        assertEquals(0f, t.ephemeralAlphaAt(leftTurn, 300_000L, invert = true), 1e-6f)
        assertEquals(1f, t.ephemeralAlphaAt(leftTurn, 800_000L, invert = true), 1e-6f)
        assertEquals(0.5f, t.ephemeralAlphaAt(leftTurn, 1_100_000L, invert = true), 0.05f)
        assertEquals(0f, t.ephemeralAlphaAt(leftTurn, 1_500_000L, invert = true), 1e-6f)
        assertEquals(1f, t.ephemeralAlphaAt(leftTurn, 2_250_000L, invert = true), 1e-6f)
    }

    @Test
    fun `gps speed timeline survives ble disconnect flags brief satellite shadow and expires long tunnel outage`() {
        val gpsSpeed = PhoneGpsSignals.gpsSpeed
        val t = timeline(
            listOf(
                LinkRecord(0, true),
                FrameRecord(1_000_000, speedFrame(54)),
                GpsRecord(1_000_000, latitude = 19.4326, longitude = -99.1332, speedMps = 13.89f), // 50.0 km/h
                LinkRecord(2_000_000, false), // BLE link drops, phone GPS stays alive!
            ),
        )
        // At 2.5s: BLE speed is broken by LinkRecord(false), while GPS speed (50.0 km/h) stays fresh!
        assertNull(t.valueAt(speed, 2_500_000L))
        assertEquals(50.0, t.valueAt(gpsSpeed, 2_500_000L)!!, 0.1)
        assertFalse(t.isHeldAcrossLossAt(gpsSpeed, 2_500_000L))

        // At 6.0s (5.0s after GPS fix, > 3.5s freshness): held across brief overpass shadow with warning flag.
        assertEquals(50.0, t.valueAt(gpsSpeed, 6_000_000L)!!, 0.1)
        assertTrue(t.isHeldAcrossLossAt(gpsSpeed, 6_000_000L))

        // At 12.5s (> 10s without any GPS fix, e.g. long tunnel): expires to null (—) rather than sticking forever.
        assertNull(t.valueAt(gpsSpeed, 12_500_000L))
    }
}
