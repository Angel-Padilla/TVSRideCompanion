package dev.tvsopen.ui.app

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.ConnectionSnapshot
import dev.tvsopen.session.ParkedInfo
import dev.tvsopen.session.Session
import dev.tvsopen.transport.ConnectionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the app shell shows, and the settings actions it offers.
 *
 * State comes from the two process-wide sources that already existed:
 * [Session] (written by the ride service and the notification listener) and
 * [RidePrefs]. This class adds no copy of either; it re-exposes their flows and
 * turns a user action into a prefs write plus, when a link is live, a service
 * action (see [ServiceSendPolicy]).
 *
 * Anything that needs an activity — permission prompts, the companion
 * association dialog, starting a connect, exiting — stays in `MainActivity`.
 */
internal class AppViewModel(
    private val prefs: RidePrefs,
    private val service: RideServiceClient,
    private val checkNotificationAccess: () -> Boolean,
) : ViewModel() {

    val connection: StateFlow<ConnectionSnapshot> = Session.connection
    val parked: StateFlow<ParkedInfo?> = Session.parked
    val rideMode: StateFlow<Boolean> = Session.rideMode

    val findMy: StateFlow<Boolean> = prefs.findMyEnabledFlow
    val navMirroring: StateFlow<Boolean> = prefs.navigationMirroringFlow
    val keepScreenOn: StateFlow<Boolean> = prefs.keepScreenOnFlow
    val riderName: StateFlow<String?> = prefs.riderNameFlow
    val autoConnect: StateFlow<Boolean> = prefs.autoConnectFlow

    private val _notificationAccess = MutableStateFlow(false)

    /**
     * Cached, and refreshed on every resume — which is exactly when the rider
     * comes back from granting access in system settings.
     */
    val notificationAccess: StateFlow<Boolean> = _notificationAccess.asStateFlow()

    fun refreshNotificationAccess() {
        _notificationAccess.value = checkNotificationAccess()
    }

    private val _bleSettingsNeeded = MutableStateFlow(false)

    /** Set when Bluetooth was permanently denied; the shell shows the settings dialog. */
    val bleSettingsNeeded: StateFlow<Boolean> = _bleSettingsNeeded.asStateFlow()

    fun showBleSettingsNeeded() { _bleSettingsNeeded.value = true }

    fun dismissBleSettingsNeeded() { _bleSettingsNeeded.value = false }

    val lastModelId: String? get() = prefs.lastModelId

    /**
     * The remembered model is the one the rider chose; the connection's
     * model is UNKNOWN before a link exists, so use the stored value then.
     */
    fun activeModel(connection: ConnectionSnapshot): VehicleModel =
        if (connection.model != VehicleModel.UNKNOWN) {
            connection.model
        } else {
            prefs.lastModelId
                ?.let { runCatching { VehicleModel.valueOf(it) }.getOrNull() }
                ?: VehicleModel.UNKNOWN
        }

    private val linkState: ConnectionState get() = Session.connection.value.state

    /**
     * Persist first, then send only to a live link. A toggle made while
     * disconnected reaches the next link through [onConnectionState].
     */
    fun setFindMy(on: Boolean) {
        prefs.updateFindMyEnabled(on)
        ServiceSendPolicy.findMy(on, linkState)?.let(service::send)
    }

    /** Persist first; a later link picks the pref up in `RideService` on CONNECTED. */
    fun setNavMirroring(on: Boolean) {
        prefs.navigationMirroring = on
        ServiceSendPolicy.navMirroring(on, linkState)?.let(service::send)
    }

    /** `RideService` sends the saved name on every CONNECTED; send now only to a live link. */
    fun setRiderName(name: String?) {
        prefs.updateRiderName(name)
        ServiceSendPolicy.riderName(linkState)?.let(service::send)
    }

    fun setRideMode(on: Boolean) {
        prefs.updateRideMode(on)
        Session.setRideMode(on)
    }

    fun setKeepScreenOn(on: Boolean) = prefs.updateKeepScreenOn(on)

    /** The pref only; the companion association that goes with it needs the activity. */
    fun setAutoConnect(on: Boolean) {
        prefs.autoConnect = on
    }

    fun disconnect() {
        when (ServiceSendPolicy.disconnect(linkState)) {
            ServiceSendPolicy.DisconnectRoute.SEND_ACTION -> service.disconnect()
            ServiceSendPolicy.DisconnectRoute.STOP_SERVICE -> service.stop()
        }
    }

    /**
     * Replay Find-My onto a fresh link. Each connect builds a new bridge with
     * find-my off and the service does not read the pref, so a toggle made
     * while disconnected (or restored after process death) reaches the
     * cluster only through this. Called by the shell on every observed
     * connection state; it acts on CONNECTED.
     */
    fun onConnectionState(state: ConnectionState) {
        ServiceSendPolicy.findMy(prefs.findMyEnabled, state)?.let(service::send)
    }

    /** Remember a scan pick: its per-address model and the last connection. */
    fun rememberPick(address: String, model: VehicleModel) {
        prefs.updateSelectedModel(address, model.name)
        prefs.updateLastConnection(address, model.name)
    }

    companion object {
        fun factory(app: Application): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                AppViewModel(
                    prefs = RidePrefs.load(app),
                    service = RideServiceClient(app),
                    checkNotificationAccess = { NotificationAccess.isGranted(app) },
                )
            }
        }
    }
}
