// The Ntorq 150 TFT scrambles bytes 2..18 of every frame with 0xEA. The wire
// frames below were captured from that cluster on 2026-12-14; the plain forms
// are what the official app logged for the same frames after unscrambling.

package dev.tvsopen.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameCodecTest {

    private fun hex(s: String): ByteArray =
        s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    private val tft = FrameCodec.Ntorq150Tft

    private val wire10 = hex("5A 10 EA EA 8E 21 FC F7 9A B0 EA E3 EA D7 EA EA EA EA C9 FF")
    private val plain10 = hex("5A 10 00 00 64 CB 16 1D 70 5A 00 09 00 3D 00 00 00 00 23 FF")
    private val wire12 = hex("5A 12 EA EA EA EA EA EA EA EA EA EA EA EA EA EA EA EA 79 FF")
    private val plain12 = hex("5A 12 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 93 FF")

    @Test
    fun `captured TFT frames unscramble to what the official app logged`() {
        assertArrayEquals(plain10, tft.fromWire(wire10))
        assertArrayEquals(plain12, tft.fromWire(wire12))
    }

    @Test
    fun `unscrambled TFT frames carry a valid checksum and scrambled ones do not`() {
        assertTrue(tft.checksumValid(plain10))
        assertTrue(tft.checksumValid(plain12))
        assertFalse(tft.checksumValid(wire10))
    }

    @Test
    fun `outbound scrambling leaves start byte, data id and terminator alone`() {
        // The official app's plain keepalive from the same session.
        val keepalive = hex("5B 4A 22 FF 00 00 07 2B 2F 01 00 00 0E 0C 1A 00 01 00 FF FF")
        val wire = tft.toWire(keepalive)
        assertArrayEquals(
            hex("5B 4A C8 15 EA EA ED C1 C5 EB EA EA E4 E6 F0 EA EB EA 15 FF"),
            wire,
        )
        assertArrayEquals(keepalive, tft.fromWire(wire))
    }

    @Test
    fun `frames that are not 20 bytes pass through untouched`() {
        val short = hex("5A 10 01 02")
        assertSame(short, tft.toWire(short))
        assertSame(short, tft.fromWire(short))
    }

    @Test
    fun `codec does not mutate the caller's array`() {
        val copy = wire10.copyOf()
        tft.fromWire(wire10)
        assertArrayEquals(copy, wire10)
    }

    @Test
    fun `only the Ntorq 150 TFT and Ronin U368 use payload transforms`() {
        for (m in VehicleModel.entries) {
            val expected = when (m) {
                VehicleModel.NTORQ_150_TFT -> tft
                VehicleModel.RONIN_U368 -> FrameCodec.RoninU368
                else -> FrameCodec.Plain
            }
            assertSame(m.name, expected, m.frameCodec())
        }
        val f = plain10
        assertSame(f, FrameCodec.Plain.toWire(f))
        assertSame(f, FrameCodec.Plain.fromWire(f))
    }

    @Test
    fun `the TFT uses the Ntorq frame tables and reads six fuel bars from the capture`() {
        // Full tank: the dash and the official app both showed 6 of 6 bars.
        assertTrue(VehicleModel.NTORQ_150_TFT.sharesNtorqProtocol())
        val decoded = NtorqDriver(VehicleModel.NTORQ_150_TFT).decode(tft.fromWire(wire10))
        assertEquals(0x16L, decoded?.field(Field.FUEL_LEVEL))
        // 2580.3 km at capture time (the dash read 2580.4 a few minutes later,
        // see the idle frame below); the session divides by ten.
        assertEquals(25_803L, decoded?.field(Field.ODOMETER))
    }

    @Test
    fun `the TFT reads idle rpm from bytes 16 and 17, which the dash confirmed`() {
        // Engine running, dash at about 1,770 rpm.
        val idle = hex("5A 10 00 00 64 CC 16 1D 70 5A 00 09 00 3D 00 00 06 E6 36 FF")
        assertTrue(tft.checksumValid(idle))
        val tftRpm = NtorqDriver(VehicleModel.NTORQ_150_TFT).decode(idle)?.field(Field.ENGINE_RPM)
        assertEquals(1766L, tftRpm)
        // Other Ntorq-family models keep their transcribed layout.
        val sharedRpm = NtorqDriver(VehicleModel.NTORQ).decode(idle)?.field(Field.ENGINE_RPM)
        assertEquals(0xE636L, sharedRpm)
    }

    @Test
    fun `the TFT reads no trip F, since byte 16 is rpm on this cluster`() {
        // 2,300 rpm put 0x09 in byte 16, which the shared layout showed as 0.9 km.
        val revving = hex("5A 10 00 00 64 CC 16 1D 70 5A 00 09 00 3D 00 00 09 0C 00 FF")
        val tft = NtorqDriver(VehicleModel.NTORQ_150_TFT).decode(revving)
        assertEquals(null, tft?.field(Field.TRIP_F_METER))
        assertEquals(29L, tft?.field(Field.AVERAGE_SPEED))
        assertEquals(90L, tft?.field(Field.TOP_SPEED))
        assertEquals(0x090CL, tft?.field(Field.ENGINE_RPM))
    }

    @Test
    fun `the TFT 0x16 frame gives engine temperature and battery volts`() {
        // Engine running and warm: byte 8 = 109, byte 11 = 14.
        val warm = hex("5A 16 00 00 00 00 00 00 6D 00 00 0E 00 00 00 00 00 00 00 FF")
        val tft = NtorqDriver(VehicleModel.NTORQ_150_TFT).decode(warm)
        assertEquals(69L, tft?.field(Field.ENGINE_TEMPRATURE))
        assertEquals(140L, tft?.field(Field.BATTERY_VOLTAGE))
        // No other Ntorq-family model decodes 0x16.
        assertEquals(null, NtorqDriver(VehicleModel.NTORQ).decode(warm)?.field(Field.ENGINE_TEMPRATURE))
    }

    @Test
    fun `the TFT flags navigation active with 0xFF, other models keep 01`() {
        val step = NavStep(21, 50, 18000, 0, "Turn left")
        val tftFrame = NtorqDriver(VehicleModel.NTORQ_150_TFT).buildNavControl(step)
        assertEquals(0xFF, tftFrame!![11].toInt() and 0xFF)
        val off = NtorqDriver(VehicleModel.NTORQ_150_TFT).buildNavControl(step.copy(active = false))
        assertEquals(0, off!![11].toInt())
        val shared = NtorqDriver(VehicleModel.NTORQ).buildNavControl(step)
        assertEquals(1, shared!![11].toInt())
    }

    @Test
    fun `the TFT ends navigation with the official app's two frames`() {
        val end = NtorqDriver(VehicleModel.NTORQ_150_TFT).buildNavEnd()
        val expected = listOf(
            "5A 4E 00 00 00 00 00 00 00 00 01 00 00 00 00 00 00 00 00 FF",
            "5B 4F 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 FF",
        )
        assertEquals(expected, end.map { f -> f.joinToString(" ") { "%02X".format(it) } })
        assertTrue(NtorqDriver(VehicleModel.NTORQ).buildNavEnd().isEmpty())
    }

    @Test
    fun `the TFT 0x11 frame no longer claims service due or firmware 0x0`() {
        val sm2 = hex("5A 11 02 00 02 00 02 00 00 00 80 00 00 00 01 00 00 00 00 FF")
        val tft = NtorqDriver(VehicleModel.NTORQ_150_TFT).decode(sm2)
        assertEquals(null, tft?.field(Field.SERVICE_REMINDER))
        assertEquals(null, tft?.field(Field.SOFTWARE_VERSION))
        assertEquals(0x80L, tft?.field(Field.VEHICLE_DIAGNOSTICS))
        // The shared layout is unchanged for other models.
        assertEquals(2L, NtorqDriver(VehicleModel.NTORQ).decode(sm2)?.field(Field.SERVICE_REMINDER))
    }
}
