package dev.tvsopen.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClusterInputTest {
    @Test
    fun `the remote-control data ids are 0x6B for media and 0x10 for the call switch`() {
        assertEquals(0x6B, ClusterInput.MEDIA_DATA_ID)
        assertEquals(0x10, ClusterInput.CALL_SWITCH_DATA_ID)
        assertEquals(0, ClusterInput.CALL_SWITCH_IDLE)
    }

    @Test
    fun `a change from idle into any command 1 to 4 is a press`() {
        assertEquals(1, ClusterInput.callSwitchPress(0, 1))
        assertEquals(2, ClusterInput.callSwitchPress(0, 2))
        assertEquals(3, ClusterInput.callSwitchPress(0, 3))
        assertEquals(4, ClusterInput.callSwitchPress(0, 4))
    }

    @Test
    fun `a repeated command is not a press`() {
        (1..4).forEach { assertNull("value $it", ClusterInput.callSwitchPress(it, it)) }
    }

    @Test
    fun `one command changing straight into another is a press`() {
        assertEquals(2, ClusterInput.callSwitchPress(1, 2))
        assertEquals(1, ClusterInput.callSwitchPress(4, 1))
    }

    @Test
    fun `idle and out-of-range values are never a press`() {
        assertNull(ClusterInput.callSwitchPress(0, 0))
        assertNull(ClusterInput.callSwitchPress(1, 0))
        assertNull(ClusterInput.callSwitchPress(0, 5))
        assertNull(ClusterInput.callSwitchPress(0, -1))
        assertNull(ClusterInput.callSwitchPress(0, 255))
    }

    @Test
    fun `a stream of repeats yields one press per transition`() {
        var previous = 0
        val presses = ArrayList<Int>()
        for (value in listOf(0, 0, 1, 1, 1, 0, 0, 1, 2, 2, 7, 2, 0)) {
            ClusterInput.callSwitchPress(previous, value)?.let { presses += it }
            previous = value
        }
        // The 2 after the out-of-range 7 is a fresh transition: the previous
        // value is stored even when it is not a command.
        assertEquals(listOf(1, 1, 2, 2), presses)
    }
}
