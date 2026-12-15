package dev.tvsopen.ui.app

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.ConnectionSnapshot
import dev.tvsopen.session.ParkedInfo
import dev.tvsopen.transport.ConnectionState
import dev.tvsopen.transport.ScooterPairing
import dev.tvsopen.transport.ScooterScanner
import dev.tvsopen.ui.BackAction
import dev.tvsopen.ui.BackNavigation
import dev.tvsopen.ui.ExitConfirmDialog
import dev.tvsopen.ui.HomeScreen
import dev.tvsopen.ui.LogScreen
import dev.tvsopen.ui.MapNavScreen
import dev.tvsopen.ui.MoreScreen
import dev.tvsopen.ui.NavAppPicker
import dev.tvsopen.ui.OverviewScreen
import dev.tvsopen.ui.ScanScreen
import dev.tvsopen.ui.theme.TVSRideTheme
import dev.tvsopen.ui.trip.TripRecordScreen
import dev.tvsopen.ui.theme.ThemePrefs

/** Bottom-bar destinations, in bar order. Back returns to the first. */
enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Filled.Home),
    MORE("More", Icons.Filled.MoreHoriz),
    OVERVIEW("Overview", Icons.Filled.Speed),
    LOG("Log", Icons.AutoMirrored.Filled.Article),
}

/** Saved by name, so a reordering of [Tab] cannot restore the wrong destination. */
private val TabSaver = Saver<Tab, String>(save = { it.name }, restore = { Tab.valueOf(it) })

/** Everything the app shell displays. */
@Immutable
internal data class AppState(
    val connection: ConnectionSnapshot,
    val parked: ParkedInfo?,
    val rideMode: Boolean,
    val findMy: Boolean,
    val navMirroring: Boolean,
    val keepScreenOn: Boolean,
    val riderName: String?,
    val autoConnect: Boolean,
    val notificationAccess: Boolean,
    val scanning: Boolean,
    val bleSettingsNeeded: Boolean,
    val activeModel: VehicleModel,
    val lastModelId: String?,
)

/** What the app shell can ask for. */
@Suppress("LongParameterList") // one field per request; bundling them keeps AppRoot's signature short
internal class AppActions(
    val onFindMyChange: (Boolean) -> Unit,
    val onNavMirrorChange: (Boolean) -> Unit,
    val onRideModeChange: (Boolean) -> Unit,
    val onRiderNameChange: (String?) -> Unit,
    val onKeepScreenOnChange: (Boolean) -> Unit,
    val onAutoConnectChange: (Boolean) -> Unit,
    val onConnectionState: (ConnectionState) -> Unit,
    val onScan: () -> Unit,
    val onCloseScan: () -> Unit,
    val onPick: (address: String, model: VehicleModel) -> Unit,
    val onDisconnect: () -> Unit,
    val onExit: () -> Unit,
    val onLeave: () -> Unit,
    val onOpenNotificationAccess: () -> Unit,
    val onRequestCallerIdPermissions: () -> Unit,
    val onDismissBleSettings: () -> Unit,
)

/**
 * The app shell: bottom navigation, the full-screen takeovers (scanner,
 * in-app navigation) and the shell-level dialogs.
 *
 * Applies [TVSRideTheme] itself; the activity must not wrap it again, or the
 * outer and inner instances can disagree after a theme change.
 */
