package dev.tvsopen.transport

import org.junit.Assert.assertEquals
import org.junit.Test

class BondFailureTest {
    @Test
    fun `the three known AOSP reasons have their own text`() {
        assertEquals(
            "Disconnected while pairing — the scooter may have left pair mode",
            BondFailure.describe(3),
        )
        assertEquals(
            "Authentication failed; forget the device and pair again",
            BondFailure.describe(4),
        )
        assertEquals("The scooter rejected the pairing request", BondFailure.describe(5))
    }

    @Test
    fun `any other reason is reported as its number`() {
        assertEquals("Pairing failed (reason 0)", BondFailure.describe(0))
        assertEquals("Pairing failed (reason 1)", BondFailure.describe(1))
        assertEquals("Pairing failed (reason 2)", BondFailure.describe(2))
        assertEquals("Pairing failed (reason 6)", BondFailure.describe(6))
        assertEquals("Pairing failed (reason 9)", BondFailure.describe(9))
        // BluetoothDevice.ERROR, the default when the extra is absent.
        assertEquals("Pairing failed (reason -2147483648)", BondFailure.describe(Int.MIN_VALUE))
    }
}
