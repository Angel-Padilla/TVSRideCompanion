package dev.tvsopen.protocol

import dev.tvsopen.Nucleus
import dev.tvsopen.session.Telemetry
import dev.tvsopen.session.reduce
import java.io.File
import java.util.Calendar
import java.util.GregorianCalendar
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class RoninU368Test {
    private val model = VehicleModel.RONIN_U368
    private val codec = model.frameCodec()
    private val driver = RoninU368Driver

    // Inbound samples captured with the stock LATAM app on a parked U368.
    // Odometer and Trip A/B distances are substituted and checksums updated.
    private val speed = "5A 10 EB EB DB D2 E2 EB C2 94 EB EB EB C2 EB EB EB EB B9 FF"
    private val status = "5A 11 EB AB EA EA EB FA EB 2F 6B EB EB DB EA FB EB 48 F2 FF"
    private val trip = "5A 12 EB EB EB EB EB EB EB EB EB EB EB EB EB EB EB EB 78 FF"
    private val engine = "5A 18 EB EB EB EB EB D4 D5 E8 E7 96 EB EB EB EB EB EB 6F FF"
    private val tripsAndRange = "5A 19 EB EB EB EB 90 EB EA 23 EB EB 86 C6 CD EB EB EB 63 FF"

    private fun hex(text: String): ByteArray =
        text.filterNot(Char::isWhitespace).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun frame(text: String) = requireNotNull(driver.decode(codec.fromWire(hex(text))))

    @Test
    fun `captured frame types feed the shared telemetry snapshot`() {
        val telemetry = listOf(speed, status, trip, engine, tripsAndRange).fold(Telemetry()) { snapshot, wire ->
            snapshot.reduce(frame(wire), driver.capabilities.fuelLowNibble, nowMillis = 1L)
        }

        assertEquals(0, telemetry.speedKmh)
        assertEquals(0, telemetry.engineRpm)
        assertEquals(1234.5, requireNotNull(telemetry.odometerKm), 0.0)
        assertEquals(9, telemetry.rawFuelLevel)
        assertNull(telemetry.fuelBars)
        assertEquals(1, telemetry.gearPosition)
        assertEquals(125, telemetry.batteryVoltage)
        assertEquals(22, telemetry.engineTempC)
        assertEquals(23L, frame(engine).field(Field.INTAKE_AIR_TEMPRATURE))
        assertEquals(12.3, requireNotNull(telemetry.tripAKm), 0.0)
        assertEquals(45.6, requireNotNull(telemetry.tripBKm), 0.0)
        assertEquals(109, telemetry.distanceToEmptyKm)
        assertEquals(0L, frame(trip).field(Field.TRIP_DISTANCE))
        assertEquals(0L, frame(trip).field(Field.CRUISING_RANGE))
    }

    @Test
    fun `RPM and gear use the Ronin offsets`() {
        val speedFrame = codec.fromWire(hex(speed))
        speedFrame[16] = 0x0F
        speedFrame[17] = 0xA0.toByte()
        Checksum.apply(speedFrame)
        val gearFrame = codec.fromWire(hex(status))
        gearFrame[5] = 0xA4.toByte()
        Checksum.apply(gearFrame)

        assertEquals(4000L, driver.decode(speedFrame)?.field(Field.ENGINE_RPM))
        assertEquals(4L, driver.decode(gearFrame)?.field(Field.GEAR_POSITION))
    }

    @Test
    fun `short corrupt unknown and outbound frames do not refresh telemetry`() {
        val valid = codec.fromWire(hex(engine))
        assertNull(driver.decode(valid.copyOf(19)))
        assertNull(driver.decode(valid.copyOf().also { it[11] = 1 }))
        assertNull(driver.decode(valid.copyOf().also { it[19] = 0 }))
        assertNull(driver.decode(valid.copyOf().also {
            it[1] = 0x13
            Checksum.apply(it)
        }))
        assertNull(driver.decode(valid.copyOf().also {
            it[0] = 0x5B
            Checksum.apply(it)
        }))
    }

    @Test
    fun `lap frames are accepted for recording without changing the dashboard`() {
        // 5A 16 is documented in the vendor parser but absent from the parked
        // capture. It is accepted so trip recording keeps it; the live reducer
        // has no Ronin lap fields, so engine readings stay as they were.
        val lap = codec.fromWire(hex(engine)).also {
            it[1] = 0x16
            Checksum.apply(it)
        }
        val decoded = requireNotNull(driver.decode(lap))
        assertEquals(0x16, decoded.dataId)
        assertTrue(decoded.fields.isEmpty())

        val before = Telemetry().reduce(frame(engine), driver.capabilities.fuelLowNibble, nowMillis = 1L)
        val after = before.reduce(decoded, driver.capabilities.fuelLowNibble, nowMillis = 2L)
        assertEquals(before.engineTempC, after.engineTempC)
        assertEquals(before.batteryVoltage, after.batteryVoltage)
        assertEquals(2L, after.lastFrameAt)
    }

    @Test
    fun `Ronin model registers a driver with no outbound capabilities`() {
        Nucleus.init()
        assertEquals(model, VehicleModel.detect("TVS Ronin"))
        assertEquals(driver, DriverRegistry.forModel(model))
        assertFalse(codec.supportsWrites)
        assertFalse(driver.capabilities.keepalive)
        assertFalse(driver.capabilities.navigationHud)
        assertFalse(driver.capabilities.findMyScooter)
        assertNull(driver.buildPing(DashState(0)))
        assertNull(driver.buildNavControl(NavStep(0, 0, 0, 0, "")))
        assertNull(driver.buildCallerInfo("", null, 0))
        assertNull(driver.buildChallengeResponse(hex(engine)))
        assertNull(codec.toWire(hex(engine)))
    }

    @Test
    fun `opt-in Ronin keepalive matches captured 5B 4A bytes and leaves other writes disabled`() {
        var optedIn = false
        val gated = RoninU368Driver.withKeepalive { optedIn }
        assertFalse(gated.capabilities.keepalive)
        assertNull(gated.buildPing(DashState(timeMillis = 0L, signalBars = 4, batteryBars = 3, is24Hour = true)))

        optedIn = true
        assertTrue(gated.capabilities.keepalive)
        assertNull(gated.buildNavControl(NavStep(0, 0, 0, 0, "")))
        assertNull(gated.buildRiderName("Rider"))
        assertNull(gated.buildCallerInfo("", null, 0))
        assertNull(gated.buildChallengeResponse(hex(engine)))

        // Exact timestamp of the first 5B 4A write in the parked Ronin snoop trace:
        // 2026-12-14 17:48:20 local time, signal=4, battery=3, 24-hour phone clock.
        val cal24 = GregorianCalendar(2026, Calendar.DECEMBER, 14, 17, 48, 20)
        val plain24 = Keepalive.buildU368(
            state = DashState(timeMillis = 0L, signalBars = 4, batteryBars = 3, is24Hour = true),
            calendar = cal24,
        )
        assertArrayEquals(
            hex("5B 4A 43 78 00 00 11 30 14 11 00 00 0E 0C 1A 00 00 00 00 FF"),
            plain24,
        )
        val writeCodec = FrameCodec.roninU368(allowWrites = true)
        assertTrue(writeCodec.supportsWrites)
        assertArrayEquals(
            hex("5B 4A A8 93 EB EB FA DB FF FA EB EB E5 E7 F1 EB EB EB EB FF"),
            writeCodec.toWire(plain24),
        )

        // 12-hour clock variant at 17:48:20 (5:48:20 PM -> hour=0x05, meridiem=0x01)
        // and 00:05:09 (12:05:09 AM -> hour=0x0C, meridiem=0x00; 24h -> hour=0x00, meridiem=0x10).
        val plain12Pm = Keepalive.buildU368(
            state = DashState(timeMillis = 0L, signalBars = 5, batteryBars = 5, is24Hour = false),
            calendar = cal24,
        )
        assertArrayEquals(
            hex("5B 4A 44 78 00 00 05 30 14 01 00 00 0E 0C 1A 00 00 00 00 FF"),
            plain12Pm,
        )
        val midnight = GregorianCalendar(2026, Calendar.DECEMBER, 14, 0, 5, 9)
        assertArrayEquals(
            hex("5B 4A 00 78 00 00 0C 05 09 00 00 00 0E 0C 1A 00 00 00 00 FF"),
            Keepalive.buildU368(DashState(0L, is24Hour = false), midnight),
        )
        assertArrayEquals(
            hex("5B 4A 00 78 00 00 00 05 09 10 00 00 0E 0C 1A 00 00 00 00 FF"),
            Keepalive.buildU368(DashState(0L, is24Hour = true), midnight),
        )
    }

    @Test
    fun `optional private replay verifies every notification from the parked session`() {
        val path = System.getenv("RONIN_U368_REPLAY")
        assumeTrue("Set RONIN_U368_REPLAY to the local inbound-only hex replay", path != null)
        val frames = File(requireNotNull(path)).readLines().filter(String::isNotBlank).map(::frame)
        assertEquals(
            mapOf(0x10 to 68, 0x11 to 44, 0x12 to 42, 0x18 to 54, 0x19 to 57),
            frames.groupingBy { it.dataId }.eachCount(),
        )
        assertTrue(frames.filter { it.dataId == 0x10 }.all { it.field(Field.ENGINE_RPM) == 0L })
        assertTrue(frames.filter { it.dataId == 0x18 }.all { it.field(Field.BATTERY_VOLTAGE) == 125L })
    }
}
