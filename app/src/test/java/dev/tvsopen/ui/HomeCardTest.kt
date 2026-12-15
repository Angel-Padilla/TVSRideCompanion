// Home must never offer a feature the selected driver cannot perform.

package dev.tvsopen.ui

import dev.tvsopen.Nucleus
import dev.tvsopen.protocol.DriverRegistry
import dev.tvsopen.protocol.VehicleModel
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class HomeCardTest {

    @Before
    fun registerDrivers() {
        Nucleus.init()
    }

    @Test
    fun `supported cards match driver capabilities for every model`() {
        for (model in VehicleModel.entries) {
            val caps = DriverRegistry.forModel(model).capabilities
            val supported = HomeCard.supported(model)
            assertEquals(
                "$model FIND_MY",
                caps.findMyScooter,
                HomeCard.FIND_MY in supported,
            )
            assertEquals(
                "$model MIRROR_NAV",
                caps.navigationHud,
                HomeCard.MIRROR_NAV in supported,
            )
        }
    }

    @Test
    fun `trip record is offered only for models with a telemetry catalog`() {
        for (model in VehicleModel.entries) {
            assertEquals(
                "$model TRIP_RECORD",
                DriverRegistry.forModel(model).signalCatalog != null,
                HomeCard.TRIP_RECORD in HomeCard.supported(model),
            )
        }
        assertEquals(true, HomeCard.TRIP_RECORD in HomeCard.supported(VehicleModel.RONIN_U368))
    }

    @Test
    fun `ntorq 125 race has navigation but no find-my card`() {
        val supported = HomeCard.supported(VehicleModel.NTORQ_125_RACE)
        assertEquals(true, HomeCard.MIRROR_NAV in supported)
        assertEquals(false, HomeCard.FIND_MY in supported)
    }
}
