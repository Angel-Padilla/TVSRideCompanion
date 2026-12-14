// Characterisation tests for the clamps in Keepalive.build and for the
// ClusterFrames builders' edge cases (userId sign handling, empty media text,
// brightness range and year byte, long caller names).
//
// Whole frames are asserted as literals. Every clock-bearing builder is given
// an explicit Calendar; nothing here reads the wall clock.

package dev.tvsopen.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class KeepaliveAndClusterFramesPinTest {

    /** `"5B 4A 00*3 FF"` style literal; `XX*n` repeats a byte n times. */
    private fun hex(s: String): ByteArray =
        s.trim().split(Regex("\\s+")).flatMap { tok ->
            val parts = tok.split("*")
            val b = parts[0].toInt(16).toByte()
            List(if (parts.size == 2) parts[1].toInt() else 1) { b }
        }.toByteArray()

    // See utc() in ChecksumAndHandshakePinTest: calendar components in,
    // Calendar out — the parameter list is the API.
    @Suppress("LongParameterList")
    private fun at(
        y: Int, mo: Int, d: Int, h24: Int, mi: Int, s: Int,
        tz: String = "UTC",
    ): Calendar = Calendar.getInstance(TimeZone.getTimeZone(tz)).apply {
        clear()
        set(y, mo - 1, d, h24, mi, s)
    }

    /** 2026-10-13 13:35:07 -> hour 01, min 23, sec 07, PM, day 0D, month 0A, year 1A. */
    private fun cal() = at(2026, 10, 13, 13, 35, 7)

    private fun b(frame: ByteArray, i: Int) = frame[i].toInt() and 0xFF

    // ---- Keepalive: whole frames -----------------------------------------

    @Test
    fun `default ntorq keepalive full frame`() {
        assertArrayEquals(
            hex("5B 4A 00 00 00 02 01 23 07 01 00 00 0D 0A 1A 00*4 FF"),
            Keepalive.build(DashState(0), calendar = cal()),
        )
    }

    @Test
    fun `keepalive with every parameter set, at four past midnight`() {
        // signal 3 / battery 4 -> 34; overspeed 80 = 50; -5 C + 40 = 35 = 23;
        // byte5 07; 00:04:09 -> hour 0C, 04, 09, AM 00; missed 02; network 03;
        // 5 Jan 2026 -> 05 01 1A; find-me 01 at byte 17.
        assertArrayEquals(
            hex("5B 4A 34 50 23 07 0C 04 09 00 02 03 05 01 1A 00 00 01 00 FF"),
            Keepalive.build(
                state = DashState(0, batteryBars = 4, signalBars = 3, findMyScooter = true),
                missedCalls = 2,
                overspeedLimitKph = 80,
                ambientTempC = -5,
                byte5 = 7,
                networkCode = 3,
                ambientUnknownByte = 40,
                calendar = at(2026, 1, 5, 0, 4, 9),
            ),
        )
    }

    @Test
    fun `keepalive on the last second of 2099`() {
        // 23:59:59 -> hour 0B, 3B, 3B, PM; 31 Dec -> 1F 0C; 2099 % 100 = 99 = 63.
        assertArrayEquals(
            hex("5B 4A 00 00 00 02 0B 3B 3B 01 00 00 1F 0C 63 00*4 FF"),
            Keepalive.build(DashState(0), calendar = at(2099, 12, 31, 23, 59, 59)),
        )
    }

    @Test
    fun `keepalive uses the calendar's own wall clock, whatever its zone`() {
        assertArrayEquals(
            hex("5B 4A 00 00 00 02 01 23 07 01 00 00 0D 0A 1A 00*4 FF"),
            Keepalive.build(DashState(0), calendar = at(2026, 10, 13, 13, 35, 7, tz = "Asia/Kolkata")),
        )
    }

    @Test
    fun `dash state fields the builder does not take as parameters are not encoded`() {
        // Pins existing behaviour: incomingCall, callMuted, temperatureC,
        // temperatureKnown, networkCode and timeMillis on DashState do not
        // reach the wire unless the caller forwards them as arguments.
        val state = DashState(
            timeMillis = 1_700_000_000_000L,
            temperatureC = 31,
            temperatureKnown = true,
            networkCode = 0x07,
            incomingCall = true,
            callMuted = true,
        )
        assertArrayEquals(
            hex("5B 4A 00 00 00 02 01 23 07 01 00 00 0D 0A 1A 00*4 FF"),
            Keepalive.build(state, calendar = cal()),
        )
    }

    // ---- Keepalive: ambient temperature (byte 4) -------------------------

    private fun ambient(c: Int?, unknown: Int = 0) =
        b(Keepalive.build(DashState(0), ambientTempC = c, ambientUnknownByte = unknown, calendar = cal()), 4)

    @Test
    fun `ambient temperature is value plus forty`() {
        assertEquals(0x28, ambient(0))
        assertEquals(0x41, ambient(25))
        assertEquals(0x27, ambient(-1))
    }

    @Test
    fun `ambient minus forty is byte zero, the same byte as unknown on ntorq`() {
        // Pins existing behaviour: -40 C and "no reading" are indistinguishable
        // when ambientUnknownByte is left at its default.
        assertEquals(0x00, ambient(-40))
        assertEquals(0x00, ambient(null))
    }

    @Test
    fun `ambient below minus forty clamps to zero`() {
        assertEquals(0x00, ambient(-41))
        assertEquals(0x00, ambient(-1000))
        assertEquals(0x00, ambient(Int.MIN_VALUE))
    }

    @Test
    fun `ambient at and above 215 clamps to 0xFF`() {
        assertEquals(0xFE, ambient(214))
        assertEquals(0xFF, ambient(215))
        assertEquals(0xFF, ambient(216))
        assertEquals(0xFF, ambient(Int.MAX_VALUE))
    }

    @Test
    fun `unknown-ambient byte is used only when the temperature is null, and clamps`() {
        assertEquals(0x28, ambient(null, unknown = 40))
        assertEquals(0xFF, ambient(null, unknown = 300))
        assertEquals(0x00, ambient(null, unknown = -1))
        assertEquals(0x41, ambient(25, unknown = 40))
    }

    // ---- Keepalive: signal and battery (byte 2) --------------------------

    private fun packed(signal: Int, battery: Int) =
        b(Keepalive.build(DashState(0, batteryBars = battery, signalBars = signal), calendar = cal()), 2)

    @Test
    fun `signal and battery above nine clamp to nine each`() {
        assertEquals(0x99, packed(12, 15))
        assertEquals(0x99, packed(9, 9))
        assertEquals(0x93, packed(100, 3))
        assertEquals(0x39, packed(3, 100))
    }

    @Test
    fun `signal and battery between six and nine are passed through, not held to five bars`() {
        // Pins existing behaviour: DashState documents 0..5 bars, the keepalive
        // clamps at 9 (the legacy builder clamps at 5).
        assertEquals(0x57, packed(5, 7))
        assertEquals(0x86, packed(8, 6))
    }

    @Test
    fun `negative signal and battery clamp to zero`() {
        assertEquals(0x00, packed(-1, -3))
        assertEquals(0x04, packed(-1, 4))
    }

    // ---- Keepalive: the other clamps -------------------------------------

    @Test
    fun `overspeed limit clamps to one byte`() {
        fun over(v: Int) = b(Keepalive.build(DashState(0), overspeedLimitKph = v, calendar = cal()), 3)
        assertEquals(0x78, over(120))
        assertEquals(0xFF, over(255))
        assertEquals(0xFF, over(256))
        assertEquals(0xFF, over(1000))
        assertEquals(0x00, over(-5))
    }

    @Test
    fun `byte 5 and network code clamp to one byte`() {
        fun five(v: Int) = b(Keepalive.build(DashState(0), byte5 = v, calendar = cal()), 5)
        fun net(v: Int?) = b(Keepalive.build(DashState(0), networkCode = v, calendar = cal()), 11)
        assertEquals(0xFF, five(300))
        assertEquals(0x00, five(-1))
        assertEquals(0xFF, net(300))
        assertEquals(0x00, net(-1))
        assertEquals(0x00, net(null))
        assertEquals(0x04, net(4))
    }

    @Test
    fun `negative missed calls clamp to zero`() {
        assertEquals(0x00, b(Keepalive.build(DashState(0), missedCalls = -4, calendar = cal()), 10))
        assertEquals(0x07, b(Keepalive.build(DashState(0), missedCalls = 7, calendar = cal()), 10))
    }

    // ---- ClusterFrames.userId --------------------------------------------

    @Test
    fun `user id zero is two zero bytes then FF fill`() {
        assertArrayEquals(hex("5B 22 00 00 FF*16"), ClusterFrames.userId(0))
    }

    @Test
    fun `negative user id minus one is sent as 00 FF and vanishes into the fill`() {
        // Pins existing behaviour: BigInteger(-1) is the single byte FF, the
        // short-id rule prefixes 00, and the FF is then indistinguishable from
        // padding. The payload is not sign-extended to a fixed width.
        assertArrayEquals(hex("5B 22 00 FF*17"), ClusterFrames.userId(-1))
    }

    @Test
    fun `user id 255 differs from minus one by one extra zero byte`() {
        assertArrayEquals(hex("5B 22 00 00 FF*16"), ClusterFrames.userId(255))
    }

    @Test
    fun `user id zero and 255 produce the same frame`() {
        // Pins existing behaviour: 0 -> [00] -> [00 00]; 255 -> [00 FF] ->
        // [00 00 FF]; with FF fill the two frames are byte-identical.
        assertArrayEquals(ClusterFrames.userId(0), ClusterFrames.userId(255))
    }

    @Test
    fun `negative two-byte id gets the zero prefix, negative three-byte id does not`() {
        // -129 = FF 7F; -32769 = FF 7F FF.
        assertArrayEquals(hex("5B 22 00 FF 7F FF*15"), ClusterFrames.userId(-129))
        assertArrayEquals(hex("5B 22 FF 7F FF FF*15"), ClusterFrames.userId(-32769))
    }

    @Test
    fun `user id needing eight bytes fills bytes 2 to 9`() {
        assertArrayEquals(
            hex("5B 22 01 02 03 04 05 06 07 08 FF*10"),
            ClusterFrames.userId(0x0102030405060708L),
        )
    }

    @Test
    fun `user id at the Long extremes`() {
        assertArrayEquals(hex("5B 22 80 00*7 FF*10"), ClusterFrames.userId(Long.MIN_VALUE))
        // Pins existing behaviour: 7F then seven FF, indistinguishable from fill.
        assertArrayEquals(hex("5B 22 7F FF*17"), ClusterFrames.userId(Long.MAX_VALUE))
    }

    @Test
    fun `jupiter driver user id is the same frame`() {
        assertArrayEquals(
            hex("5B 22 01 02 03 04 05 06 07 08 FF*10"),
            JupiterDriver(VehicleModel.JUPITER_125).buildUserId(0x0102030405060708L),
        )
    }

    // ---- ClusterFrames.mediaMeta -----------------------------------------

    @Test
    fun `media meta with empty text puts FF at byte 2 and zeros after`() {
        assertArrayEquals(hex("5B 61 FF 00*17"), ClusterFrames.mediaMeta(0x61, ""))
    }

    @Test
    fun `media meta does not trim or sanitise`() {
        // Pins existing behaviour: a single space is sent as 0x20, and
        // punctuation goes out raw ("a/b" = 61 2F 62).
        assertArrayEquals(hex("5B 62 20 FF 00*16"), ClusterFrames.mediaMeta(0x62, " "))
        assertArrayEquals(hex("5B 65 61 2F 62 FF 00*14"), ClusterFrames.mediaMeta(0x65, "a/b"))
    }

    @Test
    fun `media meta with long text keeps sixteen bytes, FF at 18, zero at 19`() {
        assertArrayEquals(
            hex("5B 62 41 42 43 44 45 46 47 48 49 4A 4B 4C 4D 4E 4F 50 FF 00"),
            ClusterFrames.mediaMeta(0x62, "ABCDEFGHIJKLMNOPQRS"),
        )
    }

    @Test
    fun `media meta data id is truncated to one byte`() {
        assertArrayEquals(hex("5B 61 FF 00*17"), ClusterFrames.mediaMeta(0x161, ""))
    }

    // ---- ClusterFrames.vehicleControl ------------------------------------

    @Test
    fun `brightness full frame in 2026 carries year and 0xFF, not year mod 100`() {
        // Pins existing behaviour: 2026 = 0x07EA, so byte 13 is 0xEA (234),
        // whereas the keepalive sends 2026 as 0x1A (26). 13 Oct -> day 0D at
        // byte 9, zero-based month 09 at byte 11. Level 3 -> 06.
        assertArrayEquals(
            hex("5A F1 06 09 00 02 00 00 00 0D 00 09 00 EA 00 01 01 00 00 FF"),
            ClusterFrames.vehicleControl(3, cal()),
        )
    }

    @Test
    fun `brightness level zero is sent as level one`() {
        assertArrayEquals(
            hex("5A F1 01 09 00 02 00 00 00 0D 00 09 00 EA 00 01 01 00 00 FF"),
            ClusterFrames.vehicleControl(0, cal()),
        )
        assertArrayEquals(ClusterFrames.vehicleControl(1, cal()), ClusterFrames.vehicleControl(0, cal()))
    }

    @Test
    fun `brightness level six is sent as level five`() {
        assertArrayEquals(
            hex("5A F1 0A 09 00 02 00 00 00 0D 00 09 00 EA 00 01 01 00 00 FF"),
            ClusterFrames.vehicleControl(6, cal()),
        )
        assertArrayEquals(ClusterFrames.vehicleControl(5, cal()), ClusterFrames.vehicleControl(6, cal()))
    }

    @Test
    fun `brightness far out of range clamps at both ends`() {
        assertEquals(0x01, b(ClusterFrames.vehicleControl(-3, cal()), 2))
        assertEquals(0x01, b(ClusterFrames.vehicleControl(Int.MIN_VALUE, cal()), 2))
        assertEquals(0x0A, b(ClusterFrames.vehicleControl(99, cal()), 2))
        assertEquals(0x0A, b(ClusterFrames.vehicleControl(Int.MAX_VALUE, cal()), 2))
    }

    @Test
    fun `brightness wire byte per in-range level`() {
        assertEquals(0x01, b(ClusterFrames.vehicleControl(1, cal()), 2))
        assertEquals(0x04, b(ClusterFrames.vehicleControl(2, cal()), 2))
        assertEquals(0x06, b(ClusterFrames.vehicleControl(3, cal()), 2))
        assertEquals(0x08, b(ClusterFrames.vehicleControl(4, cal()), 2))
        assertEquals(0x0A, b(ClusterFrames.vehicleControl(5, cal()), 2))
    }

    @Test
    fun `brightness year byte wraps to zero in 2048 and january is month zero`() {
        // Pins existing behaviour: 2048 = 0x0800 -> 00. 1 Jan -> day 01, month 00.
        assertArrayEquals(
            hex("5A F1 06 09 00 02 00 00 00 01 00 00 00 00 00 01 01 00 00 FF"),
            ClusterFrames.vehicleControl(3, at(2048, 1, 1, 0, 0, 0)),
        )
    }

    // ---- ClusterFrames.callerFrames --------------------------------------

    @Test
    fun `caller frames with a long name are three 21-byte frames, name cut at seventeen`() {
        val frames = ClusterFrames.callerFrames("9876543210", "+91", "Bartholomew Fitzgerald-Smythe")
        assertEquals(3, frames.size)
        // Sub 01: "9876543210".
        assertArrayEquals(
            hex("5B 43 01 39 38 37 36 35 34 33 32 31 30 00*7 FF"),
            frames[0],
        )
        // Sub 03: "+91".
        assertArrayEquals(
            hex("5B 43 03 2B 39 31 00*14 FF"),
            frames[1],
        )
        // Sub 02: "Bartholomew Fitzg".
        assertArrayEquals(
            hex("5B 43 02 42 61 72 74 68 6F 6C 6F 6D 65 77 20 46 69 74 7A 67 FF"),
            frames[2],
        )
    }

    @Test
    fun `jupiter driver caller frames are the same three frames`() {
        val frames = JupiterDriver(VehicleModel.JUPITER_125)
            .buildCallerFrames("9876543210", "+91", "Bartholomew Fitzgerald-Smythe")
        assertEquals(3, frames.size)
        assertArrayEquals(hex("5B 43 01 39 38 37 36 35 34 33 32 31 30 00*7 FF"), frames[0])
        assertArrayEquals(hex("5B 43 03 2B 39 31 00*14 FF"), frames[1])
        assertArrayEquals(
            hex("5B 43 02 42 61 72 74 68 6F 6C 6F 6D 65 77 20 46 69 74 7A 67 FF"),
            frames[2],
        )
    }

    @Test
    fun `a long number is cut at seventeen digits`() {
        val frames = ClusterFrames.callerFrames("12345678901234567890", null, null)
        assertEquals(1, frames.size)
        assertArrayEquals(
            hex("5B 43 01 31 32 33 34 35 36 37 38 39 30 31 32 33 34 35 36 37 FF"),
            frames[0],
        )
    }

    @Test
    fun `non-ascii name stays 21 bytes with FF at 20, the frame does not grow`() {
        // Pins existing behaviour, contrary to the KDoc on callerFrames (which
        // says non-ASCII text makes the packet longer and the terminator late):
        // sixteen ASCII letters plus e-acute is 18 UTF-8 bytes, the truncation
        // backs off the split character, and byte 19 is left zero.
        val frames = ClusterFrames.callerFrames(null, null, "ABCDEFGHIJKLMNOP\u00E9")
        assertEquals(1, frames.size)
        assertArrayEquals(
            hex("5B 43 02 41 42 43 44 45 46 47 48 49 4A 4B 4C 4D 4E 4F 50 00 FF"),
            frames[0],
        )
    }

    @Test
    fun `caller frames do not sanitise text`() {
        // Pins existing behaviour: unlike PacketBuilder.callerInfo, a slash
        // and a full stop go out raw. "A/B." = 41 2F 42 2E.
        val frames = ClusterFrames.callerFrames(null, null, "A/B.")
        assertArrayEquals(hex("5B 43 02 41 2F 42 2E 00*13 FF"), frames[0])
    }

    @Test
    fun `blank and null caller parts are skipped`() {
        assertEquals(0, ClusterFrames.callerFrames(null, " ", "").size)
        val onlyCode = ClusterFrames.callerFrames("  ", "+91", null)
        assertEquals(1, onlyCode.size)
        assertArrayEquals(hex("5B 43 03 2B 39 31 00*14 FF"), onlyCode[0])
    }
}
