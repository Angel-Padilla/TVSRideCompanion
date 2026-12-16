package dev.tvsopen.ui.trip

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.tvsopen.protocol.SignalCatalog
import dev.tvsopen.protocol.SignalDef
import dev.tvsopen.protocol.SignalKind
import dev.tvsopen.protocol.SignalStatus
import dev.tvsopen.trip.PhoneGpsSignals
import dev.tvsopen.trip.TripTimeline
import dev.tvsopen.ui.theme.LocalTilePalette
import java.util.Locale

internal const val ADD_ELEMENT_SEARCH_TAG = "add_element_search"
internal const val ADD_ELEMENT_LIST_TAG = "add_element_list"

/** Element data-type filter in the Add HUD Element picker (`Value` vs `Boolean`). */
internal enum class SignalKindFilter(val id: String, val label: String) {
    ALL("all", "All"),
    VALUE("value", "Value"),
    BOOLEAN("boolean", "Boolean"),
    ;

    fun matches(signal: SignalDef): Boolean = when (this) {
        ALL -> true
        BOOLEAN -> signal.kind == SignalKind.FLAG
        VALUE -> signal.kind != SignalKind.FLAG && signal.id != PhoneGpsSignals.GPS_MINIMAP_ID
    }
}

/** Rider-oriented label classification for HUD signals (replacing raw GATT hex frame IDs). */
internal enum class SignalCategory(val id: String, val label: String, val searchAliases: String) {
    MOTOR("motor", "Motor", "motor engine powertrain throttle rpm gear clutch brake stand battery"),
    LIGHTS("lights", "Lights", "lights lamp telltale turn beam neutral illumination indicator"),
    TRIPS("trips", "Trips", "trips odometer range distance lap"),
    GPS("gps", "GPS", "gps gnss satellite location"),
    LOGS("logs", "Logs", "logs raw diagnostic error sensor blink firmware"),
    ;

    companion object {
        private val LOG_SUFFIXES = listOf(
            "_error",
            "_sensor",
            "_blink_code",
            ".isg_normal",
            ".abs_normal",
            ".software_version",
            ".vehicle_model",
        )
        private val LIGHT_SUFFIXES = listOf(
            ".mil",
            ".illumination",
            ".service_reminder",
        )
        private val TRIP_TOKENS = listOf(
            "odometer",
            "trip_",
            "lap_",
            "cruising_range",
            "distance_to_empty",
            "average_speed",
            "top_speed",
            "voice_assist",
        )

        fun classify(signal: SignalDef): SignalCategory = when {
            isLogOrDiagnostic(signal) -> LOGS
            isGps(signal) -> GPS
            isLight(signal) -> LIGHTS
            isTrip(signal) -> TRIPS
            else -> MOTOR
        }

        fun typeLabel(signal: SignalDef): String = when {
            signal.id == PhoneGpsSignals.GPS_MINIMAP_ID -> "Map"
            signal.kind == SignalKind.FLAG -> "Boolean"
            else -> "Value"
        }

        private fun isLogOrDiagnostic(signal: SignalDef): Boolean =
            signal.label.contains("(raw)", ignoreCase = true) ||
                signal.label.contains("(5A ", ignoreCase = true) ||
                LOG_SUFFIXES.any(signal.id::endsWith)

        private fun isGps(signal: SignalDef): Boolean =
            PhoneGpsSignals.isGpsSignal(signal.id) ||
                signal.frameId == PhoneGpsSignals.GPS_FRAME_ID ||
                signal.id.endsWith(".location_tag")

        private fun isLight(signal: SignalDef): Boolean =
            signal.label.contains("telltale", ignoreCase = true) ||
                LIGHT_SUFFIXES.any(signal.id::endsWith)

        private fun isTrip(signal: SignalDef): Boolean =
            TRIP_TOKENS.any { token -> signal.id.contains(token) }
    }
}

internal fun classifySignalCategory(signal: SignalDef): SignalCategory =
    SignalCategory.classify(signal)

