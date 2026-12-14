package dev.tvsopen.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.tvsopen.R

/** Privacy explainer, the app card, and Exit. No section header. */
internal fun LazyListScope.aboutSection(onExit: () -> Unit) {
    item { PrivacyCard() }
    item { BrandCard() }
    item { ExitCard(onExit = onExit) }
}

@Composable
internal fun PrivacyCard(modifier: Modifier = Modifier) {
    var showAbout by remember { mutableStateOf(false) }
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.more_about_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.more_about_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = { showAbout = true }) {
                Text(stringResource(R.string.more_about_read))
            }
        }
    }
    if (showAbout) {
        AlertDialog(
            onDismissRequest = { showAbout = false },
            title = { Text(stringResource(R.string.more_about_title)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        stringResource(R.string.more_about_ble),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.more_about_network),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.more_about_names),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        stringResource(R.string.more_about_logs),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                OutlinedButton(onClick = { showAbout = false }) {
                    Text(stringResource(R.string.more_about_close))
                }
            },
        )
    }
}

@Composable
internal fun BrandCard(modifier: Modifier = Modifier) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // Decorative: the app name follows it.
            Icon(Icons.Filled.Science, null)
            Text(stringResource(R.string.more_brand_name), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.more_brand_tagline),
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun ExitCard(onExit: () -> Unit, modifier: Modifier = Modifier) {
    Card(modifier.fillMaxWidth()) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.more_exit_title), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.more_exit_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onExit) { Text(stringResource(R.string.more_exit_button)) }
        }
    }
}
