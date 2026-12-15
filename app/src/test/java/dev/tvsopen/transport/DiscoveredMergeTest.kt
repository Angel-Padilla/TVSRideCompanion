package dev.tvsopen.transport

import dev.tvsopen.protocol.VehicleModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveredMergeTest {

    // One defaulted parameter per field of a scan result, so each test names
    // only the fields it is about.
    @Suppress("LongParameterList")
    private fun seen(
        address: String = "AA:BB:CC:DD:EE:FF",
        name: String? = null,
        rssi: Int = -70,
        isSmartXonnect: Boolean = false,
        byServiceUuid: Boolean = false,
        byName: Boolean = false,
        lastSeenMillis: Long = 1_000L,
        guessedModel: VehicleModel = VehicleModel.UNKNOWN,
    ) = Discovered(
        address, name, rssi, isSmartXonnect, byServiceUuid, byName, lastSeenMillis, guessedModel,
    )

    @Test
    fun `a first sighting is taken as it is`() {
        val d = seen(name = "TVSBT123", rssi = -55, isSmartXonnect = true, byName = true)
        assertSame(d, mergeDiscovered(null, d))
    }

    @Test
    fun `the strongest rssi and the latest sighting win in either order`() {
        val weakLate = seen(rssi = -80, lastSeenMillis = 2_000L)
        val strongEarly = seen(rssi = -50, lastSeenMillis = 1_000L)
        assertEquals(
            seen(rssi = -50, lastSeenMillis = 2_000L),
            mergeDiscovered(strongEarly, weakLate),
        )
        assertEquals(
            seen(rssi = -50, lastSeenMillis = 2_000L),
            mergeDiscovered(weakLate, strongEarly),
        )
    }

    @Test
    fun `a new name replaces the old one and a nameless packet keeps it`() {
        assertEquals(
            seen(name = "TVSBT123"),
            mergeDiscovered(seen(name = "TVSBT123"), seen(name = null)),
        )
        assertEquals(
            seen(name = "TVSBT999"),
            mergeDiscovered(seen(name = "TVSBT123"), seen(name = "TVSBT999")),
        )
        assertEquals(
            seen(name = "TVSBT123"),
            mergeDiscovered(seen(name = null), seen(name = "TVSBT123")),
        )
    }

    @Test
    fun `identity signals are ORed so a later bare packet cannot downgrade`() {
        val identified = seen(isSmartXonnect = true, byServiceUuid = true, byName = true)
        val bare = seen()
        assertEquals(identified, mergeDiscovered(identified, bare))
        assertEquals(identified, mergeDiscovered(bare, identified))
        // Each flag is ORed on its own.
        assertEquals(
            seen(isSmartXonnect = true, byServiceUuid = true, byName = true),
            mergeDiscovered(
                seen(isSmartXonnect = true, byServiceUuid = true),
                seen(isSmartXonnect = true, byName = true),
            ),
        )
        assertEquals(bare, mergeDiscovered(bare, bare))
    }

    @Test
    fun `the first known model sticks and only UNKNOWN is replaced`() {
        assertEquals(
            VehicleModel.NTORQ_125_RACE,
            mergeDiscovered(
                seen(guessedModel = VehicleModel.NTORQ_125_RACE),
                seen(guessedModel = VehicleModel.JUPITER_125),
            ).guessedModel,
        )
        assertEquals(
            VehicleModel.NTORQ_125_RACE,
            mergeDiscovered(
                seen(guessedModel = VehicleModel.NTORQ_125_RACE),
                seen(guessedModel = VehicleModel.UNKNOWN),
            ).guessedModel,
        )
        assertEquals(
            VehicleModel.JUPITER_125,
            mergeDiscovered(
                seen(guessedModel = VehicleModel.UNKNOWN),
                seen(guessedModel = VehicleModel.JUPITER_125),
            ).guessedModel,
        )
    }

    @Test
    fun `the existing entry's address is kept`() {
        val merged = mergeDiscovered(
            seen(address = "AA:BB:CC:DD:EE:FF"),
            seen(address = "aa:bb:cc:dd:ee:ff"),
        )
        assertEquals("AA:BB:CC:DD:EE:FF", merged.address)
    }

    @Test
    fun `cluster name matcher recognizes both TVSBT and Ronin TVS serial names`() {
        assertTrue(looksLikeClusterName("TVS0905250109"))
        assertTrue(looksLikeClusterName("TVSBT1234"))
        assertTrue(looksLikeClusterName("TVS BT 99"))
        assertTrue(looksLikeClusterName("My TVS BT"))
        assertFalse(looksLikeClusterName("Pixel Watch"))
        assertFalse(looksLikeClusterName(""))
        assertFalse(looksLikeClusterName(null))
    }
}