internal fun filterCatalogSignals(
    catalog: SignalCatalog?,
    query: String,
    extraSignals: List<SignalDef> = emptyList(),
    kindFilter: SignalKindFilter = SignalKindFilter.ALL,
    categoryFilter: SignalCategory? = null,
): List<SignalDef> {
    val combined = extraSignals + catalog?.signals.orEmpty()
    val ordered = if (categoryFilter == SignalCategory.LOGS) {
        combined
    } else {
        val (logs, primary) = combined.partition { SignalCategory.classify(it) == SignalCategory.LOGS }
        primary + logs
    }
    val filtered = ordered.filter { signal ->
        kindFilter.matches(signal) &&
            (categoryFilter == null || SignalCategory.classify(signal) == categoryFilter)
    }
    val tokens = query.trim().lowercase(Locale.ROOT).split(PICKER_WHITESPACE_REGEX).filter { it.isNotEmpty() }
    return if (tokens.isEmpty()) {
        filtered
    } else {
        filtered.filter { signal -> matchesAllTokens(signal, tokens) }
    }
}

private fun matchesAllTokens(signal: SignalDef, tokens: List<String>): Boolean {
    val frameLabel = PhoneGpsSignals.frameLabel(signal.frameId).lowercase(Locale.ROOT)
    val compactFrame = frameLabel.replace(" ", "")
    val category = SignalCategory.classify(signal)
    val kindAlias = when {
        signal.id == PhoneGpsSignals.GPS_MINIMAP_ID -> "minimap map"
        signal.kind == SignalKind.FLAG -> "flag boolean telltale icon"
        else -> "${signal.kind.name} value"
    }
    val sourceAlias = when {
        signal.id == PhoneGpsSignals.GPS_MINIMAP_ID ->
            "gps gnss map minimap track radar route osm street phone"
        signal.frameId == PhoneGpsSignals.GPS_FRAME_ID ->
            "gps gnss satellite real ground phone"
        else -> ""
    }
    val haystack = buildString {
        append(signal.label.lowercase(Locale.ROOT)).append(' ')
        append(signal.id.lowercase(Locale.ROOT)).append(' ')
        append(category.label.lowercase(Locale.ROOT)).append(' ')
        append(category.searchAliases).append(' ')
        append(frameLabel).append(' ').append(compactFrame).append(' ')
        append(signal.unit?.lowercase(Locale.ROOT).orEmpty()).append(' ')
        append(kindAlias.lowercase(Locale.ROOT)).append(' ')
        append(sourceAlias)
    }
    return tokens.all(haystack::contains)
}

