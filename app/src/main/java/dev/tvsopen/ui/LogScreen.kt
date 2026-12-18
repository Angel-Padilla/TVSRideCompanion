package dev.tvsopen.ui

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tvsopen.bikelog.BikeLogManager
import dev.tvsopen.log.Level
import dev.tvsopen.log.Log
import dev.tvsopen.log.LogRecord
import dev.tvsopen.prefs.RidePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Live log viewer.
 *
 * This is a debugging surface, not decoration. When the app is pointed at a
 * real scooter, this screen — and the exported file behind it — is the evidence
 * that every protocol fix was based on something observed rather than assumed.
 *
 * Performance matters here more than anywhere else: capture publishes a fresh
 * record list several times a second, so the frame counter lives in its own
 * small composable and the list has stable keys. Neither a new frame count nor
 * a new tail record may recompose every visible row.
 */
@Composable
fun LogScreen(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val bikeLogManager = remember { BikeLogManager.shared(ctx) }
    val prefs = remember { RidePrefs.load(ctx) }
    var showBikeLogs by rememberSaveable { mutableStateOf(false) }

    Column(modifier.fillMaxSize()) {
        LogTabModeRow(
            showBikeLogs = showBikeLogs,
            bikeLogManager = bikeLogManager,
            onSelectLive = { showBikeLogs = false },
            onSelectBikeLogs = { showBikeLogs = true },
        )
        if (showBikeLogs) {
            HorizontalDivider()
            BikeLogsPanel(
                manager = bikeLogManager,
                prefs = prefs,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            LiveLogBody(modifier = Modifier.fillMaxSize())
        }
    }
}

internal const val LOG_MODE_LIVE_TAG = "log_mode_live"
internal const val LOG_MODE_BIKE_TAG = "log_mode_bike"

@Composable
private fun LogTabModeRow(
    showBikeLogs: Boolean,
    bikeLogManager: BikeLogManager,
    onSelectLive: () -> Unit,
    onSelectBikeLogs: () -> Unit,
) {
    val activeLog by bikeLogManager.activeLog.collectAsStateWithLifecycle()
    val savedLogs by bikeLogManager.savedLogs.collectAsStateWithLifecycle()
    val bikeTabLabel = when {
        activeLog != null -> "Bike logs · REC"
        savedLogs.isNotEmpty() -> "Bike logs (${savedLogs.size})"
        else -> "Bike logs"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = !showBikeLogs,
            onClick = onSelectLive,
            label = { Text("Live log", fontSize = MODE_CHIP_FONT_SIZE) },
            modifier = Modifier.testTag(LOG_MODE_LIVE_TAG),
        )
        FilterChip(
            selected = showBikeLogs,
            onClick = onSelectBikeLogs,
            label = { Text(bikeTabLabel, fontSize = MODE_CHIP_FONT_SIZE) },
            modifier = Modifier.testTag(LOG_MODE_BIKE_TAG),
        )
    }
}

private const val FOLLOW_BOTTOM_SLOP = 5
private val FILTER_LEVEL_FONT_SIZE = 11.sp
private val MODE_CHIP_FONT_SIZE = 12.sp

