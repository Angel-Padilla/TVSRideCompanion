package dev.tvsopen.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.ui.HomeCard
import dev.tvsopen.ui.SectionLabel
import dev.tvsopen.ui.SettingSwitchRow

/** Keep-screen-on and the Home card chooser. */
internal fun LazyListScope.testingSection(
    prefs: RidePrefs,
    vehicleModel: VehicleModel,
    keepScreenOn: Boolean,
    onKeepScreenOnChange: (Boolean) -> Unit,
) {
    item { SectionLabel(stringResource(R.string.more_section_testing)) }
    item { KeepScreenOnCard(enabled = keepScreenOn, onChange = onKeepScreenOnChange) }
    if (vehicleModel == VehicleModel.RONIN_U368) {
        item { RoninKeepaliveCard(prefs = prefs) }
    }
    item { HomeCardsCard(prefs = prefs, vehicleModel = vehicleModel) }
}

/** Opt-in `5B 4A` keepalive toggle for Ronin 225 clusters that stay in `5A 18`-only mode otherwise. */
@Composable
internal fun RoninKeepaliveCard(
    prefs: RidePrefs,
    modifier: Modifier = Modifier,
) {
    val enabled by prefs.roninKeepaliveFlow.collectAsStateWithLifecycle()
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            SettingSwitchRow(
                title = stringResource(R.string.more_ronin_keepalive_title),
                subtitle = stringResource(R.string.more_ronin_keepalive_body),
                checked = enabled,
                onCheckedChange = { prefs.roninKeepalive = it },
            )
        }
    }
}

/** Testing aid: keeps the screen awake while the app is open. */
@Composable
internal fun KeepScreenOnCard(
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            SettingSwitchRow(
                title = stringResource(R.string.more_keep_screen_on_title),
                subtitle = stringResource(R.string.more_keep_screen_on_body),
                checked = enabled,
                onCheckedChange = onChange,
            )
        }
    }
}

@Composable
internal fun HomeCardsCard(
    prefs: RidePrefs,
    vehicleModel: VehicleModel,
    modifier: Modifier = Modifier,
) {
    // Key on the model: a connection in the background can change it
    // while More is still composed, and the supported set with it.
    var chosen by remember(vehicleModel) {
        mutableStateOf(
            (prefs.homeCardsOverride?.let { HomeCard.fromKeys(it) }
                ?: HomeCard.defaults(vehicleModel))
                intersect HomeCard.supported(vehicleModel),
        )
    }
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringResource(R.string.more_home_cards_title),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                stringResource(R.string.more_home_cards_body, vehicleModel.displayName),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            HomeCard.supported(vehicleModel).forEach { card ->
                SettingSwitchRow(
                    title = card.label,
                    subtitle = null,
                    checked = card in chosen,
                    onCheckedChange = { on ->
                        chosen = if (on) chosen + card else chosen - card
                        prefs.homeCardsOverride = chosen.map { it.key }.toSet()
                    },
                    titleStyle = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}