@Composable
internal fun AppRoot(
    state: AppState,
    actions: AppActions,
    scanner: ScooterScanner,
    pairing: ScooterPairing,
) {
    var tab by rememberSaveable(stateSaver = TabSaver) { mutableStateOf(Tab.HOME) }
    var showNavPicker by rememberSaveable { mutableStateOf(false) }
    var showInAppNav by rememberSaveable { mutableStateOf(false) }
    var showTripRecord by rememberSaveable { mutableStateOf(false) }
    var showExitConfirm by rememberSaveable { mutableStateOf(false) }
    val connection = state.connection

    // System Back walks Scan -> Home -> exit dialog and never exits by
    // itself. An open dialog takes Back first and dismisses, so this
    // handler does not need a case for it.
    BackHandler {
        when (BackNavigation.decide(state.scanning, tab)) {
            BackAction.CLOSE_SCAN -> actions.onCloseScan()
            BackAction.GO_HOME -> tab = Tab.HOME
            BackAction.ASK_EXIT -> showExitConfirm = true
        }
    }

    // Everything the UI shows comes from the process-scoped Session and
    // RidePrefs. Telemetry and HUD are deliberately NOT collected at the
    // root: telemetry republishes on every inbound BLE frame, so collecting
    // it here recomposed every tab and the nav bar. The leaf composables
    // that display those values collect them instead.

    // Replays Find-My onto each fresh link (the service does not read that
    // pref). Keyed on the state alone: a toggle while connected is sent by
    // its click handler, so keying on the toggle too sent it twice.
    // Navigation mirroring needs no replay here: RideService reads its pref
    // on CONNECTED.
    LaunchedEffect(connection.state) {
        actions.onConnectionState(connection.state)
    }

    TVSRideTheme(mode = ThemePrefs.mode, darkTheme = isSystemInDarkTheme()) {
        Scaffold(
            bottomBar = {
                // Hidden while the scanner is open. The scan screen is a
                // full-screen takeover with its own back arrow, so a live
                // nav bar underneath was an affordance that lied: tapping a
                // tab highlighted it and left you exactly where you were.
                if (!state.scanning && !showInAppNav && !showTripRecord) NavigationBar {
                    Tab.entries.forEach { item ->
                        NavigationBarItem(
                            selected = tab == item,
                            onClick = { tab = item },
                            icon = { Icon(item.icon, contentDescription = item.label) },
                            label = { Text(item.label) },
                        )
                    }
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding)) {
                if (showTripRecord) {
                    TripRecordScreen(vehicleModel = state.activeModel, onClose = { showTripRecord = false })
                } else if (showInAppNav) {
                    MapNavScreen(onClose = { showInAppNav = false })
                } else if (state.scanning) {
                    // Full-screen takeover rather than a dialog: the scan has
                    // a filter switch, a list and a model picker, and a
                    // dialog would either clip or cover the nav bar.
                    ScanScreen(
                        scanner = scanner,
                        pairing = pairing,
                        lastModelId = state.lastModelId,
                        onPick = actions.onPick,
                        onBack = actions.onCloseScan,
                    )
                } else {
                    when (tab) {
                        Tab.HOME -> HomeScreen(
                            connection = connection,
                            parked = state.parked,
                            rideMode = state.rideMode,
                            findMyEnabled = state.findMy,
                            vehicleModel = state.activeModel,
                            navMirroring = state.navMirroring,
                            onStartNavigation = { showNavPicker = true },
                            onOpenInAppNav = { showInAppNav = true },
                            onFindMyChange = actions.onFindMyChange,
                            onNavMirrorChange = actions.onNavMirrorChange,
                            onRideModeChange = actions.onRideModeChange,
                            onOpenOverview = { tab = Tab.OVERVIEW },
                            // The Connect card opens the scanner. It used to
                            // send ACTION_CONNECT with no address, which the
                            // service logged and ignored.
                            onConnect = actions.onScan,
                            onOpenTripRecord = { showTripRecord = true },
                        )
                        Tab.MORE -> MoreScreen(
                            connection = connection,
                            vehicleModel = state.activeModel,
                            riderName = state.riderName,
                            onRiderNameChange = actions.onRiderNameChange,
                            keepScreenOn = state.keepScreenOn,
                            onKeepScreenOnChange = actions.onKeepScreenOnChange,
                            autoConnect = state.autoConnect,
                            onAutoConnectChange = actions.onAutoConnectChange,
                            notificationAccessGranted = state.notificationAccess,
                            onOpenNotificationAccess = actions.onOpenNotificationAccess,
                            onScan = actions.onScan,
                            onDisconnect = actions.onDisconnect,
                            onExit = actions.onExit,
                            onRequestCallerIdPermissions = actions.onRequestCallerIdPermissions,
                        )
                        Tab.OVERVIEW -> OverviewScreen()
                        Tab.LOG -> LogScreen()
                    }
                }
            }
        }
        if (showNavPicker) NavAppPicker(onDismiss = { showNavPicker = false })
        if (showExitConfirm) {
            ExitConfirmDialog(
                connectedTo = if (connection.state == ConnectionState.CONNECTED) {
                    if (state.activeModel != VehicleModel.UNKNOWN) state.activeModel.displayName
                    else "the scooter"
                } else {
                    null
                },
                onStopAndExit = actions.onExit,
                onKeepRunning = { showExitConfirm = false; actions.onLeave() },
                onDismiss = { showExitConfirm = false },
            )
        }
        if (state.bleSettingsNeeded) {
            val ctx = LocalContext.current
            AlertDialog(
                onDismissRequest = actions.onDismissBleSettings,
                title = { Text("Bluetooth permission needed") },
                text = {
                    Text(
                        "TVSRide can't connect to the scooter without " +
                            "Bluetooth permission, and Android won't ask " +
                            "again. Turn it back on in system settings.",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            actions.onDismissBleSettings()
                            runCatching {
                                ctx.startActivity(
                                    Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.parse("package:${ctx.packageName}"),
                                    ),
                                )
                            }
                        },
                    ) { Text("Open settings") }
                },
                dismissButton = {
                    TextButton(onClick = actions.onDismissBleSettings) {
                        Text("Not now")
                    }
                },
            )
        }
    }
}