@Composable
private fun LiveLogBody(modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val records by Log.records.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    var minLevel by remember { mutableStateOf(Level.INFO) }
    var autoScroll by remember { mutableStateOf(true) }
    val exportLauncher = rememberLiveLogExportLauncher()
    val visible = remember(records, minLevel) { records.filter { it.level >= minLevel } }

    LaunchedEffect(autoScroll, minLevel) {
        if (autoScroll && visible.isNotEmpty()) {
            listState.scrollToItem(visible.lastIndex)
        }
    }

    val tailId = visible.lastOrNull()?.id
    LaunchedEffect(tailId) {
        if (!autoScroll || tailId == null || visible.isEmpty()) return@LaunchedEffect
        val lastIndex = visible.lastIndex
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
        if (lastVisible == null || lastIndex - lastVisible <= FOLLOW_BOTTOM_SLOP) {
            listState.scrollToItem(lastIndex)
        }
    }

    Column(modifier.fillMaxSize()) {
        LiveLogControlsCard(
            shownCount = visible.size,
            minLevel = minLevel,
            autoScroll = autoScroll,
            onSelectLevel = { minLevel = it },
            onToggleFollow = { autoScroll = !autoScroll },
            onClear = { Log.clear() },
            onExport = {
                if (!Log.hasLogFile()) {
                    Toast.makeText(ctx, "No log file yet", Toast.LENGTH_SHORT).show()
                } else {
                    exportLauncher.launch(Log.exportFileName("txt"))
                }
            },
        )
        HorizontalDivider()
        if (visible.isEmpty()) {
            EmptyLiveLogPlaceholder()
        } else {
            LazyColumn(state = listState, contentPadding = PaddingValues(horizontal = 10.dp)) {
                items(visible, key = { it.id }) { r -> LogRow(r) }
            }
        }
    }
}

@Composable
private fun rememberLiveLogExportLauncher() = LocalContext.current.let { ctx ->
    val scope = rememberCoroutineScope()
    rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openOutputStream(uri)?.use { Log.exportTo(it) } ?: false
                }.getOrDefault(false)
            }
            Toast.makeText(ctx, if (ok) "Log saved" else "Export failed", Toast.LENGTH_SHORT).show()
            if (ok) Log.i(TAG, "exported logs") else Log.w(TAG, "log export failed")
        }
    }
}

@Suppress("LongParameterList") // stateless live-log toolbar card forwarding filter and action callbacks
@Composable
private fun LiveLogControlsCard(
    shownCount: Int,
    minLevel: Level,
    autoScroll: Boolean,
    onSelectLevel: (Level) -> Unit,
    onToggleFollow: () -> Unit,
    onClear: () -> Unit,
    onExport: () -> Unit,
) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(Modifier.padding(12.dp)) {
            LogSummary(shown = shownCount, minLevel = minLevel)
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf(Level.DEBUG, Level.INFO, Level.WARN, Level.ERROR).forEach { lvl ->
                    FilterChip(
                        selected = minLevel == lvl,
                        onClick = { onSelectLevel(lvl) },
                        label = { Text(lvl.name, fontSize = FILTER_LEVEL_FONT_SIZE) },
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onToggleFollow) {
                    Text(if (autoScroll) "Follow: on" else "Follow: off")
                }
                TextButton(onClick = onClear) { Text("Clear") }
                OutlinedButton(onClick = onExport) { Text("Export…") }
            }
        }
    }
}

@Composable
private fun EmptyLiveLogPlaceholder() {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.AutoMirrored.Filled.Article, contentDescription = null)
        Text(
            "No records yet. Connect to a scooter, or check the filter level.",
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

private const val TAG = "LogScreen"

/**
 * The frame tally changes on every inbound BLE frame. Collected here so a new
 * frame count does not recompose the filter chips, the buttons or the list.
 */
@Composable
private fun LogSummary(shown: Int, minLevel: Level) {
    val frameCount by Log.frameCount.collectAsStateWithLifecycle()
    Text(
        "$frameCount frames · $shown shown" +
            if (minLevel > Level.DEBUG) " · tap DEBUG for raw frames" else "",
        style = MaterialTheme.typography.labelLarge,
    )
}

@Composable
private fun LogRow(r: LogRecord) {
    val colour = when (r.level) {
        Level.ERROR -> MaterialTheme.colorScheme.error
        Level.WARN -> MaterialTheme.colorScheme.tertiary
        Level.INFO -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    // BLE frames get their own colour: they are what you actually read.
    val isFrame = r.tag == "BLE"
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(
            text = if (isFrame) r.message else r.format(),
            color = if (isFrame) MaterialTheme.colorScheme.onSurface else colour,
            fontFamily = FontFamily.Monospace,
            fontSize = if (isFrame) 12.sp else 11.sp,
            fontWeight = if (isFrame) FontWeight.Medium else FontWeight.Normal,
        )
        r.throwable?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
            )
        }
    }
}