@Composable
internal fun AddElementPickerContent(
    catalog: SignalCatalog?,
    timeline: TripTimeline?,
    onPick: (SignalDef) -> Unit,
    modifier: Modifier = Modifier,
    extraSignals: List<SignalDef> = PhoneGpsSignals.signals,
) {
    var selectedKind by rememberSaveable { mutableStateOf(SignalKindFilter.ALL) }
    var selectedCategory by rememberSaveable { mutableStateOf<SignalCategory?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val totalCount = extraSignals.size + (catalog?.signals?.size ?: 0)
    val visibleSignals = remember(catalog, selectedKind, selectedCategory, searchQuery, extraSignals) {
        filterCatalogSignals(
            catalog = catalog,
            query = searchQuery,
            extraSignals = extraSignals,
            kindFilter = selectedKind,
            categoryFilter = selectedCategory,
        )
    }
    LaunchedEffect(selectedKind, selectedCategory, searchQuery) {
        listState.scrollToItem(0)
    }
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val compactHeight = maxHeight < COMPACT_PICKER_HEIGHT_DP.dp
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 8.dp),
        ) {
            PickerSearchField(
                searchQuery = searchQuery,
                onQueryChange = { searchQuery = it },
            )
            PickerFilterStrips(
                totalCount = totalCount,
                selectedKind = selectedKind,
                selectedCategory = selectedCategory,
                singleRow = compactHeight,
                onResetAll = {
                    selectedKind = SignalKindFilter.ALL
                    selectedCategory = null
                },
                onToggleKind = { kind ->
                    selectedKind = if (selectedKind == kind) SignalKindFilter.ALL else kind
                },
                onToggleCategory = { category ->
                    selectedCategory = if (selectedCategory == category) null else category
                },
            )
            if (visibleSignals.isEmpty()) {
                val emptyText = if (searchQuery.isNotBlank()) {
                    "No signals match \"$searchQuery\"."
                } else {
                    "No signals match the active filters."
                }
                Text(
                    text = emptyText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag(ADD_ELEMENT_LIST_TAG),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(visibleSignals, key = { it.id }) { signal ->
                        SignalPickerRow(
                            signal = signal,
                            sampleCount = timeline?.sampleCount(signal.id) ?: 0,
                            compact = compactHeight,
                        ) {
                            onPick(signal)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickerSearchField(
    searchQuery: String,
    onQueryChange: (String) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    OutlinedTextField(
        value = searchQuery,
        onValueChange = onQueryChange,
        placeholder = { Text("Search signals…") },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = {
            if (searchQuery.isNotEmpty()) {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Filled.Close, contentDescription = "Clear search")
                }
            }
        },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ADD_ELEMENT_SEARCH_TAG),
    )
}

@Suppress("LongParameterList") // renders combinable Value/Boolean + Motor/Lights/Trips/GPS/Logs filter strips
@Composable
private fun PickerFilterStrips(
    totalCount: Int,
    selectedKind: SignalKindFilter,
    selectedCategory: SignalCategory?,
    singleRow: Boolean,
    onResetAll: () -> Unit,
    onToggleKind: (SignalKindFilter) -> Unit,
    onToggleCategory: (SignalCategory) -> Unit,
) {
    val allSelected = selectedKind == SignalKindFilter.ALL && selectedCategory == null
    if (singleRow) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            KindFilterChips(totalCount, allSelected, selectedKind, onResetAll, onToggleKind)
            Box(
                Modifier
                    .padding(horizontal = 2.dp)
                    .width(1.dp)
                    .height(20.dp)
                    .background(MaterialTheme.colorScheme.outline),
            )
            CategoryFilterChips(selectedCategory, onToggleCategory)
        }
    } else {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            KindFilterChips(totalCount, allSelected, selectedKind, onResetAll, onToggleKind)
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
        ) {
            CategoryFilterChips(selectedCategory, onToggleCategory)
        }
    }
}

@Composable
private fun KindFilterChips(
    totalCount: Int,
    allSelected: Boolean,
    selectedKind: SignalKindFilter,
    onResetAll: () -> Unit,
    onToggleKind: (SignalKindFilter) -> Unit,
) {
    FilterChip(
        selected = allSelected,
        onClick = onResetAll,
        label = { Text("All ($totalCount)") },
        modifier = Modifier.testTag("picker_kind_all"),
    )
    for (kind in listOf(SignalKindFilter.VALUE, SignalKindFilter.BOOLEAN)) {
        FilterChip(
            selected = selectedKind == kind,
            onClick = { onToggleKind(kind) },
            label = { Text(kind.label) },
            modifier = Modifier.testTag("picker_kind_${kind.id}"),
        )
    }
}

@Composable
private fun CategoryFilterChips(
    selectedCategory: SignalCategory?,
    onToggleCategory: (SignalCategory) -> Unit,
) {
    for (cat in SignalCategory.entries) {
        FilterChip(
            selected = selectedCategory == cat,
            onClick = { onToggleCategory(cat) },
            label = { Text(cat.label) },
            modifier = Modifier.testTag("picker_cat_${cat.id}"),
        )
    }
}

@Composable
private fun SignalPickerRow(
    signal: SignalDef,
    sampleCount: Int,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val category = remember(signal) { SignalCategory.classify(signal) }
    val typeLabel = remember(signal) { SignalCategory.typeLabel(signal) }
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = LocalTilePalette.current.neutral,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        val vertPad = if (compact) 7.dp else 10.dp
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = vertPad),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(signal.label, style = MaterialTheme.typography.titleSmall)
                val meta = listOfNotNull(
                    category.label,
                    typeLabel,
                    signal.unit,
                    "Experimental".takeIf { signal.status == SignalStatus.EXPERIMENTAL },
                ).joinToString(" · ")
                Text(meta, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (sampleCount > 0) "$sampleCount samples" else "No samples",
                style = MaterialTheme.typography.labelMedium,
                color = if (sampleCount > 0) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

private const val COMPACT_PICKER_HEIGHT_DP = 440
private val PICKER_WHITESPACE_REGEX = Regex("\\s+")
