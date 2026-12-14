package dev.tvsopen.ui

import dev.tvsopen.ui.app.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackNavigationTest {
    @Test
    fun `back closes the scanner before touching tabs`() {
        for (tab in Tab.entries) {
            assertEquals(BackAction.CLOSE_SCAN, BackNavigation.decide(scanning = true, tab = tab))
        }
    }

    @Test
    fun `back from any other tab returns to home`() {
        for (tab in Tab.entries - Tab.HOME) {
            assertEquals(BackAction.GO_HOME, BackNavigation.decide(scanning = false, tab = tab))
        }
    }

    @Test
    fun `back on home asks and never exits directly`() {
        assertEquals(BackAction.ASK_EXIT, BackNavigation.decide(scanning = false, tab = Tab.HOME))
    }

    @Test
    fun `the bottom bar order is Home, More, Overview, Log`() {
        // Home first is what Back returns to; the order is also the bar's.
        assertEquals(listOf(Tab.HOME, Tab.MORE, Tab.OVERVIEW, Tab.LOG), Tab.entries)
    }

    @Test
    fun `dialog names the vehicle only while connected`() {
        assertTrue(exitDialogBody("Ntorq 125").startsWith("Connected to Ntorq 125."))
        assertFalse(exitDialogBody(null).contains("Connected"))
    }
}
