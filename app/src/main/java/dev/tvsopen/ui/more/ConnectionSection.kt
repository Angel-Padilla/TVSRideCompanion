package dev.tvsopen.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tvsopen.R
import dev.tvsopen.bikelog.formatShortBikeAddress
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.prefs.setBikeAutoLogEnabled
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.ConnectionSnapshot
import dev.tvsopen.transport.label
import dev.tvsopen.transport.vehicleModelOrNull
import dev.tvsopen.ui.SectionLabel
import dev.tvsopen.ui.SettingSwitchRow

internal const val CONNECTION_AUTO_BIKE_LOG_SWITCH_TAG = "connection_auto_bike_log_switch"

/** Current link, scan/disconnect, presence-based auto-connect, and per-motorcycle auto-logging. */
@Suppress("LongParameterList") // stateless LazyList section forwarding connection state and actions
internal fun LazyListScope.connectionSection(
    prefs: RidePrefs,
    connection: ConnectionSnapshot,
    autoConnect: Boolean,
    onAutoConnectChange: (Boolean) -> Unit,
    onScan: () -> Unit,
    onDisconnect: () -> Unit,
) {
    item { SectionLabel(stringResource(R.string.more_section_connection)) }
    item {
        ConnectionCard(
            prefs = prefs,
            connection = connection,
            autoConnect = autoConnect,
            onAutoConnectChange = onAutoConnectChange,
            onScan = onScan,
            onDisconnect = onDisconnect,
        )
    }
}

@Suppress("LongParameterList") // connection card binding link snapshot, scan/disconnect, and per-bike switches
@Composable
internal fun ConnectionCard(
    prefs: RidePrefs,
    connection: ConnectionSnapshot,
    autoConnect: Boolean,
    onAutoConnectChange: (Boolean) -> Unit,
    onScan: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val autoLogBikes by prefs.autoLogBikesFlow.collectAsStateWithLifecycle()
    val targetAddress = connection.address ?: prefs.lastAddress
    val normalizedTarget = RidePrefs.normalizeBikeAddress(targetAddress)
    val targetModelName = resolveBikeDisplayName(prefs, connection, targetAddress)

    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(connection.model.displayName, style = MaterialTheme.typography.titleMedium)
            // .label, not the enum name: this printed "CONNECTING".
            Text(stringResource(R.string.more_connection_state, connection.state.label))
            connection.address?.let { Text(stringResource(R.string.more_connection_mac, it)) }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onScan, modifier = Modifier.weight(1f)) {
                    // Decorative: the button's own text names the action.
                    Icon(Icons.Filled.Bluetooth, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.more_connection_scan))
                }
                OutlinedButton(onClick = onDisconnect, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.more_connection_disconnect))
                }
            }
            HorizontalDivider()
            SettingSwitchRow(
                title = stringResource(R.string.more_auto_connect_title),
                subtitle = stringResource(R.string.more_auto_connect_body),
                checked = autoConnect,
                onCheckedChange = onAutoConnectChange,
            )
            if (normalizedTarget != null) {
                HorizontalDivider()
                SettingSwitchRow(
                    title = stringResource(R.string.more_auto_bike_log_title),
                    subtitle = stringResource(
                        R.string.more_auto_bike_log_body,
                        targetModelName,
                        formatShortBikeAddress(normalizedTarget),
                    ),
                    checked = normalizedTarget in autoLogBikes,
                    onCheckedChange = { prefs.setBikeAutoLogEnabled(normalizedTarget, it) },
                    modifier = Modifier.testTag(CONNECTION_AUTO_BIKE_LOG_SWITCH_TAG),
                )
            }
        }
    }
}

private fun resolveBikeDisplayName(
    prefs: RidePrefs,
    connection: ConnectionSnapshot,
    targetAddress: String?,
): String {
    if (connection.address != null && connection.model != VehicleModel.UNKNOWN) {
        return connection.model.displayName
    }
    val modelId = targetAddress?.let(prefs::selectedModel) ?: prefs.lastModelId
    return vehicleModelOrNull(modelId)?.displayName ?: connection.model.displayName
}
