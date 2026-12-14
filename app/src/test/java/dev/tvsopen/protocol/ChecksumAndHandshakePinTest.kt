// Characterisation tests for Checksum (Constants.kt) and Challenge /
// HandshakeKey (Handshake.kt).
//
// Checksum vectors were worked out by hand from `255 - (sum % 256)`. The AES
// known-answer vectors were produced with an independent implementation
// (`openssl enc -aes-128-ctr`, key and IV as below, plaintext = the IV), not
// by calling the code under test.

package dev.tvsopen.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ChecksumAndHandshakePinTest {

    /** `"5B 4A 00*3 FF"` style literal; `XX*n` repeats a byte n times. */
    private fun hex(s: String): ByteArray =
        s.trim().split(Regex("\\s+")).flatMap { tok ->
            val parts = tok.split("*")
            val b = parts[0].toInt(16).toByte()
            List(if (parts.size == 2) parts[1].toInt() else 1) { b }
        }.toByteArray()

    // A date broken into fields is the point of the helper; call sites
    // pass calendar components directly.
    @Suppress("LongParameterList")
    private fun utc(y: Int, mo: Int, d: Int, h24: Int, mi: Int, s: Int): Calendar =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(y, mo - 1, d, h24, mi, s)
        }

    // ---- Checksum.compute -------------------------------------------------

    @Test
    fun `compute sums all but the last two bytes by default`() {
        // 0x5B + 0x4A = 0xA5 = 165; 255 - 165 = 90 = 0x5A. The trailing 77 88
        // are outside the default range and must not contribute.
        assertEquals(0x5A.toByte(), Checksum.compute(hex("5B 4A 77 88")))
    }

    @Test
    fun `compute of an all-zero frame is 0xFF`() {
        assertEquals(0xFF.toByte(), Checksum.compute(hex("00*20")))
    }

    @Test
    fun `compute wraps the sum modulo 256`() {
        // 0x80 + 0x80 = 256 -> 0 -> 0xFF.
        assertEquals(0xFF.toByte(), Checksum.compute(hex("80 80 00 00")))
        // 0xFF + 0xFF + 0x03 = 513 -> 1 -> 0xFE.
        assertEquals(0xFE.toByte(), Checksum.compute(hex("FF FF 03 00 00")))
    }

    @Test
    fun `compute is zero when the covered bytes sum to 255`() {
        assertEquals(0x00.toByte(), Checksum.compute(hex("FF 00 12 34")))
        assertEquals(0x00.toByte(), Checksum.compute(hex("F0 0F 12 34")))
    }

    @Test
    fun `compute honours an explicit upTo`() {
        // 1 + 2 + 3 + 4 = 10 -> 245 = 0xF5.
        assertEquals(0xF5.toByte(), Checksum.compute(hex("01 02 03 04"), upTo = 4))
        // 1 only -> 254 = 0xFE.
        assertEquals(0xFE.toByte(), Checksum.compute(hex("01 02 03 04"), upTo = 1))
        assertEquals(0xFF.toByte(), Checksum.compute(hex("01 02 03 04"), upTo = 0))
    }

    @Test
    fun `compute over arrays shorter than three bytes covers nothing`() {
        // Pins existing behaviour: default upTo is size - 2, so it is 0 or
        // negative here and the loop body never runs.
        assertEquals(0xFF.toByte(), Checksum.compute(hex("7F 7F")))
        assertEquals(0xFF.toByte(), Checksum.compute(hex("7F")))
        assertEquals(0xFF.toByte(), Checksum.compute(ByteArray(0)))
    }

    // ---- Checksum.apply ---------------------------------------------------

    @Test
    fun `apply writes the penultimate byte and leaves the rest alone`() {
        // Sum of bytes 0..17: 0x5A + 0x10 + 0x28 = 0x92 = 146 -> 109 = 0x6D.
        // Byte 18 starts as 0xEE to show it is overwritten, not summed.
        val b = hex("5A 10 28 00*15 EE FF")
        Checksum.apply(b)
        assertArrayEquals(hex("5A 10 28 00*15 6D FF"), b)
    }

    @Test
    fun `apply on a three-byte array covers only the first byte`() {
        // 0x10 = 16 -> 239 = 0xEF.
        val b = hex("10 00 FF")
        Checksum.apply(b)
        assertArrayEquals(hex("10 EF FF"), b)
    }

    @Test
    fun `apply leaves arrays shorter than three bytes untouched`() {
        val two = hex("12 34")
        Checksum.apply(two)
        assertArrayEquals(hex("12 34"), two)
        val one = hex("12")
        Checksum.apply(one)
        assertArrayEquals(hex("12"), one)
    }

    @Test
    fun `apply is idempotent`() {
        val b = hex("5B 4A 34 78 41 00*13 00 FF")
        Checksum.apply(b)
        val once = b.copyOf()
        Checksum.apply(b)
        assertArrayEquals(once, b)
    }

    // ---- Jupiter keepalive checksum --------------------------------------

    @Test
    fun `jupiter-shaped keepalive checksum is 0x0C for this fixed clock`() {
        // The body JupiterDriver.buildPing builds, with a fixed calendar
        // (buildPing itself takes none). 2026-10-13 13:35:07 UTC, signal 3,
        // battery 4, overspeed 120, 25 C, network 4.
        //
        // Sum of bytes 0..17:
        //   5B+4A=165, +34=217, +78=337, +41=402, +00, +01=403, +23=438,
        //   +07=445, +01=446, +00, +04=450, +0D=463, +0A=473, +1A=499
        //   499 % 256 = 243; 255 - 243 = 12 = 0x0C.
        val ping = Keepalive.build(
            state = DashState(0, batteryBars = 4, signalBars = 3),
            overspeedLimitKph = 120,
            ambientTempC = 25,
            ambientUnknownByte = 40,
            byte5 = 0,
            networkCode = 0x04,
            calendar = utc(2026, 10, 13, 13, 35, 7),
        )
        assertArrayEquals(
            hex("5B 4A 34 78 41 00 01 23 07 01 00 04 0D 0A 1A 00 00 00 00 FF"),
            ping,
        )
        Checksum.apply(ping)
        assertArrayEquals(
            hex("5B 4A 34 78 41 00 01 23 07 01 00 04 0D 0A 1A 00 00 00 0C FF"),
            ping,
        )
    }

    @Test
    fun `jupiter driver ping bytes 0 to 18 always sum to 0xFF modulo 256`() {
        // JupiterDriver.buildPing reads the wall clock and cannot be given a
        // Calendar, so the checksum byte itself has no fixed literal. The
        // invariant does: sum(0..17) + (255 - sum % 256) == 255 (mod 256),
        // whatever the clock bytes are. This is what ties the driver's inline
        // formula to Checksum.apply.
        val ping = JupiterDriver(VehicleModel.JUPITER_125).buildPing(
            DashState(0, batteryBars = 4, signalBars = 3, temperatureC = 25, temperatureKnown = true),
        )!!
        assertEquals(20, ping.size)
        var sum = 0
        for (i in 0..18) sum += ping[i].toInt() and 0xFF
        assertEquals(0xFF, sum % 256)
        // The clock-independent bytes, as literals.
        assertEquals(0x5B, ping[0].toInt() and 0xFF)
        assertEquals(0x4A, ping[1].toInt() and 0xFF)
        assertEquals(0x34, ping[2].toInt() and 0xFF)
        assertEquals(0x78, ping[3].toInt() and 0xFF)
        assertEquals(0x41, ping[4].toInt() and 0xFF)
        assertEquals(0x00, ping[5].toInt() and 0xFF)
        assertEquals(0x04, ping[11].toInt() and 0xFF)
        assertEquals(0xFF, ping[19].toInt() and 0xFF)
    }

    @Test
    fun `ntorq driver ping leaves byte 18 zero`() {
        val ping = NtorqDriver().buildPing(DashState(0, batteryBars = 4, signalBars = 3))!!
        assertEquals(0x00, ping[18].toInt() and 0xFF)
    }

    // ---- Challenge.isChallenge -------------------------------------------

    @Test
    fun `isChallenge accepts 0x9A and 0x9B leads with id 0xF2`() {
        assertTrue(Challenge.isChallenge(hex("9A F2 00*17 FF")))
        assertTrue(Challenge.isChallenge(hex("9B F2 00*17 FF")))
    }

    @Test
    fun `isChallenge rejects other leads and other ids`() {
        assertFalse(Challenge.isChallenge(hex("5A F2 00*17 FF")))
        assertFalse(Challenge.isChallenge(hex("5B F2 00*17 FF")))
        assertFalse(Challenge.isChallenge(hex("9B F1 00*17 FF")))
        assertFalse(Challenge.isChallenge(hex("9A 10 00*17 FF")))
    }

    @Test
    fun `isChallenge rejects frames shorter than two bytes`() {
        assertFalse(Challenge.isChallenge(ByteArray(0)))
        assertFalse(Challenge.isChallenge(hex("9B")))
    }

    @Test
    fun `isChallenge accepts a bare two-byte header with no payload or terminator`() {
        // Pins existing behaviour: only the two header bytes are inspected.
        assertTrue(Challenge.isChallenge(hex("9B F2")))
        assertTrue(Challenge.isChallenge(hex("9A F2 00*17 00")))
    }

    // ---- Challenge.buildResponse known answers ---------------------------

    private val challenge =
        "9B F2 A1 B2 C3 D4 E5 F6 07 18 29 3A 4B 5C 6D 7E 8F 90 00 FF"

    @Test
    fun `official key known answer`() {
        // openssl enc -aes-128-ctr -K 7AA3204D161DB525F4EB204FBCD73DD4
        //   -iv A1B2C3D4E5F60718293A4B5C6D7E8F90, plaintext = the IV.
        assertArrayEquals(
            hex("9A F1 A4 64 31 CB C7 11 85 FD 36 B1 88 77 9E C1 09 CB 00 FF"),
            Challenge.buildResponse(hex(challenge), HandshakeKey.OFFICIAL),
        )
    }

    @Test
    fun `default key is the official key`() {
        assertArrayEquals(
            hex("9A F1 A4 64 31 CB C7 11 85 FD 36 B1 88 77 9E C1 09 CB 00 FF"),
            Challenge.buildResponse(hex(challenge)),
        )
        assertArrayEquals(
            hex("9A F1 A4 64 31 CB C7 11 85 FD 36 B1 88 77 9E C1 09 CB 00 FF"),
            NtorqDriver().buildChallengeResponse(hex(challenge)),
        )
    }

    @Test
    fun `jupiter companion key known answer`() {
        // Same command with -K 7AA3204D161DB533F4EB204FBCD73DD4.
        assertArrayEquals(
            hex("9A F1 9E 2E 72 89 AA CD 7F C5 F2 62 34 11 B6 DD 2C 76 00 FF"),
            Challenge.buildResponse(hex(challenge), HandshakeKey.JUPITER_COMPANION),
        )
    }

    @Test
    fun `second known answer with a counting challenge`() {
        // IV 000102030405060708090A0B0C0D0E0F, both keys.
        val counting = hex("9A F2 00 01 02 03 04 05 06 07 08 09 0A 0B 0C 0D 0E 0F 00 FF")
        assertArrayEquals(
            hex("9A F1 29 3D 16 3D 02 86 34 2A 38 96 88 7F DE 49 69 15 00 FF"),
            Challenge.buildResponse(counting, HandshakeKey.OFFICIAL),
        )
        assertArrayEquals(
            hex("9A F1 A6 44 EA 4E D9 4E 9A 3A 7B 19 1C 67 98 9A 25 BA 00 FF"),
            Challenge.buildResponse(counting, HandshakeKey.JUPITER_COMPANION),
        )
    }

    @Test
    fun `response lead is 0x9A whichever lead the challenge carried`() {
        val nineA = hex("9A F2 A1 B2 C3 D4 E5 F6 07 18 29 3A 4B 5C 6D 7E 8F 90 00 FF")
        assertArrayEquals(
            hex("9A F1 A4 64 31 CB C7 11 85 FD 36 B1 88 77 9E C1 09 CB 00 FF"),
            Challenge.buildResponse(nineA),
        )
    }

    @Test
    fun `challenge bytes 18 and 19 do not affect the response`() {
        // Pins existing behaviour: only bytes 2..17 are read; the response
        // always has 00 at 18 and FF at 19.
        val odd = hex("9B F2 A1 B2 C3 D4 E5 F6 07 18 29 3A 4B 5C 6D 7E 8F 90 77 12")
        assertArrayEquals(
            hex("9A F1 A4 64 31 CB C7 11 85 FD 36 B1 88 77 9E C1 09 CB 00 FF"),
            Challenge.buildResponse(odd),
        )
    }

    @Test
    fun `an 18-byte challenge with no trailer still gets a 20-byte response`() {
        // Pins existing behaviour: header + 16 payload bytes is enough.
        val bare = hex("9B F2 A1 B2 C3 D4 E5 F6 07 18 29 3A 4B 5C 6D 7E 8F 90")
        assertArrayEquals(
            hex("9A F1 A4 64 31 CB C7 11 85 FD 36 B1 88 77 9E C1 09 CB 00 FF"),
            Challenge.buildResponse(bare),
        )
    }

    @Test
    fun `a challenge with fewer than sixteen payload bytes gets no response`() {
        assertNull(Challenge.buildResponse(hex("9B F2 A1 B2 C3 D4 E5 F6 07 18 29 3A 4B 5C 6D 7E 8F")))
        assertNull(Challenge.buildResponse(hex("9B F2")))
        assertNull(Challenge.buildResponse(hex("9B")))
    }

    @Test
    fun `a key of the wrong length gets no response instead of throwing`() {
        assertNull(Challenge.buildResponse(hex(challenge), hex("01 02 03 04 05")))
        assertNull(Challenge.buildResponse(hex(challenge), ByteArray(0)))
    }

    @Test
    fun `handshake keys are these sixteen bytes`() {
        assertArrayEquals(
            hex("7A A3 20 4D 16 1D B5 25 F4 EB 20 4F BC D7 3D D4"),
            HandshakeKey.OFFICIAL,
        )
        assertArrayEquals(
            hex("7A A3 20 4D 16 1D B5 33 F4 EB 20 4F BC D7 3D D4"),
            HandshakeKey.JUPITER_COMPANION,
        )
    }

    @Test
    fun `challenge constants`() {
        assertEquals(0x9A, Challenge.START_9A)
        assertEquals(0x9B, Challenge.START_9B)
        assertEquals(0xF1, Challenge.F1_RESPONSE)
        assertEquals(0xF2, Challenge.F2_CHALLENGE)
        assertEquals(0x40, Challenge.INITIATE_REQUEST)
        assertEquals(0x50, Challenge.SEND_RESPONSE)
        assertEquals(0xFF.toByte(), Challenge.POSTFIX)
    }
}
