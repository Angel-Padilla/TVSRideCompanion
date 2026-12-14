// The operation waiting on a permission answer survives activity recreation
// only through this encoding, so a round trip must be lossless.

package dev.tvsopen.ui.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PendingOpCodecTest {

    @Test
    fun `every pending operation survives a round trip`() {
        val ops = listOf(
            PendingOp.ConnectRemembered,
            PendingOp.OpenScanner,
            PendingOp.Connect("AA:BB:CC:DD:EE:FF", "NTORQ_125_RACE"),
        )
        for (op in ops) assertEquals(op, PendingOp.decode(PendingOp.encode(op)))
    }

    @Test
    fun `only the first separator splits a connect entry`() {
        val op = PendingOp.Connect("AA:BB:CC:DD:EE:FF", "MODEL|WITH|BARS")
        assertEquals(op, PendingOp.decode(PendingOp.encode(op)))
    }

    @Test
    fun `unknown or malformed entries decode to nothing`() {
        assertNull(PendingOp.decode(""))
        assertNull(PendingOp.decode("connect:no-separator"))
        // The removed service-action case: restored state from before it
        // was removed is dropped rather than misread.
        assertNull(PendingOp.decode("send:dev.tvsopen.FIND_MY"))
    }
}
