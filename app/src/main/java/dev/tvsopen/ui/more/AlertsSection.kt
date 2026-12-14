package dev.tvsopen.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tvsopen.R
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.ui.SectionLabel
import dev.tvsopen.ui.SettingSwitchRow

/** Call and message mirroring, and the extra apps each one listens to. */
internal fun LazyListScope.alertsSection(
    prefs: RidePrefs,
    onRequestCallerIdPermissions: () -> Unit,
) {
    item { SectionLabel(stringResource(R.string.more_section_alerts)) }
    item { AlertsCard(prefs = prefs, onRequestCallerIdPermissions = onRequestCallerIdPermissions) }
    item {
        ExtraPackageCard(
            title = stringResource(R.string.more_extra_messages_title),
            description = stringResource(R.string.more_extra_messages_body),
            hints = MESSAGE_HINTS,
            load = { prefs.extraMessagePackages },
            save = { prefs.extraMessagePackages = it },
        )
    }
    item {
        ExtraPackageCard(
            title = stringResource(R.string.more_extra_calls_title),
            description = stringResource(R.string.more_extra_calls_body),
            hints = CALL_HINTS,
            load = { prefs.extraCallPackages },
            save = { prefs.extraCallPackages = it },
        )
    }
}

/** Package-name fragments that suggest a messaging app. */
private val MESSAGE_HINTS = listOf(
    "whatsapp", "telegram", "message", "messenger", "signal",
    "discord", "slack", "chat", "sms",
)

/** Package-name fragments that suggest a calling app. */
private val CALL_HINTS = listOf("whatsapp", "telegram", "call", "phone", "dialer", "meet", "duo")

@Composable
internal fun AlertsCard(
    prefs: RidePrefs,
    onRequestCallerIdPermissions: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Observed, not copied: the permission result reverts the pref
    // when a caller-ID permission is declined, and this switch must
    // pick that up instead of keeping the optimistic On it was
    // flipped with.
    val mirrorCalls by prefs.mirrorPhoneCallsFlow.collectAsStateWithLifecycle()
    var mirrorMessages by remember { mutableStateOf(prefs.mirrorMessages) }
    var anyApp by remember { mutableStateOf(prefs.mirrorAnyAppNotifications) }
    var mirrorText by remember { mutableStateOf(prefs.mirrorMessageText) }
    var callDetails by remember { mutableStateOf(prefs.mirrorCallDetails) }
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SettingSwitchRow(
                title = stringResource(R.string.more_alert_calls_title),
                subtitle = stringResource(R.string.more_alert_calls_body),
                checked = mirrorCalls,
                onCheckedChange = {
                    prefs.mirrorPhoneCalls = it
                    // Re-ask here: these were only in the
                    // first-run batch, so declining once used
                    // to leave an ON switch with no permission
                    // behind it and no way back.
                    if (it) onRequestCallerIdPermissions()
                },
            )
            HorizontalDivider()
            SettingSwitchRow(
                title = stringResource(R.string.more_alert_messages_title),
                subtitle = stringResource(R.string.more_alert_messages_body),
                checked = mirrorMessages,
                onCheckedChange = {
                    mirrorMessages = it
                    prefs.mirrorMessages = it
                },
            )
            HorizontalDivider()
            SettingSwitchRow(
                title = stringResource(R.string.more_alert_any_app_title),
                subtitle = stringResource(R.string.more_alert_any_app_body),
                checked = anyApp,
                onCheckedChange = {
                    anyApp = it
                    prefs.mirrorAnyAppNotifications = it
                },
            )
            HorizontalDivider()
            SettingSwitchRow(
                title = stringResource(R.string.more_alert_sms_text_title),
                subtitle = stringResource(R.string.more_alert_sms_text_body),
                checked = mirrorText,
                onCheckedChange = {
                    mirrorText = it
                    prefs.mirrorMessageText = it
                },
            )
            HorizontalDivider()
            SettingSwitchRow(
                title = stringResource(R.string.more_alert_call_type_title),
                subtitle = stringResource(R.string.more_alert_call_type_body),
                checked = callDetails,
                onCheckedChange = {
                    callDetails = it
                    prefs.mirrorCallDetails = it
                },
            )
        }
    }
}
