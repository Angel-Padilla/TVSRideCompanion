// Pins how one decoded frame folds into the telemetry snapshot.
//
// `Telemetry.reduce` is the pure part of `Session.onFrame`. Every frame here
// is decoded by the real driver from literal bytes, and every expected value
// is a literal worked out by hand from the frame, so neither the driver's
// layout table nor the reducer's scaling can drift without a test noticing.
//
// The historic bug this guards: the odometer read 10x low because decode and
// Session each divided by 10. It compiled, and only a test could see it.

package dev.tvsopen.session

import dev.tvsopen.protocol.DecodedFrame
import dev.tvsopen.protocol.JupiterDriver
import dev.tvsopen.protocol.NtorqDriver
import dev.tvsopen.protocol.VehicleModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryReduceTest {

    private fun hex(s: String): ByteArray =
        s.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    private val ntorq = NtorqDriver()
    private val jupiter110 = JupiterDriver(VehicleModel.JUPITER_110)

    private fun ntorqFrame(s: String): DecodedFrame = ntorq.decode(hex(s))!!

    // idx:  0  1  2  3  4  5  6  7  8  9 10 11 12 13 14 15 16 17 18 19
    private val sm1 = "5A 10 2A 00 79 04 13 1E 01 5C 65 00 00 49 00 30 39 0F A0 FF"
    private val sm1Later = "5A 10 30 00 79 0E 02 1F 01 5D 00 00 00 49 00 30 9D 10 68 FF"
    private val sm2 = "5A 11 00 00 01 00 00 2B 03 00 04 00 00 00 00 00 00 00 00 FF"
    private val sm3 = "5A 19 00 00 00 00 00 00 2D 34 00 00 96 00 00 00 00 00 00 FF"
    private val sm4 = "5A 18 00 00 00 00 00 00 55 00 00 7C 00 00 00 00 00 00 00 FF"

    /** Every nullable field set, so "left alone" is distinguishable from "cleared". */
    private val populated = Telemetry(
        speedKmh = 11,
        odometerKm = 1000.5,
        fuelBars = 4,
        averageSpeedKmh = 12,
        tripStatus = 2,
        topSpeedKmh = 13,
        throttlePercent = 14,
        timeTo60Sec = 9.9,
        tripFMeters = 15,
        engineRpm = 1600,
        serviceDue = false,
        milOn = false,
        milBlinkCode = 17,
        softwareVersion = "0x18",
        avgEconomyKmpl = 19,
        instantEconomyKmpl = 20,
        distanceToEmptyKm = 21,
        engineTempC = 22,
        batteryVoltage = 23,
        lastFrameAt = 5L,
        odometerAtConnectKm = 990.0,
    )

    // ---- 0x10: speed, odometer, fuel, trip, rpm ---------------------------

    @Test
    fun `speedometer frame fills every 0x10 field with the exact scaled value`() {
        val t = Telemetry().reduce(ntorqFrame(sm1), fuelLowNibble = true, nowMillis = 1_000L)
        assertEquals(
            Telemetry(
                speedKmh = 42,                 // 0x2A
                odometerKm = 3098.0,           // 0x007904 = 30980 tenths
                fuelBars = 3,                  // low nibble of 0x13
                averageSpeedKmh = 30,          // 0x1E
                tripStatus = 1,
                topSpeedKmh = 92,              // 0x5C
                throttlePercent = 50,          // 0x65 = 101, halved, truncated
                timeTo60Sec = 7.3,             // 0x49 = 73 tenths
                tripFMeters = 1234,            // 0x003039 = 12345, /10, truncated
                engineRpm = 4000,              // 0x0FA0
                lastFrameAt = 1_000L,
                odometerAtConnectKm = 3098.0,  // first odometer seen is the baseline
            ),
            t,
        )
    }

    @Test
    fun `odometer is tenths of a kilometre divided exactly once`() {
        val t = Telemetry().reduce(ntorqFrame(sm1), fuelLowNibble = true, nowMillis = 1L)
        assertEquals(3098.0, t.odometerKm!!, 0.0)
        // Not 309.8 (divided twice) and not 30980.0 (never divided).
        assertEquals(0.0, t.connectedDistanceKm()!!, 0.0)
    }

    @Test
    fun `speedometer frame leaves the fields of other frames alone`() {
        val t = populated.reduce(ntorqFrame(sm1), fuelLowNibble = true, nowMillis = 1_000L)
        assertEquals(
            populated.copy(
                speedKmh = 42,
                odometerKm = 3098.0,
                fuelBars = 3,
                averageSpeedKmh = 30,
                tripStatus = 1,
                topSpeedKmh = 92,
                throttlePercent = 50,
                timeTo60Sec = 7.3,
                tripFMeters = 1234,
                engineRpm = 4000,
                lastFrameAt = 1_000L,
                // An existing baseline is kept; only a null one is stamped.
                odometerAtConnectKm = 990.0,
            ),
            t,
        )
        assertEquals(2108.0, t.connectedDistanceKm()!!, 0.0)
    }

    @Test
    fun `fuel in range renders, low nibble only`() {
        val full = "5A 10 00 00 00 00 16 00 00 00 00 00 00 00 00 00 00 00 00 FF"
        val empty = "5A 10 00 00 00 00 F0 00 00 00 00 00 00 00 00 00 00 00 00 FF"
        assertEquals(6, Telemetry().reduce(ntorqFrame(full), true, 1L).fuelBars)
        assertEquals(0, Telemetry().reduce(ntorqFrame(empty), true, 1L).fuelBars)
    }

    @Test
    fun `fuel out of range is dropped and clears the previous level`() {
        // The real cluster sent 7 while the dash read FUEL EMPTY. Six bars
        // cannot show 7; it must not clamp to a full tank or keep a stale 4.
        val seven = "5A 10 00 00 00 00 07 00 00 00 00 00 00 00 00 00 00 00 00 FF"
        val t = populated.reduce(ntorqFrame(seven), fuelLowNibble = true, nowMillis = 1L)
        assertNull(t.fuelBars)
        assertNull(Telemetry().reduce(ntorqFrame(seven), true, 1L).fuelBars)
    }

    @Test
    fun `fuel is the raw byte when the driver does not use the low nibble`() {
        assertFalse(jupiter110.capabilities.fuelLowNibble)
        assertTrue(ntorq.capabilities.fuelLowNibble)
        val raw5 = "5A 10 00 00 00 00 05 00 00 00 00 00 00 00 00 00 00 00 00 FF"
        val raw13 = "5A 10 00 00 00 00 13 00 00 00 00 00 00 00 00 00 00 00 00 FF"
        assertEquals(5, populated.reduce(jupiter110.decode(hex(raw5))!!, false, 1L).fuelBars)
        // 0x13 = 19 raw: out of range, dropped. As a low nibble it would be 3.
        assertNull(populated.reduce(jupiter110.decode(hex(raw13))!!, false, 1L).fuelBars)
        assertEquals(3, populated.reduce(jupiter110.decode(hex(raw13))!!, true, 1L).fuelBars)
    }

    @Test
    fun `jupiter 0x10 has no trip status so that field is left alone`() {
        val t = populated.reduce(jupiter110.decode(hex(sm1))!!, false, 1_000L)
        assertEquals(2, t.tripStatus)
        assertEquals(42, t.speedKmh)
        assertEquals(3098.0, t.odometerKm!!, 0.0)
        assertNull(t.fuelBars) // raw 0x13 = 19
    }

    @Test
    fun `a 0x10 frame with no decoded fields keeps everything except fuel`() {
        // 0x5B is not an Ntorq telemetry lead, so the driver falls back to
        // framing-only decode: data id 0x10, no telemetry fields.
        val bare = ntorqFrame("5B 10 2A 00 79 04 13 1E 01 5C 65 00 00 49 00 30 39 0F A0 FF")
        assertEquals(
            populated.copy(fuelBars = null, lastFrameAt = 1_000L),
            populated.reduce(bare, fuelLowNibble = true, nowMillis = 1_000L),
        )
        // Nothing known stays nothing known: a dash on screen, never a zero.
        assertEquals(Telemetry(lastFrameAt = 1_000L), Telemetry().reduce(bare, true, 1_000L))
    }

    // ---- 0x11 / 0x19 / 0x18 -----------------------------------------------

    @Test
    fun `status frame sets service, MIL, blink code and software version only`() {
        val t = Telemetry().reduce(ntorqFrame(sm2), fuelLowNibble = true, nowMillis = 2_000L)
        assertEquals(
            Telemetry(
                serviceDue = true,        // byte 4 non-zero
                milOn = true,             // byte 10 bit 2
                milBlinkCode = 3,         // byte 8
                softwareVersion = "0x2B", // byte 7, upper-case hex
                lastFrameAt = 2_000L,
            ),
            t,
        )
    }

    @Test
    fun `status frame reports false, not null, for a cleared flag`() {
        // Byte 4 = 0, byte 10 = 0x0B (bit 2 clear, its neighbours set).
        val clear = "5A 11 00 00 00 00 00 0A 00 00 0B 00 00 00 00 00 00 00 00 FF"
        val t = populated.copy(serviceDue = true, milOn = true)
            .reduce(ntorqFrame(clear), fuelLowNibble = true, nowMillis = 2_000L)
        assertEquals(
            populated.copy(
                serviceDue = false,
                milOn = false,
                milBlinkCode = 0,
                softwareVersion = "0xA",
                lastFrameAt = 2_000L,
            ),
            t,
        )
    }

    @Test
    fun `economy frame sets its three fields only`() {
        assertEquals(
            Telemetry(
                avgEconomyKmpl = 45,       // 0x2D
                instantEconomyKmpl = 52,   // 0x34
                distanceToEmptyKm = 150,   // 0x0096 big-endian
                lastFrameAt = 3_000L,
            ),
            Telemetry().reduce(ntorqFrame(sm3), fuelLowNibble = true, nowMillis = 3_000L),
        )
        assertEquals(
            populated.copy(
                avgEconomyKmpl = 45,
                instantEconomyKmpl = 52,
                distanceToEmptyKm = 150,
                lastFrameAt = 3_000L,
            ),
            populated.reduce(ntorqFrame(sm3), fuelLowNibble = true, nowMillis = 3_000L),
        )
    }

    @Test
    fun `engine frame sets temperature and battery only, unscaled`() {
        assertEquals(
            Telemetry(engineTempC = 85, batteryVoltage = 124, lastFrameAt = 4_000L),
            Telemetry().reduce(ntorqFrame(sm4), fuelLowNibble = true, nowMillis = 4_000L),
        )
        assertEquals(
            populated.copy(engineTempC = 85, batteryVoltage = 124, lastFrameAt = 4_000L),
            populated.reduce(ntorqFrame(sm4), fuelLowNibble = true, nowMillis = 4_000L),
        )
    }

    // ---- frames that carry no telemetry -----------------------------------

    @Test
    fun `an unknown data id changes nothing but the freshness stamp`() {
        // 0x16 arrives about as often as the speedometer on the real cluster.
        val other = ntorqFrame("5A 16 2A 00 79 04 13 1E 01 5C 65 00 00 49 00 30 39 0F A0 FF")
        assertEquals(
            populated.copy(lastFrameAt = 6_000L),
            populated.reduce(other, fuelLowNibble = true, nowMillis = 6_000L),
        )
        assertEquals(Telemetry(lastFrameAt = 6_000L), Telemetry().reduce(other, true, 6_000L))
    }

    @Test
    fun `fields no frame has carried stay null, never zero`() {
        val t = Telemetry().reduce(ntorqFrame(sm4), fuelLowNibble = true, nowMillis = 1L)
        assertNull(t.speedKmh)
        assertNull(t.odometerKm)
        assertNull(t.fuelBars)
        assertNull(t.engineRpm)
        assertNull(t.serviceDue)
        assertNull(t.milOn)
        assertNull(t.softwareVersion)
        assertNull(t.distanceToEmptyKm)
        assertNull(t.odometerAtConnectKm)
        assertNull(t.connectedDistanceKm())
    }

    @Test
    fun `reduce does not touch its receiver`() {
        val before = populated.copy()
        populated.reduce(ntorqFrame(sm1), fuelLowNibble = true, nowMillis = 1L)
        assertEquals(before, populated)
    }

    // ---- sequences ----------------------------------------------------------

    @Test
    fun `two speedometer frames in sequence keep the baseline and move the rest`() {
        val first = Telemetry().reduce(ntorqFrame(sm1), fuelLowNibble = true, nowMillis = 1_000L)
        val second = first.reduce(ntorqFrame(sm1Later), fuelLowNibble = true, nowMillis = 1_500L)
        assertEquals(
            Telemetry(
                speedKmh = 48,                 // 0x30
                odometerKm = 3099.0,           // 0x00790E = 30990 tenths
                fuelBars = 2,
                averageSpeedKmh = 31,          // 0x1F
                tripStatus = 1,
                topSpeedKmh = 93,              // 0x5D
                throttlePercent = 0,           // a real zero is a value, not "absent"
                timeTo60Sec = 7.3,
                tripFMeters = 1244,            // 0x00309D = 12445, /10, truncated
                engineRpm = 4200,              // 0x1068
                lastFrameAt = 1_500L,
                odometerAtConnectKm = 3098.0,  // still the first frame's reading
            ),
            second,
        )
        assertEquals(1.0, second.connectedDistanceKm()!!, 0.0)
    }

    @Test
    fun `different frame types accumulate into one snapshot`() {
        val t = Telemetry()
            .reduce(ntorqFrame(sm1), fuelLowNibble = true, nowMillis = 1_000L)
            .reduce(ntorqFrame(sm4), fuelLowNibble = true, nowMillis = 2_000L)
            .reduce(ntorqFrame(sm2), fuelLowNibble = true, nowMillis = 3_000L)
            .reduce(ntorqFrame(sm3), fuelLowNibble = true, nowMillis = 4_000L)
        assertEquals(
            Telemetry(
                speedKmh = 42,
                odometerKm = 3098.0,
                fuelBars = 3,
                averageSpeedKmh = 30,
                tripStatus = 1,
                topSpeedKmh = 92,
                throttlePercent = 50,
                timeTo60Sec = 7.3,
                tripFMeters = 1234,
                engineRpm = 4000,
                serviceDue = true,
                milOn = true,
                milBlinkCode = 3,
                softwareVersion = "0x2B",
                avgEconomyKmpl = 45,
                instantEconomyKmpl = 52,
                distanceToEmptyKm = 150,
                engineTempC = 85,
                batteryVoltage = 124,
                lastFrameAt = 4_000L,
                odometerAtConnectKm = 3098.0,
            ),
            t,
        )
    }

    @Test
    fun `a cleared baseline is restamped from the next odometer frame`() {
        // Session.onConnection clears the baseline on every new link.
        val relinked = populated.copy(odometerAtConnectKm = null)
        val t = relinked.reduce(ntorqFrame(sm1), fuelLowNibble = true, nowMillis = 1L)
        assertEquals(3098.0, t.odometerAtConnectKm!!, 0.0)
        // ...but a frame without an odometer does not invent one.
        val still = relinked.reduce(ntorqFrame(sm4), fuelLowNibble = true, nowMillis = 1L)
        assertNull(still.odometerAtConnectKm)
        assertSame(relinked.softwareVersion, still.softwareVersion)
    }
}
