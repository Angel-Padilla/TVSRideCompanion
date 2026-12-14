// Characterisation tests for the inbound layouts that had no per-offset test:
// Ntorq SM2 / SM3 / SM4 / CALIBRATION / WIFI_PASSWORD / music + ack, and the
// Jupiter SERVICE and ENGINE tables, plus DecodedFrame's lookup and equality.
//
// These pin what the code does today so a refactor of the layout tables can be
// shown to be byte-for-byte neutral. Every expected value is a literal.
//
// The body of every test frame is `index + 0x20` at indices 2..18, so a field
// read from the wrong offset shows up as the wrong literal rather than as a
// coincidentally equal one.

package dev.tvsopen.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InboundLayoutPinTest {

    private fun hex(s: String): ByteArray =
        s.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    /** `lead id 22 23 24 ... 32 FF`: byte i carries 0x20 + i for i in 2..18. */
    private fun frame(lead: String, id: String): ByteArray =
        hex("$lead $id 22 23 24 25 26 27 28 29 2A 2B 2C 2D 2E 2F 30 31 32 FF")

    private val ntorq = NtorqDriver()
    private val jupiter = JupiterDriver(VehicleModel.JUPITER_125)

    // ---- Ntorq SM2 (0x11) -------------------------------------------------

    @Test
    fun `ntorq SM2 decodes every declared offset`() {
        val f = ntorq.decode(frame("5A", "11"))!!
        assertEquals(0x5A, f.startId)
        assertEquals(0x11, f.dataId)
        assertEquals(0x5AL, f.field(Field.START_BYTE))
        assertEquals(0x11L, f.field(Field.DATA_ID))
        assertEquals(0x22L, f.field(Field.FUEL_SENSOR))
        assertEquals(0x23L, f.field(Field.VEHICLE_STATE))
        assertEquals(0x24L, f.field(Field.SERVICE_REMINDER))
        assertEquals(0x26L, f.field(Field.VEHICLE_STATE_1))
        assertEquals(0x27L, f.field(Field.SOFTWARE_VERSION))
        assertEquals(0x28L, f.field(Field.MIL_BLINK_CODE))
        assertEquals(0x29L, f.field(Field.VEHICLE_MODEL))
        assertEquals(0x2AL, f.field(Field.VEHICLE_DIAGNOSTICS))
        assertEquals(0x2BL, f.field(Field.ISG_BLINK_CODE))
        assertEquals(0x2CL, f.field(Field.TURN_INDICATOR_STATUS))
        assertEquals(0x2DL, f.field(Field.CONNECTOR_STATUS))
        assertEquals(0xFFL, f.field(Field.END_BYTE))
    }

    @Test
    fun `ntorq SM2 exposes exactly these offsets and skips 5 and 14 to 18`() {
        val f = ntorq.decode(frame("5A", "11"))!!
        assertEquals(listOf(0, 1, 2, 3, 4, 6, 7, 8, 9, 10, 11, 12, 13, 19), f.values.keys.toList())
        assertEquals(f.values.keys.toList(), f.fields.keys.toList())
        // Pins existing behaviour: Ntorq SM2 has no theme / screenshot fields.
        assertNull(f.field(Field.VEHICLE_MODE))
        assertNull(f.field(Field.VEHICLE_STATE_2))
    }

    // ---- Ntorq SM3 (0x19) -------------------------------------------------

    @Test
    fun `ntorq SM3 decodes every declared offset big-endian`() {
        val f = ntorq.decode(frame("5A", "19"))!!
        assertEquals(0x19, f.dataId)
        assertEquals(0x222324L, f.field(Field.ISS_DURATION))
        assertEquals(0x25L, f.field(Field.OTA_STATUS))
        assertEquals(0x28L, f.field(Field.AVERAGE_FUEL_ECONOMY))
        assertEquals(0x29L, f.field(Field.INSTANTANEOUS_FUEL_ECONOMY))
        assertEquals(0x2B2CL, f.field(Field.DISTANCE_TO_EMPTY))
        assertEquals(0x2F3031L, f.field(Field.ISS_COUNT))
        assertEquals(0xFFL, f.field(Field.END_BYTE))
        assertEquals(listOf(0, 1, 2, 5, 8, 9, 11, 15, 19), f.values.keys.toList())
    }

    // ---- Ntorq SM4 (0x18) -------------------------------------------------

    @Test
    fun `ntorq SM4 decodes every declared offset big-endian`() {
        val f = ntorq.decode(frame("5A", "18"))!!
        assertEquals(0x18, f.dataId)
        assertEquals(0x22L, f.field(Field.ENGINE_LOAD))
        assertEquals(0x2324L, f.field(Field.ACCUMULATED_FUEL_INJECTION_TIME))
        assertEquals(0x26L, f.field(Field.BAROMETRIC_PRESSURE))
        assertEquals(0x27L, f.field(Field.INTAKE_AIR_TEMPRATURE))
        assertEquals(0x28L, f.field(Field.ENGINE_TEMPRATURE))
        assertEquals(0x292AL, f.field(Field.FUEL_INJECTION_TIME))
        assertEquals(0x2BL, f.field(Field.BATTERY_VOLTAGE))
        assertEquals(0x2C2DL, f.field(Field.ENGINE_RUNNING_TIME))
        assertEquals(0x2E2FL, f.field(Field.DISTANCE_TRAVELED))
        assertEquals(0x3031L, f.field(Field.FUEL_INJECTION_VOLUME))
        assertEquals(0x32L, f.field(Field.RESERVED))
        assertEquals(0xFFL, f.field(Field.END_BYTE))
        assertEquals(listOf(0, 1, 2, 3, 6, 7, 8, 9, 11, 12, 14, 16, 18, 19), f.values.keys.toList())
    }

    @Test
    fun `ntorq SM4 has no manifold pressure and byte 9 is fuel injection time, unlike jupiter`() {
        // Pins existing behaviour: the two families disagree about 0x18 bytes 5 and 9-10.
        val f = ntorq.decode(frame("5A", "18"))!!
        assertNull(f.field(Field.MANIFOLD_AIR_PRESSURE))
        assertEquals(Field.FUEL_INJECTION_TIME, f.fields[9])
    }

    // ---- Ntorq CALIBRATION (0x37) ----------------------------------------

    @Test
    fun `ntorq calibration response decodes every declared offset`() {
        val f = ntorq.decode(frame("5A", "37"))!!
        assertEquals(0x37, f.dataId)
        assertEquals(0x37L, f.field(Field.DATA_ID))
        assertEquals(0x22L, f.field(Field.CALIBRATION_COMMAND))
        assertEquals(0x23L, f.field(Field.CALIBRATION_ID))
        assertEquals(0x24L, f.field(Field.DATA_LENGTH))
        assertEquals(0x25L, f.field(Field.CALIBRATION_DATA_1))
        assertEquals(0x26L, f.field(Field.CALIBRATION_DATA_2))
        assertEquals(0x27L, f.field(Field.CALIBRATION_DATA_3))
        assertEquals(0x28L, f.field(Field.CALIBRATION_DATA_4))
        assertEquals(0x29L, f.field(Field.CHECKSUM))
        assertEquals(0xFFL, f.field(Field.END_BYTE))
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 19), f.values.keys.toList())
    }

    @Test
    fun `calibration checksum field is byte 9 and is surfaced, not validated`() {
        // Pins existing behaviour: 0x29 is not a valid checksum of anything in
        // this frame, and the frame decodes regardless.
        val f = ntorq.decode(frame("5A", "37"))!!
        assertEquals(Field.CHECKSUM, f.fields[9])
        assertNull(f.fields[18])
    }

    // ---- Ntorq WIFI_PASSWORD (0x29) --------------------------------------

    @Test
    fun `ntorq wifi password decodes sixteen single bytes and a checksum at 18`() {
        val f = ntorq.decode(frame("5A", "29"))!!
        assertEquals(0x29, f.dataId)
        assertEquals(0x22L, f.field(Field.BYTE_1))
        assertEquals(0x23L, f.field(Field.BYTE_2))
        assertEquals(0x24L, f.field(Field.BYTE_3))
        assertEquals(0x25L, f.field(Field.BYTE_4))
        assertEquals(0x26L, f.field(Field.BYTE_5))
        assertEquals(0x27L, f.field(Field.BYTE_6))
        assertEquals(0x28L, f.field(Field.BYTE_7))
        assertEquals(0x29L, f.field(Field.BYTE_8))
        assertEquals(0x2AL, f.field(Field.BYTE_9))
        assertEquals(0x2BL, f.field(Field.BYTE_10))
        assertEquals(0x2CL, f.field(Field.BYTE_11))
        assertEquals(0x2DL, f.field(Field.BYTE_12))
        assertEquals(0x2EL, f.field(Field.BYTE_13))
        assertEquals(0x2FL, f.field(Field.BYTE_14))
        assertEquals(0x30L, f.field(Field.BYTE_15))
        assertEquals(0x31L, f.field(Field.BYTE_16))
        assertEquals(0x32L, f.field(Field.CHECKSUM))
        assertEquals(0xFFL, f.field(Field.END_BYTE))
        assertEquals((0..19).toList(), f.values.keys.toList())
    }

    // ---- Ntorq music (0x6B) and its ack (0x54) ---------------------------

    @Test
    fun `ntorq music frame decodes command at 2 and reserved at 3`() {
        val f = ntorq.decode(frame("5A", "6B"))!!
        assertEquals(0x6B, f.dataId)
        assertEquals(0x22L, f.field(Field.MUSIC_COMMAND))
        assertEquals(0x23L, f.field(Field.RESERVED))
        assertEquals(0xFFL, f.field(Field.END_BYTE))
        assertEquals(listOf(0, 1, 2, 3, 19), f.values.keys.toList())
    }

    @Test
    fun `ntorq 0x54 ack frame decodes with the same shape as music`() {
        val f = ntorq.decode(frame("5A", "54"))!!
        assertEquals(0x54, f.dataId)
        assertEquals(0x22L, f.field(Field.MUSIC_COMMAND))
        assertEquals(0x23L, f.field(Field.RESERVED))
        assertEquals(listOf(0, 1, 2, 3, 19), f.values.keys.toList())
    }

    @Test
    fun `music and ack layouts carry different frame types`() {
        assertEquals(DataFrameType.MUSIC_FRAME, NtorqFrames.forDataId(0x6B)!!.type)
        assertEquals(DataFrameType.SPEEDOMETER_DATA_5A_54_FRAME, NtorqFrames.forDataId(0x54)!!.type)
        assertEquals(DataFrameType.MUSIC_FRAME, NtorqFrames.music(isAck = false).type)
        assertEquals(0x54, NtorqFrames.music(isAck = true).dataId)
    }

    @Test
    fun `ntorq dispatch table is these eight data ids in this order`() {
        assertEquals(
            listOf(0x10, 0x11, 0x19, 0x18, 0x37, 0x6B, 0x29, 0x54),
            NtorqFrames.all.map { it.dataId },
        )
        assertNull(NtorqFrames.forDataId(0x16))
    }

    @Test
    fun `ntorq layouts also decode under a 0x9B lead`() {
        val f = ntorq.decode(frame("9B", "11"))!!
        assertEquals(0x9B, f.startId)
        assertEquals(0x23L, f.field(Field.VEHICLE_STATE))
    }

    @Test
    fun `layout decode accepts a 0x5B lead that the ntorq driver refuses`() {
        // Pins existing behaviour: FrameLayout.decode is more permissive than
        // NtorqDriver.acceptsStartId, so the gate lives in the driver only.
        val raw = frame("5B", "11")
        val direct = NtorqFrames.SM2.decode(raw)!!
        assertEquals(0x5B, direct.startId)
        assertEquals(0x22L, direct.field(Field.FUEL_SENSOR))

        val viaDriver = ntorq.decode(raw)!!
        assertNull(viaDriver.field(Field.FUEL_SENSOR))
        assertEquals(listOf(0, 1), viaDriver.values.keys.toList())
    }

    @Test
    fun `layout decode rejects 0x9A, a mismatched id, a bad terminator and a 19-byte frame`() {
        assertNull(NtorqFrames.SM2.decode(frame("9A", "11")))
        assertNull(NtorqFrames.SM2.decode(frame("5A", "10")))
        assertNull(NtorqFrames.SM2.decode(hex("5A 11 22 23 24 25 26 27 28 29 2A 2B 2C 2D 2E 2F 30 31 32 FE")))
        assertNull(NtorqFrames.SM2.decode(hex("5A 11 22 23 24 25 26 27 28 29 2A 2B 2C 2D 2E 2F 30 31 FF")))
    }

    // ---- Jupiter SERVICE (0x11) ------------------------------------------

    @Test
    fun `jupiter SERVICE decodes every declared offset`() {
        val f = jupiter.decode(frame("5A", "11"))!!
        assertEquals(0x11, f.dataId)
        assertEquals(0x22L, f.field(Field.FUEL_SENSOR))
        assertEquals(0x23L, f.field(Field.VEHICLE_STATE_1))
        assertEquals(0x24L, f.field(Field.SERVICE_REMINDER))
        assertEquals(0x26L, f.field(Field.VEHICLE_STATE_2))
        assertEquals(0x27L, f.field(Field.SOFTWARE_VERSION))
        assertEquals(0x28L, f.field(Field.MIL_BLINK_CODE))
        assertEquals(0x29L, f.field(Field.VEHICLE_MODEL))
        assertEquals(0x2AL, f.field(Field.VEHICLE_DIAGNOSTICS))
        assertEquals(0x2BL, f.field(Field.ISG_BLINK_CODE))
        assertEquals(0x2CL, f.field(Field.TURN_INDICATOR_STATUS))
        assertEquals(0x2DL, f.field(Field.CONNECTOR_STATUS))
        assertEquals(0x2EL, f.field(Field.VEHICLE_MODE))
        assertEquals(0x31L, f.field(Field.CAPTURE_SCREENSHOT))
        assertEquals(0xFFL, f.field(Field.END_BYTE))
        assertEquals(
            listOf(0, 1, 2, 3, 4, 6, 7, 8, 9, 10, 11, 12, 13, 14, 17, 19),
            f.values.keys.toList(),
        )
    }

    @Test
    fun `the same 0x11 frame names bytes 3 and 6 differently per family`() {
        // Pins existing behaviour: Ntorq calls byte 3 VEHICLE_STATE and byte 6
        // VEHICLE_STATE_1; Jupiter calls byte 3 VEHICLE_STATE_1 and byte 6
        // VEHICLE_STATE_2. So field(VEHICLE_STATE_1) reads a different byte.
        val raw = frame("5A", "11")
        val n = ntorq.decode(raw)!!
        val j = jupiter.decode(raw)!!
        assertEquals(0x26L, n.field(Field.VEHICLE_STATE_1))
        assertEquals(0x23L, j.field(Field.VEHICLE_STATE_1))
        assertNull(j.field(Field.VEHICLE_STATE))
        assertNotEquals(n, j)
    }

    // ---- Jupiter ENGINE (0x18) and the duplicated field -------------------

    @Test
    fun `jupiter ENGINE decodes every declared offset`() {
        val f = jupiter.decode(frame("5A", "18"))!!
        assertEquals(0x22L, f.field(Field.ENGINE_LOAD))
        assertEquals(0x2324L, f.field(Field.ACCUMULATED_FUEL_INJECTION_TIME))
        assertEquals(0x25L, f.field(Field.MANIFOLD_AIR_PRESSURE))
        assertEquals(0x27L, f.field(Field.INTAKE_AIR_TEMPRATURE))
        assertEquals(0x28L, f.field(Field.ENGINE_TEMPRATURE))
        assertEquals(0x2BL, f.field(Field.BATTERY_VOLTAGE))
        assertEquals(0x2C2DL, f.field(Field.ENGINE_RUNNING_TIME))
        assertEquals(0x2E2FL, f.field(Field.DISTANCE_TRAVELED))
        assertEquals(0x3031L, f.field(Field.FUEL_INJECTION_VOLUME))
        assertEquals(listOf(0, 1, 2, 3, 5, 6, 7, 8, 9, 11, 12, 14, 16, 19), f.values.keys.toList())
    }

    @Test
    fun `a field declared twice resolves to the first declared offset`() {
        // Pins existing behaviour: Jupiter ENGINE declares BAROMETRIC_PRESSURE
        // at byte 6 (1 byte) and at bytes 9-10 (2 bytes). field() returns the
        // byte-6 value; the 16-bit reading is reachable only through values[9].
        val f = jupiter.decode(frame("5A", "18"))!!
        assertEquals(0x26L, f.field(Field.BAROMETRIC_PRESSURE))
        assertEquals(Field.BAROMETRIC_PRESSURE, f.fields[6])
        assertEquals(Field.BAROMETRIC_PRESSURE, f.fields[9])
        assertEquals(0x26L, f.values[6])
        assertEquals(0x292AL, f.values[9])
        assertNull(f.field(Field.FUEL_INJECTION_TIME))
    }

    @Test
    fun `field lookup follows map iteration order, not the lowest offset`() {
        // Pins existing behaviour: with a hand-built frame whose maps list
        // offset 9 first, field() returns the offset-9 value.
        val f = DecodedFrame(
            startId = 0x5A,
            dataId = 0x18,
            fields = linkedMapOf(9 to Field.BAROMETRIC_PRESSURE, 6 to Field.BAROMETRIC_PRESSURE),
            values = linkedMapOf(9 to 0x292AL, 6 to 0x26L),
            raw = ByteArray(0),
        )
        assertEquals(0x292AL, f.field(Field.BAROMETRIC_PRESSURE))
    }

    @Test
    fun `field lookup is null when the name is absent or the value is missing`() {
        val f = DecodedFrame(
            startId = 0x5A,
            dataId = 0x10,
            fields = mapOf(2 to Field.SPEED, 6 to Field.FUEL_LEVEL),
            values = mapOf(2 to 40L),
            raw = ByteArray(0),
        )
        assertEquals(40L, f.field(Field.SPEED))
        assertNull(f.field(Field.FUEL_LEVEL))
        assertNull(f.field(Field.ODOMETER))
        assertNull(DecodedFrame.IGNITION_OFF.field(Field.SPEED))
    }

    // ---- DecodedFrame equality -------------------------------------------

    @Test
    fun `equals and hashCode ignore raw`() {
        val a = DecodedFrame(0x5A, 0x10, mapOf(2 to Field.SPEED), mapOf(2 to 40L), hex("01 02 03"))
        val b = DecodedFrame(0x5A, 0x10, mapOf(2 to Field.SPEED), mapOf(2 to 40L), hex("FF"))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertTrue(a == b)
    }

    @Test
    fun `equals distinguishes start id, data id, fields and values`() {
        val raw = ByteArray(0)
        val base = DecodedFrame(0x5A, 0x10, mapOf(2 to Field.SPEED), mapOf(2 to 40L), raw)
        assertNotEquals(base, DecodedFrame(0x9B, 0x10, mapOf(2 to Field.SPEED), mapOf(2 to 40L), raw))
        assertNotEquals(base, DecodedFrame(0x5A, 0x11, mapOf(2 to Field.SPEED), mapOf(2 to 40L), raw))
        assertNotEquals(base, DecodedFrame(0x5A, 0x10, mapOf(2 to Field.TOP_SPEED), mapOf(2 to 40L), raw))
        assertNotEquals(base, DecodedFrame(0x5A, 0x10, mapOf(2 to Field.SPEED), mapOf(2 to 41L), raw))
        assertFalse(base.equals(null))
        assertFalse(base.equals("5A 10"))
    }

    @Test
    fun `two frames that differ only in an undecoded byte compare equal`() {
        // Pins existing behaviour: SM2 does not decode byte 5, and equality
        // ignores raw, so a change confined to byte 5 is invisible to ==.
        val a = ntorq.decode(hex("5A 11 22 23 24 25 26 27 28 29 2A 2B 2C 2D 2E 2F 30 31 32 FF"))!!
        val b = ntorq.decode(hex("5A 11 22 23 24 99 26 27 28 29 2A 2B 2C 2D 2E 2F 30 31 32 FF"))!!
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertFalse(a.raw.contentEquals(b.raw))
    }

    @Test
    fun `ignition-off sentinel is all zero and hashes to zero`() {
        val off = DecodedFrame.IGNITION_OFF
        assertEquals(0, off.startId)
        assertEquals(0, off.dataId)
        assertEquals(0, off.fields.size)
        assertEquals(0, off.values.size)
        assertEquals(0, off.raw.size)
        assertEquals(0, off.hashCode())
        assertEquals(off, DecodedFrame(0, 0, emptyMap(), emptyMap(), hex("5A 10")))
    }

    @Test
    fun `decoded frame keeps the caller's raw array by reference`() {
        // Pins existing behaviour: no defensive copy.
        val raw = frame("5A", "11")
        val f = ntorq.decode(raw)!!
        assertNotNull(f)
        assertTrue(f.raw === raw)
    }
}
