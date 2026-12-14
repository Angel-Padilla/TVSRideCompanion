package dev.tvsopen.ui.more

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tvsopen.R
import dev.tvsopen.nav.MapsNotificationListener
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.ui.SectionLabel

/** Notification access, and which extra apps count as navigation sources. */
internal fun LazyListScope.permissionsSection(
    prefs: RidePrefs,
    notificationAccessGranted: Boolean,
    onOpenNotificationAccess: () -> Unit,
) {
    item { SectionLabel(stringResource(R.string.more_section_permissions)) }
    item {
        NotificationAccessCard(
            granted = notificationAccessGranted,
            onOpenNotificationAccess = onOpenNotificationAccess,
        )
    }
    item {
        ExtraPackageCard(
            title = stringResource(R.string.more_extra_maps_title),
            description = stringResource(R.string.more_extra_maps_body),
            hints = MAPS_HINTS,
            load = { prefs.extraMapsPackages },
            save = { prefs.extraMapsPackages = it },
        )
    }
}

/** Package-name fragments that suggest a navigation app. */
private val MAPS_HINTS = listOf("map", "nav", "waze", "osm", "here", "tomtom", "route")

@Composable
internal fun NotificationAccessCard(
    granted: Boolean,
    onOpenNotificationAccess: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            val readerBound by MapsNotificationListener.bound.collectAsStateWithLifecycle()
            Text(
                if (granted)
                    if (readerBound) stringResource(R.string.more_notif_access_receiving)
                    else stringResource(R.string.more_notif_access_unbound)
                else
                    stringResource(R.string.more_notif_access_required),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (!granted) {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onOpenNotificationAccess) {
                    // Decorative: the button's own text names the action.
                    Icon(Icons.Filled.NotificationsActive, null, Modifier.size(18.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(stringResource(R.string.more_notif_access_open))
                }
            }
        }
    }
}
