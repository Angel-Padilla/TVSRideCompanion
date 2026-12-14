package dev.tvsopen.transport

import dev.tvsopen.protocol.VehicleModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneStatusTest {
    @Test
    fun `battery percent maps to bars in steps of twenty`() {
        assertEquals(0, PhoneStatus.batteryBars(0))
        assertEquals(0, PhoneStatus.batteryBars(19))
        assertEquals(1, PhoneStatus.batteryBars(20))
        assertEquals(1, PhoneStatus.batteryBars(39))
        assertEquals(2, PhoneStatus.batteryBars(40))
        assertEquals(3, PhoneStatus.batteryBars(60))
        assertEquals(4, PhoneStatus.batteryBars(80))
        assertEquals(4, PhoneStatus.batteryBars(99))
        assertEquals(5, PhoneStatus.batteryBars(100))
    }

    @Test
    fun `an unknown battery level is zero bars and an oversized one is capped at five`() {
        assertEquals(0, PhoneStatus.batteryBars(-1))
        assertEquals(0, PhoneStatus.batteryBars(Int.MIN_VALUE))
        assertEquals(5, PhoneStatus.batteryBars(120))
        assertEquals(5, PhoneStatus.batteryBars(Int.MAX_VALUE))
    }

    @Test
    fun `signal is reported as four bars`() {
        assertEquals(4, PhoneStatus.SIGNAL_BARS)
    }

    @Test
    fun `a model name parses to its enum entry`() {
        assertEquals(VehicleModel.NTORQ, vehicleModelOrNull("NTORQ"))
        assertEquals(VehicleModel.NTORQ_125_RACE, vehicleModelOrNull("NTORQ_125_RACE"))
        assertEquals(VehicleModel.JUPITER_125, vehicleModelOrNull("JUPITER_125"))
        assertEquals(VehicleModel.UNKNOWN, vehicleModelOrNull("UNKNOWN"))
    }

    @Test
    fun `a missing or unrecognised model name is null so the caller picks the fallback`() {
        assertNull(vehicleModelOrNull(null))
        assertNull(vehicleModelOrNull(""))
        assertNull(vehicleModelOrNull("ntorq"))
        assertNull(vehicleModelOrNull(" NTORQ"))
        assertNull(vehicleModelOrNull("Ntorq 125"))
        assertNull(vehicleModelOrNull("NOT_A_MODEL"))
    }
}
