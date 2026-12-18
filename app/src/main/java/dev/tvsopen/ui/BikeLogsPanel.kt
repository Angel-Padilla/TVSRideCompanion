package dev.tvsopen.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tvsopen.bikelog.ActiveBikeLogStatus
import dev.tvsopen.bikelog.BikeLogExportFormat
import dev.tvsopen.bikelog.BikeLogExporter
import dev.tvsopen.bikelog.BikeLogManager
import dev.tvsopen.bikelog.BikeLogSummary
import dev.tvsopen.bikelog.formatShortBikeAddress
import dev.tvsopen.log.Log
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.prefs.setBikeAutoLogEnabled
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.ConnectionSnapshot
import dev.tvsopen.session.Session
import dev.tvsopen.transport.vehicleModelOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

internal const val BIKE_LOGS_PANEL_TAG = "bike_logs_panel"
internal const val BIKE_LOG_FORMAT_CHIP_PREFIX = "bike_log_format_"
internal const val BIKE_LOG_EXPORT_BTN_PREFIX = "bike_log_export_"
internal const val BIKE_LOG_DELETE_BTN_PREFIX = "bike_log_delete_"
internal const val BIKE_LOG_TOGGLE_PREFIX = "bike_log_toggle_"

private const val TAG = "BikeLogsUI"
private const val BYTES_PER_KB = 1024L
private const val BYTES_PER_MB = 1024L * 1024L
private const val SECONDS_PER_MIN = 60L
private const val MILLIS_PER_SEC = 1000L

internal data class KnownBikeEntry(
    val address: String,
    val displayName: String,
    val enabled: Boolean,
)

/**
 * Saved & live per-motorcycle connection logs view inside [LogScreen].
 *
 * Lets riders opt individual motorcycles into automatic connection logging,
 * monitor active `.jsonl.gz` compression in real time, and export any log
 * decompressed as CSV, JSON, or JSONL.
 */
