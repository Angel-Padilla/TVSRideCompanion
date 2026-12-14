package dev.tvsopen.transport

import dev.tvsopen.session.ClusterAlert
import dev.tvsopen.transport.PhoneCallAlerts.Action
import dev.tvsopen.transport.PhoneCallAlerts.STATE_IDLE
import dev.tvsopen.transport.PhoneCallAlerts.STATE_OFFHOOK
import dev.tvsopen.transport.PhoneCallAlerts.STATE_RINGING
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneCallAlertsTest {

    private val number = "+910000000000"

    @Suppress("LongParameterList") // mirrors PhoneCallAlerts.decide, each defaulted
    private fun decide(
        state: String? = STATE_RINGING,
        number: String? = this.number,
        canReadNumber: Boolean = true,
        mirrorPhoneCalls: Boolean = true,
        current: ClusterAlert? = null,
        contactName: String? = null,
    ) = PhoneCallAlerts.decide(state, number, canReadNumber, mirrorPhoneCalls, current, contactName)

    private fun posted(title: String, subtitle: String) = Action.Post(
        ClusterAlert(ClusterAlert.Kind.CALL, title = title, subtitle = subtitle, key = PhoneCallAlerts.KEY),
    )

    @Test
    fun `ringing with a number posts the number`() {
        assertEquals(posted(number, number), decide())
    }

    @Test
    fun `a known contact is shown by name with the number underneath`() {
        assertEquals(posted("Test Contact", number), decide(contactName = " Test Contact "))
    }

    @Test
    fun `the numberless first broadcast waits for the second when the number will follow`() {
        assertEquals(Action.None, decide(number = null))
        assertEquals(Action.None, decide(number = "  "))
    }

    @Test
    fun `without call-log access the numberless broadcast still posts an alert`() {
        assertEquals(posted("Incoming call", ""), decide(number = null, canReadNumber = false))
    }

    @Test
    fun `nothing is posted with phone-call mirroring off`() {
        assertEquals(Action.None, decide(mirrorPhoneCalls = false))
    }

    @Test
    fun `a call alert from the dialer's notification is never replaced`() {
        val fromNotification = ClusterAlert(ClusterAlert.Kind.CALL, "Test Contact", number, key = "0|dialer|1")
        assertEquals(Action.None, decide(current = fromNotification))
    }

    @Test
    fun `a message alert on screen does not stop the call`() {
        val message = ClusterAlert(ClusterAlert.Kind.MESSAGE, "Chat", "WhatsApp", key = "0|com.whatsapp|1")
        assertEquals(posted(number, number), decide(current = message))
    }

    @Test
    fun `a repeated broadcast for the same call is not sent twice`() {
        val current = ClusterAlert(ClusterAlert.Kind.CALL, number, number, key = PhoneCallAlerts.KEY)
        assertEquals(Action.None, decide(current = current))
    }

    @Test
    fun `answering or ending the call clears it`() {
        assertEquals(Action.Clear, decide(state = STATE_OFFHOOK))
        assertEquals(Action.Clear, decide(state = STATE_IDLE, mirrorPhoneCalls = false))
    }

    @Test
    fun `an unknown state does nothing`() {
        assertEquals(Action.None, decide(state = null))
        assertEquals(Action.None, decide(state = "SOMETHING"))
    }
}
