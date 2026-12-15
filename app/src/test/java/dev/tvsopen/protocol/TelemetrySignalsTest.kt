package dev.tvsopen.protocol

import dev.tvsopen.trip.U368Fixture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class TelemetrySignalsTest {
    private val catalog = RoninU368Signals.catalog

    private fun signal(id: String) = requireNotNull(catalog.signal(id)) { "no signal $id" }

    /** A checksum-valid frame of [frameId] with every payload byte set by [payload]. */
    private fun frame(frameId: Int, payload: (Int) -> Int): ByteArray {
        val f = ByteArray(Wire.FRAME_SIZE)
        f[0] = StartId.A5.toByte()
        f[1] = frameId.toByte()
        for (i in 2..17) f[i] = payload(i).toByte()
        f[Wire.END_INDEX] = Wire.END.toByte()
        Checksum.apply(f)
        return f
    }

    // Spread values that set the sign bit in about half the bytes.
    private fun busy(frameId: Int) = frame(frameId) { (it * 37 + 11) and 0xFF }

    private fun value(id: String, frame: ByteArray): Double {
        val def = signal(id)
        return def.value(requireNotNull(def.rawFrom(frame)) { "$id did not read" })
    }

    @Test
    fun `catalog covers the six documented U368 families and nothing else`() {
        assertEquals(listOf(0x10, 0x11, 0x12, 0x16, 0x18, 0x19), catalog.frameIds)
        assertEquals("ronin_u368", catalog.id)
        assertEquals(VehicleModel.RONIN_U368, catalog.model)
        assertEquals(catalog, RoninU368Driver.signalCatalog)
        assertEquals(catalog, SignalCatalogs.forId("ronin_u368"))
        assertEquals(catalog, SignalCatalogs.forModel(VehicleModel.RONIN_U368))
        assertNull(SignalCatalogs.forModel(VehicleModel.NTORQ_125_RACE))
    }

    @Test
    fun `every signal reads from a valid frame of its family, including lap and experimental fields`() {
        for (def in catalog.signals) {
            val f = busy(def.frameId)
            assertTrue("${def.id} family accepted", catalog.accepts(f))
            assertNotNull(def.id, def.rawFrom(f))
            assertTrue("${def.id} decoded with its frame", catalog.decode(f).any { it.first == def })
            assertTrue("${def.id} id names its frame", def.id.startsWith("u368.%02x.".format(def.frameId)))
        }
        // Each family has entries, so the picker lists all of them.
        for (id in catalog.frameIds) assertTrue(catalog.signalsFor(id).isNotEmpty())
    }

    @Test
    fun `signal reads stay off the start, id, checksum and terminator bytes`() {
        for (def in catalog.signals) {
            assertTrue(def.id, def.read.offset >= 2)
            assertTrue(def.id, def.read.offset + def.read.length <= Wire.FRAME_SIZE - 2)
        }
    }

    @Test
    fun `a signal does not read from another family`() {
        assertNull(signal("u368.10.speed").rawFrom(busy(0x11)))
        assertNull(signal("u368.10.speed").rawFrom(busy(0x10).copyOf(19)))
    }

    @Test
    fun `checksum and unknown family frames are refused`() {
        val bad = busy(0x18).also { it[11] = (it[11] + 1).toByte() }
        assertFalse(catalog.accepts(bad))
        assertTrue(catalog.decode(bad).isEmpty())
        assertFalse(catalog.accepts(busy(0x13)))
        val unterminated = busy(0x10).also { it[Wire.END_INDEX] = 0 }
        assertFalse(catalog.accepts(unterminated))
    }

    @Test
    fun `parked capture decodes to the readings documented for it`() {
        val f = U368Fixture
        for (frame in listOf(f.speed, f.status, f.ride, f.engine, f.tripsAndRange)) {
            assertTrue(catalog.accepts(frame))
        }
        assertEquals(0.0, value("u368.10.speed", f.speed), 0.0)
        assertEquals(0.0, value("u368.10.rpm", f.speed), 0.0)
        assertEquals(1234.5, value("u368.10.odometer", f.speed), 1e-9)
        assertEquals(9.0, value("u368.10.fuel_raw", f.speed), 0.0)
        assertEquals(1.0, value("u368.11.gear", f.status), 0.0)
        assertEquals(12.5, value("u368.18.battery_voltage", f.engine), 1e-9)
        assertEquals(22.0, value("u368.18.engine_temp", f.engine), 0.0)
        assertEquals(23.0, value("u368.18.intake_temp", f.engine), 0.0)
        assertEquals(12.3, value("u368.19.trip_a_distance", f.tripsAndRange), 1e-9)
        assertEquals(45.6, value("u368.19.trip_b_distance", f.tripsAndRange), 1e-9)
        assertEquals(109.0, value("u368.19.distance_to_empty", f.tripsAndRange), 0.0)
    }

    @Test
    fun `optional local replay is accepted in full and has no lap frames`() {
        val all = U368Fixture.timedReplay
        assumeTrue(U368Fixture.REPLAY_HINT, all != null)
        requireNotNull(all)
        assertEquals(265, all.size)
        assertTrue(all.all { catalog.accepts(it.plain) })
        assertTrue(all.none { (it.plain[1].toInt() and 0xFF) == 0x16 })
    }

    @Test
    fun `fields shared with the live driver agree with its decode and the dashboard scaling`() {
        // Signal id, live field, and the division Session or the UI applies.
        val shared = listOf(
            Triple("u368.10.speed", Field.SPEED, 1.0),
            Triple("u368.10.odometer", Field.ODOMETER, 10.0),
            Triple("u368.10.fuel_raw", Field.RAW_FUEL_LEVEL, 1.0),
            Triple("u368.10.average_speed", Field.AVERAGE_SPEED, 1.0),
            Triple("u368.10.top_speed", Field.TOP_SPEED, 1.0),
            Triple("u368.10.rpm", Field.ENGINE_RPM, 1.0),
            Triple("u368.11.service_reminder", Field.SERVICE_REMINDER, 1.0),
            Triple("u368.11.gear", Field.GEAR_POSITION, 1.0),
            Triple("u368.11.software_version", Field.SOFTWARE_VERSION, 1.0),
            Triple("u368.11.vehicle_model", Field.VEHICLE_MODEL, 1.0),
            Triple("u368.12.cruising_range", Field.CRUISING_RANGE, 1.0),
            Triple("u368.12.trip_distance", Field.TRIP_DISTANCE, 10.0),
            Triple("u368.18.intake_temp", Field.INTAKE_AIR_TEMPRATURE, 1.0),
            Triple("u368.18.engine_temp", Field.ENGINE_TEMPRATURE, 1.0),
            Triple("u368.18.battery_voltage", Field.BATTERY_VOLTAGE, 10.0),
            Triple("u368.19.trip_a_distance", Field.TRIP_A_DISTANCE, 10.0),
            Triple("u368.19.trip_b_distance", Field.TRIP_B_DISTANCE, 10.0),
            Triple("u368.19.distance_to_empty", Field.DISTANCE_TO_EMPTY, 1.0),
        )
        val frames = U368Fixture.opening.map { it.plain } +
            listOf(0x10, 0x11, 0x12, 0x18, 0x19).map(::busy) +
            U368Fixture.timedReplay.orEmpty().map { it.plain }
        var compared = 0
        for (f in frames) {
            val decoded = requireNotNull(RoninU368Driver.decode(f))
            for ((id, field, div) in shared) {
                if (signal(id).frameId != decoded.dataId) continue
                val live = requireNotNull(decoded.field(field)) { "$field missing" }
                assertEquals(id, live / div, value(id, f), 1e-9)
                compared++
            }
            if (decoded.dataId == 0x10) {
                // Session: scaled(THROTTLE_POSITION, 2.0)?.toInt()
                val live = requireNotNull(decoded.field(Field.THROTTLE_POSITION))
                assertEquals((live / 2.0).toInt().toDouble(), value("u368.10.throttle", f), 0.0)
            }
        }
        assertTrue(compared >= 36)
    }

    @Test
    fun `byte reads are big-endian with explicit sign, bit and nibble rules`() {
        val f = frame(0x10) { 0 }
        f[3] = 0xFF.toByte()
        f[4] = 0xFE.toByte()
        f[5] = 0xA4.toByte()
        assertEquals(0xFFFEL, ByteRead.Unsigned(3, 2).read(f))
        assertEquals(-2L, ByteRead.Signed(3, 2).read(f))
        assertEquals(-92L, ByteRead.Signed(5).read(f))
        assertEquals(0xA4L, ByteRead.Unsigned(5).read(f))
        assertEquals(4L, ByteRead.Nibble(5, high = false).read(f))
        assertEquals(10L, ByteRead.Nibble(5, high = true).read(f))
        assertEquals(1L, ByteRead.Bit(5, 2).read(f))
        assertEquals(0L, ByteRead.Bit(5, 0).read(f))
        assertEquals(1L, ByteRead.Bit(5, 7).read(f))
        assertNull(ByteRead.Unsigned(19, 2).read(f))
    }

    @Test
    fun `scaling is applied once, with the vendor's truncation where it truncates`() {
        val throttle = signal("u368.10.throttle")
        assertEquals(12.0, throttle.value(25), 0.0)
        assertEquals(-40.0, signal("u368.18.engine_temp").value(0), 0.0)
        assertEquals(0.0, signal("u368.10.speed").value(0), 0.0) // a real zero stays zero
        assertEquals(-25.0, signal("u368.11.engine_temp").value(0), 0.0)
    }

    @Test
    fun `lap frames decode clock parts and preserve unknown trigger codes`() {
        val lap = frame(0x16) { 0 }
        lap[2] = 1; lap[3] = 23; lap[4] = 45 // lap time 01:23:45
        lap[5] = 3
        lap[6] = 1; lap[7] = 32; lap[8] = 10
        lap[9] = 2
        lap[10] = 1
        Checksum.apply(lap)

        assertNotNull("driver accepts 5A 16", RoninU368Driver.decode(lap))
        assertTrue(catalog.accepts(lap))
        val lapTime = signal("u368.16.lap_time")
        assertEquals(SignalKind.CLOCK, lapTime.kind)
        assertEquals(listOf(1, 23, 45), lapTime.clockParts(requireNotNull(lapTime.rawFrom(lap))))
        assertEquals(3.0, value("u368.16.lap_number", lap), 0.0)
        assertEquals(2.0, value("u368.16.best_lap_number", lap), 0.0)
        val trigger = signal("u368.16.lap_trigger")
        assertEquals("Lap start", trigger.codeLabel(requireNotNull(trigger.rawFrom(lap))))

        lap[10] = 7
        Checksum.apply(lap)
        assertEquals(7L, trigger.rawFrom(lap))
        assertNull("unknown code stays unnamed", trigger.codeLabel(7))
    }

    @Test
    fun `gear keeps a nibble the vendor would show as zero`() {
        val status = frame(0x11) { 0 }
        status[5] = 0x2B
        Checksum.apply(status)
        assertEquals(11.0, value("u368.11.gear", status), 0.0)
        assertEquals(2.0, value("u368.11.shift_indication", status), 0.0)
    }

    @Test
    fun `overlapping and unit-less fields are marked experimental and labelled by source`() {
        for (id in listOf(
            "u368.10.fuel_raw", "u368.11.engine_temp", "u368.12.lean_angle", "u368.12.torque",
            "u368.18.barometric_pressure", "u368.18.injection_time",
        )) {
            assertEquals(id, SignalStatus.EXPERIMENTAL, signal(id).status)
        }
        assertEquals("Fuel (raw)", signal("u368.10.fuel_raw").label)
        assertEquals("Engine temperature (5A 11)", signal("u368.11.engine_temp").label)
        assertEquals(SignalStatus.DECODED, signal(RoninU368Signals.defaultTemperatureId).status)
        assertEquals("u368.18.engine_temp", RoninU368Signals.defaultTemperatureId)
    }

    @Test
    fun `presentations follow the signal kind`() {
        assertEquals(
            setOf(Presentation.VALUE, Presentation.GAUGE, Presentation.BAR, Presentation.THRESHOLD),
            signal("u368.10.speed").presentations,
        )
        assertEquals(
            setOf(Presentation.VALUE, Presentation.THRESHOLD),
            signal("u368.10.odometer").presentations,
        )
        assertEquals(
            setOf(Presentation.VALUE, Presentation.ICON, Presentation.EPHEMERAL),
            signal("u368.11.neutral").presentations,
        )
        assertEquals(
            setOf(Presentation.VALUE, Presentation.THRESHOLD),
            signal("u368.11.ride_mode").presentations,
        )
        assertEquals(
            setOf(Presentation.VALUE, Presentation.THRESHOLD),
            signal("u368.11.shift_indication").presentations,
        )
        assertEquals(setOf(Presentation.VALUE), signal("u368.16.lap_time").presentations)
        for (id in RoninU368Signals.presetSignalIds) assertNotNull(id, catalog.signal(id))
    }
}