@Composable
internal fun BikeLogsPanel(
    manager: BikeLogManager,
    prefs: RidePrefs,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val connection by Session.connection.collectAsStateWithLifecycle()
    val autoLogBikes by prefs.autoLogBikesFlow.collectAsStateWithLifecycle()
    val activeLog by manager.activeLog.collectAsStateWithLifecycle()
    val savedLogs by manager.savedLogs.collectAsStateWithLifecycle()

    var formatId by rememberSaveable { mutableStateOf(BikeLogExportFormat.CSV.id) }
    val selectedFormat = BikeLogExportFormat.entries.firstOrNull { it.id == formatId } ?: BikeLogExportFormat.CSV
    var bikeFilterAddress by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingExport by remember { mutableStateOf<Pair<String, BikeLogExportFormat>?>(null) }

    val createCsvLauncher = rememberExportLauncher(manager, pendingExport) { pendingExport = null }
    val createJsonLauncher = rememberJsonExportLauncher(manager, pendingExport) { pendingExport = null }
    val createJsonlLauncher = rememberJsonlExportLauncher(manager, pendingExport) { pendingExport = null }

    fun launchExport(logId: String) {
        pendingExport = logId to selectedFormat
        val suggested = BikeLogExporter.suggestedFileName(logId, selectedFormat)
        when (selectedFormat) {
            BikeLogExportFormat.CSV -> createCsvLauncher.launch(suggested)
            BikeLogExportFormat.JSON -> createJsonLauncher.launch(suggested)
            BikeLogExportFormat.JSONL -> createJsonlLauncher.launch(suggested)
        }
    }

    val knownBikes = remember(connection, autoLogBikes, savedLogs) {
        collectKnownBikes(prefs, connection, autoLogBikes, savedLogs)
    }
    val visibleLogs = remember(savedLogs, bikeFilterAddress) {
        if (bikeFilterAddress == null) savedLogs else savedLogs.filter { it.address == bikeFilterAddress }
    }

    BikeLogsContent(
        knownBikes = knownBikes,
        activeLog = activeLog,
        savedLogs = savedLogs,
        visibleLogs = visibleLogs,
        selectedFormat = selectedFormat,
        bikeFilterAddress = bikeFilterAddress,
        onToggleBike = { addr, on -> prefs.setBikeAutoLogEnabled(addr, on) },
        onSelectFormat = { formatId = it.id },
        onSelectBikeFilter = { bikeFilterAddress = it },
        onExportLog = ::launchExport,
        onDeleteLog = { logId ->
            scope.launch {
                val deleted = manager.deleteLog(logId)
                Toast.makeText(
                    ctx,
                    if (deleted) "Bike log deleted" else "Could not delete log",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
        modifier = modifier,
    )
}

@Composable
private fun rememberExportLauncher(
    manager: BikeLogManager,
    pending: Pair<String, BikeLogExportFormat>?,
    onClearPending: () -> Unit,
) = rememberFormatExportLauncher("text/csv", manager, pending, onClearPending)

@Composable
private fun rememberJsonExportLauncher(
    manager: BikeLogManager,
    pending: Pair<String, BikeLogExportFormat>?,
    onClearPending: () -> Unit,
) = rememberFormatExportLauncher("application/json", manager, pending, onClearPending)

@Composable
private fun rememberJsonlExportLauncher(
    manager: BikeLogManager,
    pending: Pair<String, BikeLogExportFormat>?,
    onClearPending: () -> Unit,
) = rememberFormatExportLauncher("application/octet-stream", manager, pending, onClearPending)

@Composable
private fun rememberFormatExportLauncher(
    mimeType: String,
    manager: BikeLogManager,
    pending: Pair<String, BikeLogExportFormat>?,
    onClearPending: () -> Unit,
) = LocalContext.current.let { ctx ->
    val scope = rememberCoroutineScope()
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mimeType)) { uri ->
        val req = pending
        onClearPending()
        if (uri == null || req == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = BikeLogExporter.exportToUri(ctx, manager, req.first, req.second, uri)
            result.fold(
                onSuccess = { count ->
                    Log.i(TAG, "exported decompressed bike log (${req.second.label}, $count records)")
                    Toast.makeText(
                        ctx,
                        "Exported decompressed ${req.second.label} ($count records)",
                        Toast.LENGTH_SHORT,
                    ).show()
                },
                onFailure = { err ->
                    Log.w(TAG, "bike log export failed: ${err.message}")
                    Toast.makeText(ctx, "Export failed: ${err.message}", Toast.LENGTH_SHORT).show()
                },
            )
        }
    }
}

@Suppress("LongParameterList") // pure stateless list body testable directly in Compose UI tests
@Composable
internal fun BikeLogsContent(
    knownBikes: List<KnownBikeEntry>,
    activeLog: ActiveBikeLogStatus?,
    savedLogs: List<BikeLogSummary>,
    visibleLogs: List<BikeLogSummary>,
    selectedFormat: BikeLogExportFormat,
    bikeFilterAddress: String?,
    onToggleBike: (address: String, enabled: Boolean) -> Unit,
    onSelectFormat: (BikeLogExportFormat) -> Unit,
    onSelectBikeFilter: (String?) -> Unit,
    onExportLog: (String) -> Unit,
    onDeleteLog: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dateFormatter = remember { SimpleDateFormat("dd MMM yyyy, HH:mm:ss", Locale.getDefault()) }
    val distinctLogBikes = remember(savedLogs) {
        savedLogs.map { it.address to it.vehicleDisplayName }.distinctBy { it.first }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag(BIKE_LOGS_PANEL_TAG),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (activeLog != null) {
            item(key = "active-${activeLog.logId}") {
                ActiveBikeLogCard(
                    active = activeLog,
                    format = selectedFormat,
                    onExportSnapshot = { onExportLog(activeLog.logId) },
                )
            }
        }
        item(key = "auto-log-bikes") {
            AutoLogMotorcyclesCard(knownBikes = knownBikes, onToggleBike = onToggleBike)
        }
        item(key = "export-format-controls") {
            ExportFormatAndFilterCard(
                selectedFormat = selectedFormat,
                distinctBikes = distinctLogBikes,
                selectedBikeAddress = bikeFilterAddress,
                onSelectFormat = onSelectFormat,
                onSelectBike = onSelectBikeFilter,
            )
        }
        if (visibleLogs.isEmpty()) {
            item(key = "empty-logs") {
                EmptyBikeLogsCard()
            }
        } else {
            items(visibleLogs, key = { it.logId }) { summary ->
                SavedBikeLogCard(
                    summary = summary,
                    formattedStart = dateFormatter.format(Date(summary.startedAtMs)),
                    exportFormat = selectedFormat,
                    onExport = { onExportLog(summary.logId) },
                    onDelete = { onDeleteLog(summary.logId) },
                )
            }
        }
    }
}

@Composable
private fun ActiveBikeLogCard(
    active: ActiveBikeLogStatus,
    format: BikeLogExportFormat,
    onExportSnapshot: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "Recording · ${active.vehicleDisplayName} (${active.shortAddress})",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = "${active.totalPackets} packets (${active.acceptedPackets} decoded · " +
                    "${active.rejectedPackets} other) · ${formatCompressedSize(active.compressedBytes)} gz",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = "Closes automatically when the motorcycle disconnects.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            OutlinedButton(
                onClick = onExportSnapshot,
                modifier = Modifier.testTag("$BIKE_LOG_EXPORT_BTN_PREFIX${active.logId}"),
            ) {
                Text("Export ${format.label} snapshot…")
            }
        }
    }
}

@Composable
private fun AutoLogMotorcyclesCard(
    knownBikes: List<KnownBikeEntry>,
    onToggleBike: (String, Boolean) -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Auto-record per motorcycle", style = MaterialTheme.typography.titleSmall)
            if (knownBikes.isEmpty()) {
                Text(
                    text = "Connect to a motorcycle once to enable automatic background session logging for it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                knownBikes.forEachIndexed { index, bike ->
                    if (index > 0) HorizontalDivider()
                    SettingSwitchRow(
                        title = "${bike.displayName} (${formatShortBikeAddress(bike.address)})",
                        subtitle = "Record all received BLE data to a compressed log from connect until disconnect",
                        checked = bike.enabled,
                        onCheckedChange = { onToggleBike(bike.address, it) },
                        modifier = Modifier.testTag("$BIKE_LOG_TOGGLE_PREFIX${bike.address}"),
                    )
                }
            }
        }
    }
}

