package dev.tvsopen.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectPolicyTest {
    @Test
    fun `the backoff is 5 10 20 40 seconds then a minute for the rest`() {
        val expected = listOf(
            5_000L, 10_000L, 20_000L, 40_000L,
            60_000L, 60_000L, 60_000L, 60_000L, 60_000L, 60_000L,
        )
        assertEquals(expected, (0 until 10).map { ReconnectPolicy.delayMs(it) })
    }

    @Test
    fun `there are ten attempts`() {
        assertEquals(10, ReconnectPolicy.MAX_ATTEMPTS)
    }

    @Test
    fun `attempts zero to nine are live and ten onward is exhausted`() {
        (0..9).forEach { assertFalse("attempt $it", ReconnectPolicy.isExhausted(it)) }
        assertTrue(ReconnectPolicy.isExhausted(10))
        assertTrue(ReconnectPolicy.isExhausted(11))
        assertTrue(ReconnectPolicy.isExhausted(Int.MAX_VALUE))
    }

    @Test
    fun `a delay past the table throws as the inline array access did`() {
        assertThrows(ArrayIndexOutOfBoundsException::class.java) { ReconnectPolicy.delayMs(10) }
        assertThrows(ArrayIndexOutOfBoundsException::class.java) { ReconnectPolicy.delayMs(-1) }
    }
}
