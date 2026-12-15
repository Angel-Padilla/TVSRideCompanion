package dev.tvsopen.ui

import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tvsopen.log.Log
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.transport.RideService
import dev.tvsopen.transport.ScooterPairing
import dev.tvsopen.transport.ScooterScanner
import dev.tvsopen.trip.TripCaptureController
import dev.tvsopen.trip.TripRecordingService
import dev.tvsopen.ui.app.AppActions
import dev.tvsopen.ui.app.AppRoot
import dev.tvsopen.ui.app.AppState
import dev.tvsopen.ui.app.AppViewModel
import dev.tvsopen.ui.app.CompanionAssociation
import dev.tvsopen.ui.app.NotificationAccess
import dev.tvsopen.ui.app.PendingOp
import dev.tvsopen.ui.app.PermissionCoordinator
import dev.tvsopen.ui.app.RideServiceClient
import dev.tvsopen.ui.theme.ThemePrefs

/**
 * Single-activity host: owns the lifecycle and is the composition root.
 *
 * Deliberately thin. The protocol layer is the substance; the UI observes state
 * through [AppViewModel] and sends intents to [RideService]. What stays here is
 * what needs an activity: the permission prompts ([PermissionCoordinator]),
 * the companion-association dialog ([CompanionAssociation]), the scanner, the
 * launch-time reconnect, and exit.
 */
class MainActivity : AppCompatActivity() {

    private val viewModel: AppViewModel by viewModels { AppViewModel.factory(application) }

    // Both register Activity Result launchers in their constructors, so they
    // must be field initializers: registration has to happen before STARTED.
    private val permissions = PermissionCoordinator(
        activity = this,
        execute = { executePendingOp(it) },
        onBlePermanentlyDenied = { viewModel.showBleSettingsNeeded() },
    )
    private val association = CompanionAssociation(this)

    private val service by lazy { RideServiceClient(this) }

    /**
     * Scan state lives on the activity, not inside AppRoot.
     *
     * Both the Connect card and the More tab's Scan button have to open the
     * same scanner, and the permission callback is wired outside AppRoot
     * entirely. Hoisting it keeps one scanner instance for the whole
     * activity, which also means leaving and re-entering the screen resumes the
     * same scan instead of losing the results.
     */
    private val scanning = mutableStateOf(false)
    private val scanner: ScooterScanner by lazy { ScooterScanner(this) }
    private val pairing: ScooterPairing by lazy { ScooterPairing(this) }

    private var autoConnectTried = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Drivers, the log file sink, the ride log, the parked spot and the
        // ride-mode flag are process-wide and are set up in TvsApp.onCreate.
        ThemePrefs.load(this)
        // Rotation does not recreate the activity (the manifest declares
        // configChanges for it), but other configuration changes — dark mode,
        // locale, font scale — and process death still do. Restore the scan
        // screen, the pending permission operation and the auto-connect latch
        // instead of dropping them: a recreation during the permission dialog
        // used to silently cancel whatever the rider had just tapped.
        scanning.value = savedInstanceState?.getBoolean(STATE_SCANNING, false) ?: false
        autoConnectTried = savedInstanceState?.getBoolean(STATE_AUTO_CONNECT_TRIED, false) ?: false
        permissions.restoreState(savedInstanceState)
        Log.i("App", "activity created; drivers registered; theme=${ThemePrefs.mode}")

