package dev.tvsopen.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.ConnectionSnapshot
import dev.tvsopen.ui.more.aboutSection
import dev.tvsopen.ui.more.alertsSection
import dev.tvsopen.ui.more.appearanceSection
import dev.tvsopen.ui.more.connectionSection
import dev.tvsopen.ui.more.dataExportSection
import dev.tvsopen.ui.more.keepAliveSection
import dev.tvsopen.ui.more.permissionsSection
import dev.tvsopen.ui.more.ridesSection
import dev.tvsopen.ui.more.testingSection

/**
 * More / settings screen: connection, permissions, alerts, appearance, rides,
 * data export and Home-card preferences. Verification confidence is documented
 * in docs/PROTOCOL.md and docs/NAVIGATION.md, not in the app.
 *
 * Each section lives in `ui/more/` and adds its own header and cards as
 * separate list items, so the list's item spacing applies between them.
 */
@Composable
fun MoreScreen(
    connection: ConnectionSnapshot,
    vehicleModel: VehicleModel,
    riderName: String?,
    onRiderNameChange: (String?) -> Unit,
    keepScreenOn: Boolean,
    onKeepScreenOnChange: (Boolean) -> Unit,
    autoConnect: Boolean,
    onAutoConnectChange: (Boolean) -> Unit,
    notificationAccessGranted: Boolean,
    onOpenNotificationAccess: () -> Unit,
    onScan: () -> Unit,
    onDisconnect: () -> Unit,
    onExit: () -> Unit,
    onRequestCallerIdPermissions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // One load for the whole screen. Several items used to call RidePrefs.load
    // (and LocalContext.current) independently on every recomposition, which
    // multiplied SharedPreferences reads on a screen that is already long.
    val ctx = LocalContext.current
    val prefs = remember { RidePrefs.load(ctx) }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        keepAliveSection(prefs)
        appearanceSection(riderName = riderName, onRiderNameChange = onRiderNameChange)
        ridesSection()
        dataExportSection()
        connectionSection(
            prefs = prefs,
            connection = connection,
            autoConnect = autoConnect,
            onAutoConnectChange = onAutoConnectChange,
            onScan = onScan,
            onDisconnect = onDisconnect,
        )
        permissionsSection(
            prefs = prefs,
            notificationAccessGranted = notificationAccessGranted,
            onOpenNotificationAccess = onOpenNotificationAccess,
        )
        testingSection(
            prefs = prefs,
            vehicleModel = vehicleModel,
            keepScreenOn = keepScreenOn,
            onKeepScreenOnChange = onKeepScreenOnChange,
        )
        alertsSection(prefs = prefs, onRequestCallerIdPermissions = onRequestCallerIdPermissions)
        aboutSection(onExit = onExit)
        item { Spacer(Modifier.height(8.dp)) }
    }
}
