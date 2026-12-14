// Settings changes must not start the ride service without a link.
//
// Toggling Find My or navigation mirroring, saving the rider name, or pressing
// Disconnect while disconnected used to call startForegroundService with an
// action the service then ignored (`bridge?.…` with no bridge). The service
// came up as a foreground service anyway, so its notification appeared with no
// connect asked for. These pin that nothing is sent then, and that the right
// action is sent while connected.

package dev.tvsopen.ui.app

import dev.tvsopen.transport.ConnectionState
import dev.tvsopen.transport.RideService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServiceSendPolicyTest {

    private val notConnected = listOf(ConnectionState.DISCONNECTED, ConnectionState.CONNECTING)

    @Test
    fun `find-my toggles send nothing without a live link`() {
        for (state in notConnected) {
            assertNull(ServiceSendPolicy.findMy(on = true, state = state))
            assertNull(ServiceSendPolicy.findMy(on = false, state = state))
        }
    }

    @Test
    fun `find-my toggles send the matching action while connected`() {
        assertEquals(
            RideService.ACTION_FIND_MY,
            ServiceSendPolicy.findMy(on = true, state = ConnectionState.CONNECTED),
        )
        // Off must send the stop action: sending FIND_MY for both made the
        // switch impossible to turn off from the UI.
        assertEquals(
            RideService.ACTION_STOP_FIND_MY,
            ServiceSendPolicy.findMy(on = false, state = ConnectionState.CONNECTED),
        )
    }

    @Test
    fun `nav mirroring toggles send nothing without a live link`() {
        for (state in notConnected) {
            assertNull(ServiceSendPolicy.navMirroring(on = true, state = state))
            assertNull(ServiceSendPolicy.navMirroring(on = false, state = state))
        }
    }

    @Test
    fun `nav mirroring toggles send the matching action while connected`() {
        assertEquals(
            RideService.ACTION_START_NAV,
            ServiceSendPolicy.navMirroring(on = true, state = ConnectionState.CONNECTED),
        )
        assertEquals(
            RideService.ACTION_STOP_NAV,
            ServiceSendPolicy.navMirroring(on = false, state = ConnectionState.CONNECTED),
        )
    }

    @Test
    fun `a saved rider name is sent only while connected`() {
        for (state in notConnected) assertNull(ServiceSendPolicy.riderName(state))
        assertEquals(
            RideService.ACTION_UPDATE_RIDER_NAME,
            ServiceSendPolicy.riderName(ConnectionState.CONNECTED),
        )
    }

    @Test
    fun `disconnect without a link stops the service instead of starting it`() {
        assertEquals(
            ServiceSendPolicy.DisconnectRoute.STOP_SERVICE,
            ServiceSendPolicy.disconnect(ConnectionState.DISCONNECTED),
        )
    }

    @Test
    fun `disconnect with a link up or coming up sends the disconnect action`() {
        assertEquals(
            ServiceSendPolicy.DisconnectRoute.SEND_ACTION,
            ServiceSendPolicy.disconnect(ConnectionState.CONNECTED),
        )
        assertEquals(
            ServiceSendPolicy.DisconnectRoute.SEND_ACTION,
            ServiceSendPolicy.disconnect(ConnectionState.CONNECTING),
        )
    }
}
