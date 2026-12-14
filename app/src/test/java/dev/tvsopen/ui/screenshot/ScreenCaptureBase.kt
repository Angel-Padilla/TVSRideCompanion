// Host and content for the per-screen screenshot tests.
//
// Screens are hosted the way MainActivity hosts them: TVSRideTheme with the
// persisted ThemeMode (AUTO on a fresh install) and the system dark flag,
// around a Scaffold that supplies the background. The bottom navigation bar is
// not repeated here; MainActivityScreenshotTest captures the assembled app.

package dev.tvsopen.ui.screenshot

import androidx.activity.ComponentActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.takahirom.roborazzi.captureRoboImage
import dev.tvsopen.log.Log
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.Session
import dev.tvsopen.transport.ScooterPairing
import dev.tvsopen.transport.ScooterScanner
import dev.tvsopen.ui.HomeScreen
import dev.tvsopen.ui.MoreScreen
import dev.tvsopen.ui.ScanScreen
import dev.tvsopen.ui.theme.TVSRideTheme
import dev.tvsopen.ui.theme.ThemePrefs
import org.junit.Rule
import org.junit.rules.RuleChain

/** Rule, capture and screen content shared by the per-screen screenshot tests. */
abstract class ScreenCaptureBase {

    protected val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RegisterComposeHostActivity()).around(composeRule)

    protected fun capture(content: @Composable () -> Unit) {
        // The application has already logged its start-up records, each with a
        // wall-clock timestamp. Empty is the only log state that is stable.
        Log.clear()
        composeRule.setContent {
            TVSRideTheme(mode = ThemePrefs.mode, darkTheme = isSystemInDarkTheme()) {
                Scaffold { padding ->
                    Box(Modifier.padding(padding)) { content() }
                }
            }
        }
        composeRule.onRoot().captureRoboImage(roborazziOptions = screenshotOptions)
    }

    private val activity: ComponentActivity get() = composeRule.activity

    /** The model MainActivity shows before any link: the remembered one, else UNKNOWN. */
    private fun activeModel(): VehicleModel =
        RidePrefs.load(activity).lastModelId
            ?.let { runCatching { VehicleModel.valueOf(it) }.getOrNull() }
            ?: VehicleModel.UNKNOWN

    @Composable
    protected fun HomeContent() {
        val prefs = RidePrefs.load(activity)
        val connection by Session.connection.collectAsStateWithLifecycle()
        val parked by Session.parked.collectAsStateWithLifecycle()
        val rideMode by Session.rideMode.collectAsStateWithLifecycle()
        HomeScreen(
            connection = connection,
            parked = parked,
            findMyEnabled = prefs.findMyEnabled,
            vehicleModel = activeModel(),
            navMirroring = prefs.navigationMirroring,
            rideMode = rideMode,
            onFindMyChange = {},
            onNavMirrorChange = {},
            onStartNavigation = {},
            onOpenInAppNav = {},
            onRideModeChange = {},
            onOpenOverview = {},
            onConnect = {},
        )
    }

    @Composable
    protected fun MoreContent() {
        val prefs = RidePrefs.load(activity)
        val connection by Session.connection.collectAsStateWithLifecycle()
        MoreScreen(
            connection = connection,
            vehicleModel = activeModel(),
            riderName = prefs.riderName,
            onRiderNameChange = {},
            keepScreenOn = prefs.keepScreenOn,
            onKeepScreenOnChange = {},
            autoConnect = prefs.autoConnect,
            onAutoConnectChange = {},
            notificationAccessGranted = false,
            onOpenNotificationAccess = {},
            onScan = {},
            onDisconnect = {},
            onExit = {},
            onRequestCallerIdPermissions = {},
        )
    }

    /**
     * The scanner is not started: starting it needs Bluetooth permission and
     * a live scan shows an indeterminate progress animation, which never
     * settles into one frame. This is the "Scan stopped" state.
     */
    @Composable
    protected fun ScanContent() {
        val scanner = remember { ScooterScanner(activity) }
        val pairing = remember { ScooterPairing(activity) }
        ScanScreen(
            scanner = scanner,
            pairing = pairing,
            lastModelId = RidePrefs.load(activity).lastModelId,
            onPick = { _, _ -> },
            onBack = {},
        )
    }
}