        val actions = buildActions()
        setContent { Content(actions) }
    }

    /** What the screens can ask the activity to do. */
    private fun buildActions() = AppActions(
        onFindMyChange = viewModel::setFindMy,
        onNavMirrorChange = viewModel::setNavMirroring,
        onRideModeChange = viewModel::setRideMode,
        onRiderNameChange = viewModel::setRiderName,
        onKeepScreenOnChange = viewModel::setKeepScreenOn,
        onAutoConnectChange = { enabled ->
            viewModel.setAutoConnect(enabled)
            if (enabled) {
                RidePrefs.load(this).lastAddress?.let { association.setUp(it, force = true) }
            } else {
                association.stopObserving()
            }
        },
        onConnectionState = viewModel::onConnectionState,
        onScan = { openScanner() },
        onCloseScan = { scanning.value = false },
        onPick = { address, model ->
            scanning.value = false
            viewModel.rememberPick(address, model)
            if (RidePrefs.load(this).autoConnect) association.setUp(address)
            connectTo(address, model)
        },
        onDisconnect = viewModel::disconnect,
        onExit = { exitApp() },
        onLeave = { moveTaskToBack(true) },
        onOpenNotificationAccess = { NotificationAccess.openSettings(this) },
        onRequestCallerIdPermissions = { permissions.requestCallerId() },
        onDismissBleSettings = viewModel::dismissBleSettingsNeeded,
    )

    @Composable
    private fun Content(actions: AppActions) {
        val connection by viewModel.connection.collectAsStateWithLifecycle()
        val parked by viewModel.parked.collectAsStateWithLifecycle()
        val rideMode by viewModel.rideMode.collectAsStateWithLifecycle()
        val findMy by viewModel.findMy.collectAsStateWithLifecycle()
        val navMirroring by viewModel.navMirroring.collectAsStateWithLifecycle()
        val keepScreenOn by viewModel.keepScreenOn.collectAsStateWithLifecycle()
        val riderName by viewModel.riderName.collectAsStateWithLifecycle()
        val autoConnect by viewModel.autoConnect.collectAsStateWithLifecycle()
        val notificationAccess by viewModel.notificationAccess.collectAsStateWithLifecycle()
        val bleSettingsNeeded by viewModel.bleSettingsNeeded.collectAsStateWithLifecycle()

        // Scoped to the resumed lifecycle, so leaving the app clears the
        // flag at once — the toggle must never keep the screen awake from
        // the background.
        LifecycleResumeEffect(keepScreenOn) {
            if (keepScreenOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onPauseOrDispose {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        AppRoot(
            state = AppState(
                connection = connection,
                parked = parked,
                rideMode = rideMode,
                findMy = findMy,
                navMirroring = navMirroring,
                keepScreenOn = keepScreenOn,
                riderName = riderName,
                autoConnect = autoConnect,
                notificationAccess = notificationAccess,
                scanning = scanning.value,
                bleSettingsNeeded = bleSettingsNeeded,
                activeModel = viewModel.activeModel(connection),
                lastModelId = viewModel.lastModelId,
            ),
            actions = actions,
            scanner = scanner,
            pairing = pairing,
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_SCANNING, scanning.value)
        outState.putBoolean(STATE_AUTO_CONNECT_TRIED, autoConnectTried)
        permissions.saveState(outState)
    }

    override fun onResume() {
        super.onResume()
        // The rider grants notification access in system settings and comes
        // back, so a value sampled once in onCreate is permanently stale.
        viewModel.refreshNotificationAccess()
        if (permissions.isFirstRun && permissions.hasBlePermission()) {
            // BLE may already have been granted from the system permission
            // manager before this activity's first resume. Still ask for the
            // remaining first-run permissions once.
            if (!autoConnectTried) {
                autoConnectTried = true
                permissions.requestAllOnFirstRun()
            }
            return
        }
        // Once, on the first resume only. Reconnecting on every resume would
        // fight the user for the GATT link while they are still reading the
        // screen.
        if (!autoConnectTried) {
            autoConnectTried = true
            if (permissions.isFirstRun) {
                // First launch: ask for everything at once, then connect. The
                // permission result handler is what performs the connect, so this
                // deliberately does not also call autoConnectOnLaunch — doing both
                // would start two foreground services for the same cluster.
                permissions.requestAllOnFirstRun()
            } else {
                autoConnectOnLaunch()
            }
        }
    }

    private fun executePendingOp(op: PendingOp) {
        when (op) {
            PendingOp.ConnectRemembered -> connectToRememberedCluster()
            is PendingOp.Connect -> connectTo(
                op.address,
                runCatching { VehicleModel.valueOf(op.modelName) }
                    .getOrDefault(VehicleModel.DEFAULT_MODEL),
            )
            PendingOp.OpenScanner -> openScanner()
        }
    }

    private fun openScanner() {
        if (!permissions.hasBlePermission()) {
            permissions.requestBle(PendingOp.OpenScanner)
            return
        }
        // The switch on ScanScreen reads RidePrefs, so the scan started here
        // must use the same persisted value — otherwise the UI says ON after
        // process death while the scan is still unfiltered.
        scanner.start(RidePrefs.load(this).onlySmartXonnect)
        scanning.value = true
    }

    private fun connectToRememberedCluster() {
        val prefs = RidePrefs.load(this)
        val address = prefs.lastAddress
        if (address.isNullOrBlank()) {
            Toast.makeText(this, "No scooter chosen yet — tap Connect to scan", Toast.LENGTH_LONG)
                .show()
            return
        }
        val model = prefs.lastModelId
            ?.let { runCatching { VehicleModel.valueOf(it) }.getOrNull() }
            ?: VehicleModel.DEFAULT_MODEL
        connectTo(address, model)
    }

    private fun connectTo(address: String, model: VehicleModel) {
        if (!permissions.hasBlePermission()) {
            permissions.requestBle(PendingOp.Connect(address, model.name))
            return
        }
        service.connect(address, model)
    }

    /**
     * Reconnect to the last scooter without scanning, on every launch.
     *
     * The whole point of storing [RidePrefs.lastAddress]. Scanning on each launch
     * would be slower, and on this cluster actively fruitless: it advertises no
     * service UUID, so a UUID-filtered scan finds nothing, and finding it by name
     * means a name that could in principle match something else.
     *
     * The stored address is the only thing that identifies a cluster, so this is
     * also the only path that can reconnect to *your* scooter rather than to
     * whichever cluster happens to be nearest.
     *
     * Failures are silent by design. The cluster is often simply not there — the
     * ignition is off, or the battery is flat — and a toast on every launch would
     * be noise. [RideService] owns the retry and the state the UI shows.
     */
    private fun autoConnectOnLaunch() {
        if (!permissions.hasBlePermission()) {
            Log.i("MainActivity", "auto-connect skipped: Bluetooth not granted")
            return
        }
        val prefs = RidePrefs.load(this)
        if (prefs.lastAddress.isNullOrBlank()) {
            // Genuinely first run, or never connected. Say so once, because
            // otherwise the Home screen just shows "Disconnected" with no
            // explanation of why nothing is happening.
            Log.i("MainActivity", "auto-connect skipped: no scooter stored yet")
            return
        }
        val model = prefs.lastModelId
            ?.let { runCatching { VehicleModel.valueOf(it) }.getOrNull() }
            ?: VehicleModel.DEFAULT_MODEL
        Log.i("MainActivity", "auto-connecting to ${model.displayName}")
        connectToRememberedCluster()
        // Opt-in only: register with Android so a later ignition can connect
        // without the app being opened first.
        prefs.lastAddress?.let { association.setUp(it) }
    }

    /**
     * Explicit exit: stop the foreground service, release companion presence
     * observation (otherwise Android can relaunch the service when the cluster
     * appears), then close every activity. Preferences and rides are kept.
     */
    private fun exitApp() {
        TripCaptureController.stopActive()
        TripRecordingService.stop(this)
        association.stopObserving()
        service.stop()
        finishAffinity()
    }

    private companion object {
        const val STATE_SCANNING = "scanning"
        const val STATE_AUTO_CONNECT_TRIED = "auto_connect_tried"
    }
}
