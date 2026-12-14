package dev.tvsopen.session

import dev.tvsopen.session.ClusterAlert.Kind.CALL
import dev.tvsopen.session.ClusterAlert.Kind.MESSAGE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextAlertTest {

    private val call = ClusterAlert(CALL, "Test Contact", "+910000000000", key = "dialer")
    private val otherCall = ClusterAlert(CALL, "Other Contact", "+910000000001", key = "dialer2")
    private val message = ClusterAlert(MESSAGE, "Chat", "WhatsApp", key = "wa")
    private val callerIdPopup = ClusterAlert(MESSAGE, "Test Contact", "Truecaller", key = "truecaller")

    @Test
    fun `a message posted during a call does not replace it`() {
        assertEquals(call, nextAlert(call, callerIdPopup))
        assertEquals(call, nextAlert(call, message))
    }

    @Test
    fun `a call replaces a message and a newer call`() {
        assertEquals(call, nextAlert(message, call))
        assertEquals(otherCall, nextAlert(call, otherCall))
    }

    @Test
    fun `messages replace each other and anything replaces nothing`() {
        assertEquals(callerIdPopup, nextAlert(message, callerIdPopup))
        assertEquals(message, nextAlert(null, message))
    }

    @Test
    fun `clearing always clears`() {
        assertNull(nextAlert(call, null))
        assertNull(nextAlert(message, null))
    }
}
