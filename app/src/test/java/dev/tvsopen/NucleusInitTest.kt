// Driver registration must not depend on the activity having run.
//
// Boot, companion-presence and sticky-restart starts create the process
// through RideService with no MainActivity, and DriverRegistry starts
// empty: without Nucleus.init() there, every model resolves to
// GenericDriver (connects and streams raw frames, decodes nothing).

package dev.tvsopen

import dev.tvsopen.protocol.GenericDriver
import dev.tvsopen.protocol.JupiterDriver
import dev.tvsopen.protocol.DriverRegistry
import dev.tvsopen.protocol.NtorqDriver
import dev.tvsopen.protocol.VehicleModel
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NucleusInitTest {

    @Before
    fun registerDrivers() {
        Nucleus.init()
    }

    @Test
    fun `ntorq models resolve to the ntorq driver after init`() {
        val driver = DriverRegistry.forModel(VehicleModel.NTORQ_125_RACE)
        assertTrue(driver is NtorqDriver)
        assertTrue(driver.capabilities.navigationHud)
    }

    @Test
    fun `jupiter models resolve to the jupiter driver after init`() {
        assertTrue(DriverRegistry.forModel(VehicleModel.JUPITER_110) is JupiterDriver)
        assertTrue(DriverRegistry.forModel(VehicleModel.JUPITER_125) is JupiterDriver)
    }

    @Test
    fun `unregistered models still fall back to the generic driver`() {
        // Registration must not invent drivers for models with no frame
        // table: UNKNOWN keeps the characterisation-friendly fallback.
        assertTrue(DriverRegistry.forModel(VehicleModel.UNKNOWN) is GenericDriver)
    }

    @Test
    fun `init is idempotent when the activity also calls it`() {
        Nucleus.init()
        Nucleus.init()
        assertTrue(DriverRegistry.forModel(VehicleModel.NTORQ_125_RACE) is NtorqDriver)
    }
}