@Composable
private fun ExportFormatAndFilterCard(
    selectedFormat: BikeLogExportFormat,
    distinctBikes: List<Pair<String, String>>,
    selectedBikeAddress: String?,
    onSelectFormat: (BikeLogExportFormat) -> Unit,
    onSelectBike: (String?) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Stored compressed (.jsonl.gz) · exported decompressed:",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BikeLogExportFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = selectedFormat == fmt,
                        onClick = { onSelectFormat(fmt) },
                        label = { Text(fmt.label) },
                        modifier = Modifier.testTag("$BIKE_LOG_FORMAT_CHIP_PREFIX${fmt.id}"),
                    )
                }
            }
            if (distinctBikes.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = selectedBikeAddress == null,
                        onClick = { onSelectBike(null) },
                        label = { Text("All bikes") },
                    )
                    distinctBikes.forEach { (addr, name) ->
                        FilterChip(
                            selected = selectedBikeAddress == addr,
                            onClick = { onSelectBike(addr) },
                            label = { Text("$name (${formatShortBikeAddress(addr)})") },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyBikeLogsCard() {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("No saved motorcycle logs yet", style = MaterialTheme.typography.titleSmall)
            Text(
                text = "Enable auto-recording for your motorcycle above (or in More → Connection). " +
                    "Every connected session will be saved compressed and ready to export decompressed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SavedBikeLogCard(
    summary: BikeLogSummary,
    formattedStart: String,
    exportFormat: BikeLogExportFormat,
    onExport: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${summary.vehicleDisplayName} (${summary.shortAddress})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (!summary.complete) {
                    Text(
                        text = "Recovered",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }
            Text(
                text = "$formattedStart · ${formatDuration(summary.durationMs)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "${summary.totalPackets} packets (${summary.acceptedPackets} decoded · " +
                    "${summary.rejectedPackets} other) · ${formatCompressedSize(summary.compressedBytes)} gz",
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("$BIKE_LOG_DELETE_BTN_PREFIX${summary.logId}"),
                ) {
                    Text("Delete")
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = onExport,
                    modifier = Modifier.testTag("$BIKE_LOG_EXPORT_BTN_PREFIX${summary.logId}"),
                ) {
                    Text("Export ${exportFormat.label}…")
                }
            }
        }
    }
}

private fun collectKnownBikes(
    prefs: RidePrefs,
    connection: ConnectionSnapshot,
    autoLogBikes: Set<String>,
    savedLogs: List<BikeLogSummary>,
): List<KnownBikeEntry> {
    val namesByAddr = LinkedHashMap<String, String>()
    RidePrefs.normalizeBikeAddress(connection.address)?.let { addr ->
        if (connection.model != VehicleModel.UNKNOWN) {
            namesByAddr[addr] = connection.model.displayName
        } else {
            namesByAddr[addr] = resolveStoredModelName(prefs, addr)
        }
    }
    RidePrefs.normalizeBikeAddress(prefs.lastAddress)?.let { addr ->
        namesByAddr.putIfAbsent(addr, resolveStoredModelName(prefs, addr))
    }
    for (summary in savedLogs) {
        RidePrefs.normalizeBikeAddress(summary.address)?.let { addr ->
            namesByAddr.putIfAbsent(addr, summary.vehicleDisplayName)
        }
    }
    for (addr in autoLogBikes) {
        namesByAddr.putIfAbsent(addr, resolveStoredModelName(prefs, addr))
    }
    return namesByAddr.entries.map { (addr, name) ->
        KnownBikeEntry(address = addr, displayName = name, enabled = addr in autoLogBikes)
    }
}

private fun resolveStoredModelName(prefs: RidePrefs, address: String): String {
    val modelId = prefs.selectedModel(address)
        ?: prefs.lastModelId.takeIf { RidePrefs.normalizeBikeAddress(prefs.lastAddress) == address }
    return vehicleModelOrNull(modelId)?.displayName ?: "Motorcycle"
}

internal fun formatCompressedSize(bytes: Long): String = when {
    bytes >= BYTES_PER_MB -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / BYTES_PER_MB)
    bytes >= BYTES_PER_KB -> String.format(Locale.US, "%.1f KB", bytes.toDouble() / BYTES_PER_KB)
    else -> "$bytes B"
}

internal fun formatDuration(durationMs: Long): String {
    val totalSeconds = (durationMs.coerceAtLeast(0L)) / MILLIS_PER_SEC
    val minutes = totalSeconds / SECONDS_PER_MIN
    val seconds = totalSeconds % SECONDS_PER_MIN
    return if (minutes > 0L) "${minutes}m ${seconds}s" else "${seconds}s"
}
