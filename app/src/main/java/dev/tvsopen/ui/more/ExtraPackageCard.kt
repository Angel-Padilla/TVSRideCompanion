package dev.tvsopen.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.tvsopen.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An installed app the rider can pick as a navigation source. */
private data class InstalledApp(val label: String, val packageName: String)

/**
 * A user-extensible set of package names, stored in one pref.
 *
 * Shared by the extra maps, message and call apps: they differ only in their
 * text, their name hints and which pref [load] / [save] touch. The set is
 * read once and written back on every add or remove.
 */
@Composable
internal fun ExtraPackageCard(
    title: String,
    description: String,
    hints: List<String>,
    load: () -> Set<String>,
    save: (Set<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var packages by remember { mutableStateOf(load()) }
    PackageSummaryCard(
        title = title,
        description = description,
        packages = packages,
        hints = hints,
        onAdd = { packages = packages + it; save(packages) },
        onRemove = { packages = packages - it; save(packages) },
        modifier = modifier,
    )
}

/** Compact entry point; the heavy picker only opens on demand. */
@Composable
private fun PackageSummaryCard(
    title: String,
    description: String,
    packages: Set<String>,
    hints: List<String>,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }

    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                if (packages.isEmpty()) description
                else stringResource(R.string.more_extra_added_list, packages.joinToString(", ")),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = { open = true }) {
                Text(stringResource(R.string.more_extra_manage))
            }
        }
    }

    if (open) {
        PackagePickerDialog(
            title = title,
            current = packages,
            hints = hints,
            onAdd = onAdd,
            onRemove = onRemove,
            onDismiss = { open = false },
        )
    }
}

/** On-demand picker. Package enumeration is I/O and runs off the main thread. */
@Composable
private fun PackagePickerDialog(
    title: String,
    current: Set<String>,
    hints: List<String>,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    var installed by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var input by remember { mutableStateOf("") }
    var manualError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val apps = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            pm.getInstalledPackages(0)
                .mapNotNull { info ->
                    val label = runCatching {
                        info.applicationInfo?.loadLabel(pm)?.toString()
                    }.getOrNull() ?: return@mapNotNull null
                    InstalledApp(label, info.packageName)
                }
                .filter { it.packageName != ctx.packageName }
                .sortedBy { it.label.lowercase() }
        }
        installed = apps
        loading = false
    }

    val query = input.trim().lowercase()
    // Suggestions exclude what's already Added (observed on device: Maps
    // appeared in both lists, its Add button a silent no-op). `current` is
    // a remember key so the pool refreshes on add/remove.
    val matches = remember(query, installed, current) {
        val pool = if (query.isEmpty()) {
            installed.filter { app ->
                val text = "${app.label} ${app.packageName}".lowercase()
                // The "nav" hint also matches Android's own "Navigation Bar"
                // system components, which cannot post a useful notification.
                app.packageName !in current &&
                    !app.packageName.startsWith("com.android.internal") &&
                    !text.contains("navigation bar") &&
                    !text.contains("navbar") &&
                    hints.any { h -> text.contains(h) }
            }
        } else {
            installed.filter {
                it.packageName !in current &&
                    (it.label.lowercase().contains(query) ||
                        it.packageName.lowercase().contains(query))
            }
        }
        pool.take(8)
    }

    // Resolved here so the click handler below only picks one.
    val errorEmpty = stringResource(R.string.more_picker_error_empty)
    val errorLoading = stringResource(R.string.more_picker_error_loading)
    val errorDuplicate = stringResource(R.string.more_picker_error_duplicate)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.more_picker_added), style = MaterialTheme.typography.bodyMedium)
                if (current.isEmpty()) {
                    Text(
                        stringResource(R.string.more_picker_none), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    current.forEach { pkg ->
                        val label = installed.firstOrNull { it.packageName == pkg }?.label
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                if (label != null) {
                                    Text(label, style = MaterialTheme.typography.bodySmall)
                                }
                                Text(
                                    pkg, style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            OutlinedButton(onClick = { onRemove(pkg) }) {
                                Text(stringResource(R.string.more_picker_remove))
                            }
                        }
                    }
                }

                HorizontalDivider()
                Text(stringResource(R.string.more_picker_installed), style = MaterialTheme.typography.bodyMedium)
                when {
                    loading -> Text(
                        stringResource(R.string.more_picker_loading), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    matches.isEmpty() -> Text(
                        if (query.isEmpty()) stringResource(R.string.more_picker_no_likely)
                        else stringResource(R.string.more_picker_no_match),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> {
                        matches.forEach { app ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(app.label, style = MaterialTheme.typography.bodySmall)
                                    Text(
                                        app.packageName, style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                OutlinedButton(onClick = { onAdd(app.packageName) }) {
                                    Text(stringResource(R.string.more_picker_add))
                                }
                            }
                        }
                        if (query.isNotEmpty()) {
                            Text(
                                stringResource(R.string.more_picker_first_matches, matches.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = {
                            input = it
                            manualError = null
                        },
                        label = { Text(stringResource(R.string.more_picker_field)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.size(6.dp))
                    Button(onClick = {
                        val pkg = input.trim()
                        // Validate against the enumerated installed list.
                        // Manual add previously accepted any string, so a
                        // typo (or a test value) persisted forever as a
                        // dead entry in Added — verified on device with a
                        // bogus package. The enumerated list already
                        // excludes this app itself.
                        manualError = when {
                            pkg.isEmpty() -> errorEmpty
                            loading -> errorLoading
                            pkg in current -> errorDuplicate
                            installed.any { it.packageName == pkg } -> {
                                onAdd(pkg)
                                input = ""
                                null
                            }
                            else -> ctx.getString(R.string.more_picker_error_unknown, pkg)
                        }
                    }) { Text(stringResource(R.string.more_picker_add)) }
                }
                manualError?.let { error ->
                    Text(
                        error,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            OutlinedButton(onClick = onDismiss) { Text(stringResource(R.string.more_picker_done)) }
        },
    )
}
