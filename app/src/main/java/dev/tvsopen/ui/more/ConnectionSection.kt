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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.tvsopen.R
import dev.tvsopen.session.ConnectionSnapshot
import dev.tvsopen.transport.label
import dev.tvsopen.ui.SectionLabel
import dev.tvsopen.ui.SettingSwitchRow

/** Current link, scan/disconnect, and presence-based auto-connect. */
internal fun LazyListScope.connectionSection(
    connection: ConnectionSnapshot,
    autoConnect: Boolean,
    onAutoConnectChange: (Boolean) -> Unit,
    onScan: () -> Unit,
    onDisconnect: () -> Unit,
) {
    item { SectionLabel(stringResource(R.string.more_section_connection)) }
    item {
        ConnectionCard(
            connection = connection,
            autoConnect = autoConnect,
            onAutoConnectChange = onAutoConnectChange,
            onScan = onScan,
            onDisconnect = onDisconnect,
        )
    }
}

@Composable
internal fun ConnectionCard(
    connection: ConnectionSnapshot,
    autoConnect: Boolean,
    onAutoConnectChange: (Boolean) -> Unit,
    onScan: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
        }
    }
}
