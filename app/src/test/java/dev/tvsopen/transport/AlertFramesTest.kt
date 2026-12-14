package dev.tvsopen.transport

import dev.tvsopen.protocol.Capabilities
import dev.tvsopen.protocol.Confidence
import dev.tvsopen.protocol.DashState
import dev.tvsopen.protocol.DecodedFrame
import dev.tvsopen.protocol.NavStep
import dev.tvsopen.protocol.ProtocolDriver
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.ClusterAlert
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AlertFramesTest {

    /** Records what the alert mapping asked for and answers with canned frames. */
    private class FakeDriver(
        private val callerFrames: List<ByteArray> = emptyList(),
        private val sms: ByteArray? = null,
    ) : ProtocolDriver {
        val callerCalls = ArrayList<Triple<String, String?, String?>>()
        val smsCalls = ArrayList<String>()

        override val model = VehicleModel.UNKNOWN
        override val capabilities = Capabilities()
        override fun confidence(): Map<String, Confidence> = emptyMap()
        override fun acceptsStartId(startId: Int) = false
        override fun decode(raw: ByteArray): DecodedFrame? = null
        override fun buildPing(state: DashState): ByteArray? = null
        override fun buildNavControl(nav: NavStep): ByteArray? = null
        override fun buildNavText(nav: NavStep): ByteArray? = null
        override fun buildTextRow(row: Int, text: String): ByteArray? = null
        override fun buildChallengeResponse(challenge: ByteArray): ByteArray? = null

        override fun buildCallerFrames(
            number: String,
            countryCode: String?,
            name: String?,
        ): List<ByteArray> {
            callerCalls += Triple(number, countryCode, name)
            return callerFrames
        }

        override fun buildSms(text: String): ByteArray? {
            smsCalls += text
            return sms
        }
    }

    /** A 20-byte `0x5B` text row: id, ASCII, zero padding, `0xFF` terminator. */
    private fun textRow(dataId: Int, ascii: String): ByteArray {
        val b = ByteArray(20)
        b[0] = 0x5B
        b[1] = dataId.toByte()
        ascii.forEachIndexed { i, c -> b[2 + i] = c.code.toByte() }
        b[19] = 0xFF.toByte()
        return b
    }

    private fun call(title: String, subtitle: String) =
        ClusterAlert(ClusterAlert.Kind.CALL, title, subtitle)

    private fun message(title: String, subtitle: String = "") =
        ClusterAlert(ClusterAlert.Kind.MESSAGE, title, subtitle)

    // ---- number and name ----

    @Test
    fun `the number is what follows the last middle dot, trimmed`() {
        assertEquals("5551234", AlertFrames.callNumber(call("Asha", "Mobile · 5551234")))
        assertEquals("5551234", AlertFrames.callNumber(call("Asha", "A · B ·  5551234  ")))
    }

    @Test
    fun `a subtitle with no dot is the number as written`() {
        assertEquals("5551234", AlertFrames.callNumber(call("Asha", "5551234")))
        // No dot: substringAfterLast returns the whole string, which is then trimmed.
        assertEquals("5551234", AlertFrames.callNumber(call("Asha", " 5551234 ")))
    }

    @Test
    fun `a blank tail falls back to the whole untrimmed subtitle`() {
        assertEquals("Mobile · ", AlertFrames.callNumber(call("Asha", "Mobile · ")))
        assertEquals("", AlertFrames.callNumber(call("Asha", "")))
        assertEquals("  ", AlertFrames.callNumber(call("Asha", "  ")))
    }

    @Test
    fun `the name is the title unless blank or the same as the number`() {
        assertEquals("Asha", AlertFrames.callName(call("Asha", "5551234"), "5551234"))
        assertNull(AlertFrames.callName(call("5551234", "5551234"), "5551234"))
        assertNull(AlertFrames.callName(call("", "5551234"), "5551234"))
        assertNull(AlertFrames.callName(call("   ", "5551234"), "5551234"))
    }

    // ---- calls ----

    @Test
    fun `a call is mirrored with the driver's frames, all of them, in order`() {
        val a = byteArrayOf(1)
        val b = byteArrayOf(2)
        val c = byteArrayOf(3)
        val driver = FakeDriver(callerFrames = listOf(a, b, c))

        val plan = AlertFrames.plan(driver, call("Asha", "Mobile · 5551234"))

        assertEquals(listOf(Triple("5551234", null, "Asha")), driver.callerCalls)
        assertEquals(3, plan.frames.size)
        assertSame(a, plan.frames[0])
        assertSame(b, plan.frames[1])
        assertSame(c, plan.frames[2])
        assertEquals("cluster call alert: mirrored (3 frames)", plan.logLine)
        assertEquals(emptyList<String>(), driver.smsCalls)
    }

    @Test
    fun `a call from a bare number passes no name to the driver`() {
        val driver = FakeDriver(callerFrames = listOf(byteArrayOf(1)))

        val plan = AlertFrames.plan(driver, call("5551234", "5551234"))

        assertEquals(listOf(Triple<String, String?, String?>("5551234", null, null)), driver.callerCalls)
        assertEquals("cluster call alert: mirrored (1 frames)", plan.logLine)
    }

    @Test
    fun `with no driver frames a call falls back to one caller text row of name and number`() {
        val plan = AlertFrames.plan(FakeDriver(), call("Asha", "Mobile · 5551234"))

        assertEquals(1, plan.frames.size)
        assertArrayEquals(textRow(0x43, "Asha 5551234"), plan.frames[0])
        assertNull(plan.logLine)
    }

    @Test
    fun `the fallback row is the number alone when there is no name`() {
        val plan = AlertFrames.plan(FakeDriver(), call("5551234", "5551234"))

        assertEquals(1, plan.frames.size)
        assertArrayEquals(textRow(0x43, "5551234"), plan.frames[0])
        assertNull(plan.logLine)
    }

    @Test
    fun `the fallback row is the title when the number is blank`() {
        // Blank subtitle: number is "", and a blank title gives no name either,
        // so the text is number.ifBlank { title } = the (blank) title.
        val plan = AlertFrames.plan(FakeDriver(), call("", ""))

        assertEquals(1, plan.frames.size)
        assertArrayEquals(textRow(0x43, ""), plan.frames[0])
    }

    // ---- messages ----

    @Test
    fun `a message is the driver's sms frame for the first 17 characters of the title`() {
        val sms = byteArrayOf(9, 9)
        val driver = FakeDriver(sms = sms)

        val plan = AlertFrames.plan(driver, message("ABCDEFGHIJKLMNOPQRSTUVWXYZ", "ignored"))

        assertEquals(listOf("ABCDEFGHIJKLMNOPQ"), driver.smsCalls)
        assertEquals(1, plan.frames.size)
        assertSame(sms, plan.frames[0])
        assertEquals("cluster message alert: mirrored", plan.logLine)
        assertEquals(0, driver.callerCalls.size)
    }

    @Test
    fun `a short message title is passed whole`() {
        val driver = FakeDriver(sms = byteArrayOf(9))

        AlertFrames.plan(driver, message("Hi"))

        assertEquals(listOf("Hi"), driver.smsCalls)
    }

    @Test
    fun `with no driver sms a message falls back to one sms text row and is still logged`() {
        val plan = AlertFrames.plan(FakeDriver(), message("ABCDEFGHIJKLMNOPQRSTUVWXYZ"))

        assertEquals(1, plan.frames.size)
        assertArrayEquals(textRow(0x53, "ABCDEFGHIJKLMNOPQ"), plan.frames[0])
        assertEquals("cluster message alert: mirrored", plan.logLine)
    }

    @Test
    fun `the message width is 17 characters`() {
        assertEquals(17, AlertFrames.MESSAGE_CHARS)
    }
}
