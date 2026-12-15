// Characterisation tests for the driver layer: GenericDriver's framing-only
// decode, DriverRegistry's fallback, VehicleModel.detect for the non-Ntorq
// names, and each driver's text-row and optional-builder behaviour.
//
// DriverRegistry is a process-wide mutable list and other test classes call
// Nucleus.init() without cleaning up. The tests here that touch it snapshot
// the list before and restore it after, so they neither depend on nor change
// what another class left behind.

package dev.tvsopen.protocol

import dev.tvsopen.Nucleus
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DriverPinTest {

    /** `"5B 4C 00*17 FF"` style literal; `XX*n` repeats a byte n times. */
    private fun hex(s: String): ByteArray =
        s.trim().split(Regex("\\s+")).flatMap { tok ->
            val parts = tok.split("*")
            val b = parts[0].toInt(16).toByte()
            List(if (parts.size == 2) parts[1].toInt() else 1) { b }
        }.toByteArray()

    // ---- registry snapshot / restore -------------------------------------

    /**
     * The registry's backing list. It is private with no reset hook, so the
     * only way to leave it as found is reflection. If the field is renamed,
     * update the name here; the tests fail loudly rather than leak state.
     */
    @Suppress("UNCHECKED_CAST")
    private fun registryList(): MutableList<ProtocolDriver> {
        val f = DriverRegistry::class.java.getDeclaredField("drivers")
        f.isAccessible = true
        return f.get(DriverRegistry) as MutableList<ProtocolDriver>
    }

    private lateinit var saved: List<ProtocolDriver>

    @Before
    fun snapshotRegistry() {
        saved = registryList().toList()
    }

    @After
    fun restoreRegistry() {
        val live = registryList()
        live.clear()
        live.addAll(saved)
    }

    // ---- GenericDriver.decode --------------------------------------------

    @Test
    fun `generic driver decodes a 0x9A frame as framing only`() {
        val raw = hex("9A F2 A1 B2 C3 D4 E5 F6 07 18 29 3A 4B 5C 6D 7E 8F 90 00 FF")
        val f = GenericDriver(VehicleModel.UNKNOWN).decode(raw)!!
        assertEquals(0x9A, f.startId)
        assertEquals(0xF2, f.dataId)
        assertEquals(mapOf(0 to Field.START_BYTE, 1 to Field.DATA_ID), f.fields)
        assertEquals(mapOf(0 to 0x9AL, 1 to 0xF2L), f.values)
        assertEquals(0x9AL, f.field(Field.START_BYTE))
        assertEquals(0xF2L, f.field(Field.DATA_ID))
        assertNull(f.field(Field.END_BYTE))
        assertTrue(f.raw === raw)
    }

    @Test
    fun `generic driver accepts exactly the four known leads`() {
        val g = GenericDriver(VehicleModel.UNKNOWN)
        assertTrue(g.acceptsStartId(0x5A))
        assertTrue(g.acceptsStartId(0x5B))
        assertTrue(g.acceptsStartId(0x9A))
        assertTrue(g.acceptsStartId(0x9B))
        assertFalse(g.acceptsStartId(0x00))
        assertFalse(g.acceptsStartId(0xA5))
        assertNull(g.decode(hex("A5 10 00*17 FF")))
        assertNull(g.decode(hex("9A F2 00*17 00")))
        assertNull(g.decode(hex("9A F2 00*16 FF")))
    }

    @Test
    fun `ntorq and jupiter drivers hand a 0x9A telemetry-id frame to framing only`() {
        // Pins existing behaviour: neither driver accepts 0x9A, so a 9A 10
        // frame yields start and id only, even though 0x10 has a layout.
        val raw = hex("9A 10 28 02 88 2A 03 00*12 FF")
        for (d in listOf(NtorqDriver(), JupiterDriver(VehicleModel.JUPITER_125))) {
            val f = d.decode(raw)!!
            assertEquals(0x9A, f.startId)
            assertEquals(0x10, f.dataId)
            assertEquals(listOf(0, 1), f.values.keys.toList())
            assertNull(f.field(Field.SPEED))
        }
    }

    @Test
    fun `the same telemetry frame under a 0x9B lead decodes fully on both drivers`() {
        // 0x28 = 40, odometer 02 88 2A = 165930.
        val raw = hex("9B 10 28 02 88 2A 03 00*12 FF")
        for (d in listOf(NtorqDriver(), JupiterDriver(VehicleModel.JUPITER_125))) {
            val f = d.decode(raw)!!
            assertEquals(0x9B, f.startId)
            assertEquals(40L, f.field(Field.SPEED))
            assertEquals(165930L, f.field(Field.ODOMETER))
            assertEquals(3L, f.field(Field.FUEL_LEVEL))
        }
    }

    @Test
    fun `drivers return null for frames shorter than two bytes`() {
        assertNull(NtorqDriver().decode(hex("5A")))
        assertNull(JupiterDriver(VehicleModel.JUPITER_110).decode(ByteArray(0)))
        assertNull(GenericDriver(VehicleModel.UNKNOWN).decode(hex("5A")))
    }

    @Test
    fun `generic driver builds nothing`() {
        val g = GenericDriver(VehicleModel.APACHE_160)
        val nav = NavStep(550, 12, 4200, 7, "MG Road")
        assertNull(g.buildPing(DashState(0)))
        assertNull(g.buildNavControl(nav))
        assertNull(g.buildNavText(nav))
        assertNull(g.buildNavTextSecondary(nav))
        assertNull(g.buildTextRow(0, "Hi"))
        assertNull(g.buildCallerInfo("123", "A", 0))
        assertEquals(0, g.buildCallerFrames("123", "+91", "A").size)
        assertNull(g.buildRiderName("Zaib"))
        assertNull(g.buildChallengeResponse(hex("9B F2 00*17 FF")))
        assertFalse(g.capabilities.findMyScooter)
        assertFalse(g.capabilities.navigationHud)
        assertTrue(g.capabilities.keepalive)
    }

    // ---- DriverRegistry ---------------------------------------------------

    @Test
    fun `a model nothing registers falls back to a generic driver for that model`() {
        // UNKNOWN can never be registered by Nucleus.init(): NtorqDriver and
        // JupiterDriver both refuse it in their constructors.
        val d = DriverRegistry.forModel(VehicleModel.UNKNOWN)
        assertTrue(d is GenericDriver)
        assertEquals(VehicleModel.UNKNOWN, d.model)
    }

    @Test
    fun `the fallback is a fresh instance on every lookup`() {
        // Pins existing behaviour: fallback drivers are not cached.
        assertNotSame(
            DriverRegistry.forModel(VehicleModel.UNKNOWN),
            DriverRegistry.forModel(VehicleModel.UNKNOWN),
        )
    }

    @Test
    fun `an empty registry falls back for every model, including ntorq`() {
        registryList().clear()
        for (m in VehicleModel.entries) {
            val d = DriverRegistry.forModel(m)
            assertTrue("$m", d is GenericDriver)
            assertEquals(m, d.model)
        }
    }

    @Test
    fun `nucleus init registers ntorq family jupiter and ronin`() {
        registryList().clear()
        Nucleus.init()
        val kinds = VehicleModel.entries.associate {
            it.name to DriverRegistry.forModel(it).javaClass.simpleName
        }
        assertEquals(
            mapOf(
                "NTORQ_125_RACE" to "NtorqDriver",
                "NTORQ" to "NtorqDriver",
                "NTORQ_150_TFT" to "NtorqDriver",
                "JUPITER_110" to "JupiterDriver",
                "JUPITER_125" to "JupiterDriver",
                "APACHE_160" to "GenericDriver",
                "APACHE_180" to "GenericDriver",
                "RONIN_U368" to "RoninU368Driver",
                "RAIDER_125" to "NtorqDriver",
                "RAIDER_180" to "NtorqDriver",
                "U388" to "GenericDriver",
                "U399" to "GenericDriver",
                "IQUBE" to "GenericDriver",
                "UNKNOWN" to "GenericDriver",
            ),
            kinds,
        )
        for (m in VehicleModel.entries) assertEquals(m, DriverRegistry.forModel(m).model)
        assertEquals(8, registryList().size)
    }

    @Test
    fun `nucleus init twice keeps exactly one driver per registered model`() {
        registryList().clear()
        Nucleus.init()
        Nucleus.init()
        assertEquals(8, registryList().size)
    }

    @Test
    fun `a registered driver is returned by identity and replaced by a later one`() {
        registryList().clear()
        val first = GenericDriver(VehicleModel.IQUBE)
        val second = GenericDriver(VehicleModel.IQUBE)
        DriverRegistry.register(first)
        assertSame(first, DriverRegistry.forModel(VehicleModel.IQUBE))
        assertSame(first, DriverRegistry.forModel(VehicleModel.IQUBE))
        DriverRegistry.register(second)
        assertSame(second, DriverRegistry.forModel(VehicleModel.IQUBE))
        assertEquals(1, registryList().size)
    }

    // ---- driver constructors ---------------------------------------------

    @Test
    fun `ntorq driver accepts the five ntorq-protocol models and refuses the rest`() {
        val accepted = VehicleModel.entries.filter {
            runCatching { NtorqDriver(it) }.isSuccess
        }.map { it.name }
        assertEquals(listOf("NTORQ_125_RACE", "NTORQ", "NTORQ_150_TFT", "RAIDER_125", "RAIDER_180"), accepted)
        assertEquals(VehicleModel.NTORQ, NtorqDriver().model)
    }

    @Test
    fun `jupiter driver accepts only the two jupiter models`() {
        val accepted = VehicleModel.entries.filter {
            runCatching { JupiterDriver(it) }.isSuccess
        }.map { it.name }
        assertEquals(listOf("JUPITER_110", "JUPITER_125"), accepted)
    }

    @Test
    fun `find-my capability is off only for the 125 race among ntorq-family drivers`() {
        assertFalse(NtorqDriver(VehicleModel.NTORQ_125_RACE).capabilities.findMyScooter)
        assertTrue(NtorqDriver(VehicleModel.NTORQ).capabilities.findMyScooter)
        assertTrue(NtorqDriver(VehicleModel.RAIDER_125).capabilities.findMyScooter)
        assertTrue(NtorqDriver(VehicleModel.RAIDER_180).capabilities.findMyScooter)
    }

    // ---- VehicleModel.detect ---------------------------------------------

    @Test
    fun `detect maps non-ntorq names by substring, case-insensitively`() {
        assertEquals(VehicleModel.JUPITER_125, VehicleModel.detect("TVS Jupiter"))
        assertEquals(VehicleModel.JUPITER_125, VehicleModel.detect("jupiter110"))
        assertEquals(VehicleModel.APACHE_160, VehicleModel.detect("Apache RTR 180"))
        assertEquals(VehicleModel.RAIDER_125, VehicleModel.detect("raider 180"))
        assertEquals(VehicleModel.IQUBE, VehicleModel.detect("iQube S"))
        assertEquals(VehicleModel.U388, VehicleModel.detect("TVS-U388-01"))
        assertEquals(VehicleModel.U399, VehicleModel.detect("u399"))
    }

    @Test
    fun `detect never distinguishes variants within a family`() {
        // Pins existing behaviour: a name that literally says 110 or 180 still
        // resolves to the 125 / 160 entry. JUPITER_110, APACHE_180, RAIDER_180
        // and NTORQ are unreachable from detect().
        val reachable = listOf(
            "NTORQ", "Ntorq 150 (SX)", "Jupiter 110", "Jupiter 125", "Apache RTR 160",
            "Apache RTR 180", "Raider 125", "Raider 180", "U388", "U399", "iQube",
            "Unknown SmartXonnect vehicle", "TVSBT1234", "",
        ).map { VehicleModel.detect(it).name }.distinct().sorted()
        assertEquals(
            listOf("APACHE_160", "IQUBE", "JUPITER_125", "NTORQ_125_RACE", "RAIDER_125", "U388", "U399", "UNKNOWN"),
            reachable,
        )
    }

    @Test
    fun `detect returns UNKNOWN for null, empty and unrelated names`() {
        assertEquals(VehicleModel.UNKNOWN, VehicleModel.detect(null))
        assertEquals(VehicleModel.UNKNOWN, VehicleModel.detect(""))
        assertEquals(VehicleModel.UNKNOWN, VehicleModel.detect("TVSBT1234"))
        assertEquals(VehicleModel.UNKNOWN, VehicleModel.detect("Unknown SmartXonnect vehicle"))
        assertEquals(VehicleModel.UNKNOWN, VehicleModel.detect("N-TORQ"))
    }

    @Test
    fun `detect takes the first matching family in source order`() {
        assertEquals(VehicleModel.NTORQ_125_RACE, VehicleModel.detect("Jupiter or Ntorq"))
        assertEquals(VehicleModel.JUPITER_125, VehicleModel.detect("Apache Jupiter"))
        assertEquals(VehicleModel.APACHE_160, VehicleModel.detect("Raider Apache"))
        assertEquals(VehicleModel.U388, VehicleModel.detect("U399 U388"))
    }

    @Test
    fun `model ids and display names`() {
        assertEquals(
            listOf(
                "ntorq125race|Ntorq 125 Race", "ntorq|Ntorq 150 (SX)", "ntorq150tft|Ntorq 150 TFT",
                "jupiter110|Jupiter 110", "jupiter125|Jupiter 125",
                "apache160|Apache RTR 160", "apache180|Apache RTR 180",
                "ronin_u368|Ronin 225 (read-only)",
                "raider125|Raider 125", "raider180|Raider 180",
                "u388|U388", "u399|U399", "iqube|iQube",
                "unknown|Unknown SmartXonnect vehicle",
            ),
            VehicleModel.entries.map { "${it.id}|${it.displayName}" },
        )
        assertEquals(VehicleModel.NTORQ_125_RACE, VehicleModel.DEFAULT_MODEL)
    }

    // ---- buildTextRow, both drivers, every row value ---------------------

    // "Hi" = 48 69.
    private val row1 = "5B 4C 48 69 00*15 FF"
    private val row2 = "5B 63 48 69 00*15 FF"

    @Test
    fun `ntorq text row is 0x4C for row zero and below, 0x63 for one and above`() {
        val d = NtorqDriver()
        assertArrayEquals(hex(row1), d.buildTextRow(-1, "Hi"))
        assertArrayEquals(hex(row1), d.buildTextRow(0, "Hi"))
        assertArrayEquals(hex(row2), d.buildTextRow(1, "Hi"))
        assertArrayEquals(hex(row2), d.buildTextRow(2, "Hi"))
        assertArrayEquals(hex(row2), d.buildTextRow(99, "Hi"))
    }

    @Test
    fun `jupiter text row is 0x4C for row zero and below, 0x63 for one and above`() {
        val d = JupiterDriver(VehicleModel.JUPITER_125)
        assertArrayEquals(hex(row1), d.buildTextRow(-1, "Hi"))
        assertArrayEquals(hex(row1), d.buildTextRow(0, "Hi"))
        assertArrayEquals(hex(row2), d.buildTextRow(1, "Hi"))
        assertArrayEquals(hex(row2), d.buildTextRow(2, "Hi"))
        assertArrayEquals(hex(row2), d.buildTextRow(99, "Hi"))
    }

    @Test
    fun `text row two and artist name share data id 0x63`() {
        // Pins existing behaviour: TEXT_ROW2 and ARTIST_NAME are both 0x63.
        assertEquals(0x63, OutboundId.TEXT_ROW2)
        assertEquals(0x63, OutboundId.ARTIST_NAME)
    }

    // ---- nav text through the drivers ------------------------------------

    @Test
    fun `nav text frames through both drivers`() {
        val nav = NavStep(550, 12, 4200, 7, "Hi")
        assertArrayEquals(hex("5B 4F 48 69 00*15 FF"), NtorqDriver().buildNavText(nav))
        assertArrayEquals(hex("5B 50 48 69 00*15 FF"), NtorqDriver().buildNavTextSecondary(nav))
        assertArrayEquals(
            hex("5B 4F 48 69 00*15 FF"),
            JupiterDriver(VehicleModel.JUPITER_125).buildNavText(nav),
        )
        assertNull(JupiterDriver(VehicleModel.JUPITER_125).buildNavTextSecondary(nav))
    }

    // ---- caller paths differ per driver ----------------------------------

    @Test
    fun `ntorq caller frames is one 20-byte text row and ignores the country code`() {
        // Pins existing behaviour: the default interface method wraps
        // buildCallerInfo. "Aarav <middle dot> 9876543210" sanitises to
        // "Aarav 9876543210" (16 chars).
        val expected = hex("5B 43 41 61 72 61 76 20 39 38 37 36 35 34 33 32 31 30 00 FF")
        val d = NtorqDriver()
        val withCode = d.buildCallerFrames("9876543210", "+91", "Aarav")
        assertEquals(1, withCode.size)
        assertArrayEquals(expected, withCode[0])
        val withoutCode = d.buildCallerFrames("9876543210", null, "Aarav")
        assertEquals(1, withoutCode.size)
        assertArrayEquals(expected, withoutCode[0])
        assertArrayEquals(expected, d.buildCallerInfo("9876543210", "Aarav", Command.CALL_RINGING))
    }

    @Test
    fun `jupiter has no single-row caller info`() {
        assertNull(JupiterDriver(VehicleModel.JUPITER_125).buildCallerInfo("9876543210", "Aarav", 0))
    }

    // ---- optional builders -----------------------------------------------

    @Test
    fun `ntorq leaves the jupiter-only builders null`() {
        val d = NtorqDriver()
        assertNull(d.buildPictogram("turn_left"))
        assertNull(d.buildMediaMeta(0x61, "Song"))
        assertNull(d.buildBrightness(3))
        assertNull(d.buildUserId(42))
        assertNull(d.buildSms("Hello"))
        assertNull(d.buildPlayPauseState(1))
    }

    @Test
    fun `rider name frame is the same through both drivers`() {
        // "Zaib" = 5A 61 69 62.
        val expected = hex("5B 52 5A 61 69 62 00*13 FF")
        assertArrayEquals(expected, NtorqDriver().buildRiderName("Zaib"))
        assertArrayEquals(expected, JupiterDriver(VehicleModel.JUPITER_110).buildRiderName("Zaib"))
    }

    @Test
    fun `jupiter media meta and sms through the driver`() {
        val d = JupiterDriver(VehicleModel.JUPITER_125)
        // "Song" = 53 6F 6E 67.
        assertArrayEquals(hex("5B 61 53 6F 6E 67 FF 00*13"), d.buildMediaMeta(0x61, "Song"))
        assertArrayEquals(hex("5B 53 53 6F 6E 67 00*13 FF"), d.buildSms("Song"))
        assertArrayEquals(hex("5B 50 53 6F 6E 67 00*13 FF 00"), d.buildPictogram("Song"))
    }

    @Test
    fun `start byte acceptance per driver`() {
        val n = NtorqDriver()
        val j = JupiterDriver(VehicleModel.JUPITER_125)
        assertEquals(listOf(true, false, false, true), listOf(0x5A, 0x5B, 0x9A, 0x9B).map { n.acceptsStartId(it) })
        assertEquals(listOf(true, true, false, true), listOf(0x5A, 0x5B, 0x9A, 0x9B).map { j.acceptsStartId(it) })
    }
}
