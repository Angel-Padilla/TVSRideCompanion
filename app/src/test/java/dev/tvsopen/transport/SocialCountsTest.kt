package dev.tvsopen.transport

import dev.tvsopen.protocol.NtorqDriver
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.ClusterAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialCountsTest {

    private fun msg(title: String, app: String) = ClusterAlert(ClusterAlert.Kind.MESSAGE, title, app)
    private val tft = NtorqDriver(VehicleModel.NTORQ_150_TFT)

    @Test
    fun `two WhatsApp messages from one chat give 0x11, the summary is not counted`() {
        val c = SocialCounts()
        c.add(msg("Alice", "WhatsApp"))
        c.add(msg("WhatsApp", "WhatsApp"))
        c.add(msg("Alice", "WhatsApp"))
        assertEquals(0x11, c.frame(tft)!![2].toInt())
    }

    @Test
    fun `instagram and messenger are counted, other apps are not`() {
        val c = SocialCounts()
        c.add(msg("x", "Instagram"))
        c.add(msg("y", "Messenger"))
        c.add(msg("z", "Telegram"))
        val f = c.frame(tft)!!
        assertEquals(0x11, f[3].toInt())
        assertEquals(1, f[4].toInt())
    }

    @Test
    fun `clear empties the counts`() {
        val c = SocialCounts()
        c.add(msg("Alice", "WhatsApp"))
        c.clear()
        assertTrue(c.isEmpty())
        assertEquals(0, c.frame(tft)!![2].toInt())
    }

    @Test
    fun `models that show message text get no count frame`() {
        assertNull(SocialCounts().frame(NtorqDriver(VehicleModel.NTORQ)))
    }
}
