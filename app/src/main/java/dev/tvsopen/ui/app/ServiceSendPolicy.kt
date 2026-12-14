package dev.tvsopen.ui.app

import dev.tvsopen.transport.ConnectionState
import dev.tvsopen.transport.RideService

/**
 * Which [RideService] action a settings change should send, given the link.
 *
 * Every action here is a no-op in the service without a live link
 * (`bridge?.…`, or a rider-name send that checks CONNECTED), but sending one
 * still *starts* the service as a foreground service and posts its
 * notification. The notification must appear only once a connect is asked for,
 * so these are sent only while CONNECTED. Nothing is lost by skipping them
 * otherwise, because each is re-applied when a link reaches CONNECTED:
 *
 * - navigation mirroring: `RideService` reads the pref on CONNECTED and starts
 *   the mirror when it is on; every connect builds a fresh bridge with the
 *   mirror stopped, and DISCONNECTED stops it.
 * - rider name: `RideService` sends it on every CONNECTED.
 * - find-my: the service does not read it; the activity replays it through
 *   [findMy] whenever it observes CONNECTED (see `AppRoot`). Every connect
 *   builds a fresh bridge with find-my off, so a send made before CONNECTED
 *   would have been lost anyway.
 *
 * CONNECTING is treated as not connected: a nav start then would run the
 * mirror loop against a link that cannot take writes yet.
 */
internal object ServiceSendPolicy {

    fun findMy(on: Boolean, state: ConnectionState): String? =
        if (state != ConnectionState.CONNECTED) null
        else if (on) RideService.ACTION_FIND_MY
        else RideService.ACTION_STOP_FIND_MY

    fun navMirroring(on: Boolean, state: ConnectionState): String? =
        if (state != ConnectionState.CONNECTED) null
        else if (on) RideService.ACTION_START_NAV
        else RideService.ACTION_STOP_NAV

    fun riderName(state: ConnectionState): String? =
        if (state == ConnectionState.CONNECTED) RideService.ACTION_UPDATE_RIDER_NAME else null

    enum class DisconnectRoute {
        /** A link is up or coming up: send the service's disconnect action. */
        SEND_ACTION,

        /**
         * No link: stop the service if it is running (idling, or waiting
         * between reconnect attempts) without starting it first.
         */
        STOP_SERVICE,
    }

    /**
     * Disconnect is not simply skipped while DISCONNECTED: the service can
     * still be running then, waiting to retry a dropped link, and Disconnect
     * is how the rider stops that. `stopService` reaches a running service and
     * is a no-op otherwise, so it never posts a notification.
     */
    fun disconnect(state: ConnectionState): DisconnectRoute =
        if (state == ConnectionState.DISCONNECTED) DisconnectRoute.STOP_SERVICE
        else DisconnectRoute.SEND_ACTION
}
