package dev.tvsopen.ui.trip

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.SignalCatalog
import dev.tvsopen.protocol.SignalDef
import dev.tvsopen.protocol.SignalKind
import dev.tvsopen.trip.BarDirection
import dev.tvsopen.trip.BarStyle
import dev.tvsopen.trip.ExportJobSnapshot
import dev.tvsopen.trip.ExportMode
import dev.tvsopen.trip.ExportStatus
import dev.tvsopen.trip.GaugeStyle
import dev.tvsopen.trip.HudBooleanIcons
import dev.tvsopen.trip.HudCanvasRenderer
import dev.tvsopen.trip.HudColorSwatch
import dev.tvsopen.trip.HudDesignPackSummary
import dev.tvsopen.trip.HudPreset
import dev.tvsopen.trip.HudWidget
import dev.tvsopen.trip.MapHighlightKind
import dev.tvsopen.trip.MiniMapCameraMode
import dev.tvsopen.trip.MiniMapPerspective
import dev.tvsopen.trip.MiniMapStyle
import dev.tvsopen.trip.MiniMapTrailColor
import dev.tvsopen.trip.MiniMapZoom
import dev.tvsopen.trip.MissingValueBehavior
import dev.tvsopen.trip.PhoneGpsSignals
import dev.tvsopen.trip.SyncReport
import dev.tvsopen.trip.ThresholdComparator
import dev.tvsopen.trip.ThresholdMode
import dev.tvsopen.trip.ThresholdVisualStyle
import dev.tvsopen.ui.theme.AppSwitch
import dev.tvsopen.ui.theme.LocalTilePalette
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Suppress("LongParameterList") // displays full editing form for one selected HUD widget
@Composable
internal fun SelectedElementPanel(
    widget: HudWidget,
    signal: SignalDef?,
    callbacks: WidgetEditCallbacks,
    embedded: Boolean = false,
    designPacks: List<HudDesignPackSummary> = emptyList(),
    layoutDesignPackId: String? = null,
) {
    if (embedded) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectedElementFields(widget, signal, callbacks, designPacks, layoutDesignPackId)
        }
    } else {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = LocalTilePalette.current.neutral,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectedElementFields(widget, signal, callbacks, designPacks, layoutDesignPackId)
            }
        }
    }
}

@Composable
private fun SelectedElementFields(
    widget: HudWidget,
    signal: SignalDef?,
    callbacks: WidgetEditCallbacks,
    designPacks: List<HudDesignPackSummary>,
    layoutDesignPackId: String?,
) {
    ElementHeaderRow(signal, widget, callbacks)
    PresentationRow(widget, signal, callbacks.onUpdate)
    if (widget.presentation != Presentation.MINIMAP) {
        ElementDesignPackSelector(
            packs = designPacks,
            layoutPackId = layoutDesignPackId,
            widgetPackId = widget.designPackId,
            onSelectWidgetPack = { nextPackId -> callbacks.onUpdate { it.copy(designPackId = nextPackId) } },
        )
    }
    val isBooleanWidget = signal?.kind == SignalKind.FLAG ||
        widget.presentation == Presentation.ICON ||
        widget.presentation == Presentation.EPHEMERAL
    if (isBooleanWidget) {
        InvertBooleanRow(
            checked = widget.invertBoolean,
            onCheckedChange = { inverted -> callbacks.onUpdate { it.copy(invertBoolean = inverted) } },
        )
    }
    PresentationDetailsSection(widget, signal, callbacks.onUpdate)
    if (widget.presentation != Presentation.EPHEMERAL) {
        MissingValueRow(widget, callbacks.onUpdate)
    }
    PlacementInputsRow(widget, callbacks.onUpdate)
    RotationAndOpacitySection(widget, callbacks.onUpdate)
}

@Composable
private fun InvertBooleanRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        onClick = { onCheckedChange(!checked) },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ELEMENT_INVERT_BOOLEAN_TAG),
        shape = RoundedCornerShape(12.dp),
        color = LocalTilePalette.current.neutral,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Invert ON / OFF",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = "Flip active state (e.g. kill switch active when bit is 0)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(8.dp))
            AppSwitch(checked = checked, onCheckedChange = null)
        }
    }
}

@Composable
private fun ElementHeaderRow(
    signal: SignalDef?,
    widget: HudWidget,
    callbacks: WidgetEditCallbacks,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            val title = signal?.label ?: widget.signalId
            val categoryTag = signal?.let { classifySignalCategory(it).label }
            Text(
                text = listOfNotNull(title, categoryTag).joinToString(" · "),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text("Layer ${widget.layerOrder + 1}", style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onClick = callbacks.onBringForward) {
            Icon(Icons.Filled.KeyboardArrowUp, contentDescription = "Bring forward")
        }
        IconButton(onClick = callbacks.onSendBackward) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Send backward")
        }
        IconButton(onClick = callbacks.onDuplicate) {
            Icon(Icons.Filled.ContentCopy, contentDescription = "Duplicate element")
        }
        IconButton(onClick = callbacks.onRemove) {
            Icon(Icons.Filled.Delete, contentDescription = "Remove element")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresentationRow(
    widget: HudWidget,
    signal: SignalDef?,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    val allowed = signal?.presentations ?: setOf(Presentation.VALUE)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (option in Presentation.entries) {
            if (option in allowed) {
                FilterChip(
                    selected = widget.presentation == option,
                    onClick = { onUpdate { it.copy(presentation = option) } },
                    label = { Text(presentationLabel(option)) },
                )
            }
        }
    }
}

@Composable
private fun MissingValueRow(
    widget: HudWidget,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("When missing:", style = MaterialTheme.typography.bodySmall)
        FilterChip(
            selected = widget.whenMissing == MissingValueBehavior.DASH,
            onClick = { onUpdate { it.copy(whenMissing = MissingValueBehavior.DASH) } },
            label = { Text("Show —") },
        )
        FilterChip(
            selected = widget.whenMissing == MissingValueBehavior.HIDE,
            onClick = { onUpdate { it.copy(whenMissing = MissingValueBehavior.HIDE) } },
            label = { Text("Hide") },
        )
    }
}

@Composable
private fun PlacementInputsRow(
    widget: HudWidget,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PercentField(
            label = "X %",
            fraction = widget.centerX,
            onFraction = { v -> onUpdate { it.copy(centerX = v) } },
            modifier = Modifier.weight(1f),
        )
        PercentField(
            label = "Y %",
            fraction = widget.centerY,
            onFraction = { v -> onUpdate { it.copy(centerY = v) } },
            modifier = Modifier.weight(1f),
        )
        PercentField(
            label = "W %",
            fraction = widget.width,
            onFraction = { v -> onUpdate { it.copy(width = v) } },
            modifier = Modifier.weight(1f),
        )
        PercentField(
            label = "H %",
            fraction = widget.height,
            onFraction = { v -> onUpdate { it.copy(height = v) } },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun PresentationDetailsSection(
    widget: HudWidget,
    signal: SignalDef?,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    when (widget.presentation) {
        Presentation.GAUGE -> {
            GaugeStyleRow(widget.gaugeStyle) { next ->
                onUpdate { it.copy(gaugeStyle = next) }
            }
            TextAndValueAppearanceSection(widget, onUpdate)
        }
        Presentation.BAR -> {
            BarStyleRow(widget.barStyle) { next ->
                onUpdate { it.copy(barStyle = next) }
            }
            BarDirectionRow(widget.barDirection) { next ->
                onUpdate { it.copy(barDirection = next) }
            }
            TextAndValueAppearanceSection(widget, onUpdate)
        }
        Presentation.VALUE -> TextAndValueAppearanceSection(widget, onUpdate)
        Presentation.THRESHOLD -> ThresholdIndicatorSection(widget, signal, onUpdate)
        Presentation.MINIMAP -> MiniMapOptionsSection(widget, onUpdate)
        Presentation.ICON -> BooleanColorSection(widget, signal, includeOffState = true, onUpdate = onUpdate)
        Presentation.EPHEMERAL -> BooleanColorSection(widget, signal, includeOffState = false, onUpdate = onUpdate)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MiniMapOptionsSection(
    widget: HudWidget,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Map style:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        for (style in MiniMapStyle.entries) {
            FilterChip(
                selected = widget.miniMapStyle == style,
                onClick = { onUpdate { it.copy(miniMapStyle = style) } },
                label = { Text(style.label) },
            )
        }
    }
    if (widget.miniMapStyle == MiniMapStyle.STREET_TILES) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Tiles:",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            FilterChip(
                selected = widget.miniMapDarkTiles,
                onClick = { onUpdate { it.copy(miniMapDarkTiles = true) } },
                label = { Text("Dark HUD") },
            )
            FilterChip(
                selected = !widget.miniMapDarkTiles,
                onClick = { onUpdate { it.copy(miniMapDarkTiles = false) } },
                label = { Text("Light OSM") },
            )
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "View:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        for (cam in MiniMapCameraMode.entries) {
            FilterChip(
                selected = widget.miniMapCamera == cam,
                onClick = {
                    onUpdate { cur ->
                        val nextPersp = if (cam == MiniMapCameraMode.FOLLOW_HEADING_UP) {
                            cur.miniMapPerspective
                        } else {
                            MiniMapPerspective.TOP_DOWN
                        }
                        cur.copy(miniMapCamera = cam, miniMapPerspective = nextPersp)
                    }
                },
                label = { Text(cam.label) },
            )
        }
    }
    MiniMapPerspectiveAndRingsSection(widget, onUpdate)
    if (widget.miniMapCamera.isFollow) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Zoom:",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            for (zoom in MiniMapZoom.entries) {
                FilterChip(
                    selected = widget.miniMapZoom == zoom,
                    onClick = { onUpdate { it.copy(miniMapZoom = zoom) } },
                    label = { Text(zoom.label) },
                )
            }
        }
    }
    MiniMapTrailAndAheadSection(widget, onUpdate)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MiniMapPerspectiveAndRingsSection(
    widget: HudWidget,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Perspective:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        FilterChip(
            selected = widget.miniMapPerspective == MiniMapPerspective.TOP_DOWN,
            onClick = { onUpdate { it.copy(miniMapPerspective = MiniMapPerspective.TOP_DOWN) } },
            label = { Text(MiniMapPerspective.TOP_DOWN.label) },
            modifier = Modifier.testTag(MINIMAP_PERSPECTIVE_TOP_TAG),
        )
        FilterChip(
            selected = widget.miniMapPerspective == MiniMapPerspective.INCLINED_BEHIND,
            onClick = {
                onUpdate {
                    it.copy(
                        miniMapCamera = MiniMapCameraMode.FOLLOW_HEADING_UP,
                        miniMapPerspective = MiniMapPerspective.INCLINED_BEHIND,
                    )
                }
            },
            label = { Text(MiniMapPerspective.INCLINED_BEHIND.label) },
            modifier = Modifier.testTag(MINIMAP_PERSPECTIVE_INCLINED_TAG),
        )
    }
    if (widget.miniMapPerspective == MiniMapPerspective.INCLINED_BEHIND && widget.miniMapCamera.isFollow) {
        MiniMapInclinedWindowControls(widget, onUpdate)
    }
    if (widget.miniMapStyle == MiniMapStyle.VECTOR) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Radar circles:",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            FilterChip(
                selected = widget.miniMapShowRings,
                onClick = { onUpdate { it.copy(miniMapShowRings = true) } },
                label = { Text("Show circles") },
                modifier = Modifier.testTag(MINIMAP_SHOW_RINGS_TAG),
            )
            FilterChip(
                selected = !widget.miniMapShowRings,
                onClick = { onUpdate { it.copy(miniMapShowRings = false) } },
                label = { Text("Hide circles") },
                modifier = Modifier.testTag(MINIMAP_HIDE_RINGS_TAG),
            )
        }
    }
}

@Composable
private fun MiniMapInclinedWindowControls(
    widget: HudWidget,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    Text(
        text = "Tilt angle: ${widget.miniMapTiltDegrees.roundToInt()}°",
        style = MaterialTheme.typography.bodySmall,
    )
    Slider(
        value = widget.miniMapTiltDegrees,
        onValueChange = { deg -> onUpdate { it.copy(miniMapTiltDegrees = deg) } },
        valueRange = HudWidget.MIN_MINIMAP_TILT_DEG..HudWidget.MAX_MINIMAP_TILT_DEG,
        modifier = Modifier.testTag(MINIMAP_TILT_SLIDER_TAG),
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "Limit range ahead & behind",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        AppSwitch(
            checked = widget.miniMapWindowEnabled,
            onCheckedChange = { enabled -> onUpdate { it.copy(miniMapWindowEnabled = enabled) } },
            modifier = Modifier.testTag(MINIMAP_WINDOW_SWITCH_TAG),
        )
    }
    if (widget.miniMapWindowEnabled) {
        Text(
            text = "In front: ${widget.miniMapAheadMeters.roundToInt()} m",
            style = MaterialTheme.typography.bodySmall,
        )
        Slider(
            value = widget.miniMapAheadMeters,
            onValueChange = { m -> onUpdate { it.copy(miniMapAheadMeters = m) } },
            valueRange = HudWidget.MIN_MINIMAP_AHEAD_M..HudWidget.MAX_MINIMAP_AHEAD_M,
            modifier = Modifier.testTag(MINIMAP_AHEAD_M_SLIDER_TAG),
        )
        Text(
            text = "Behind: ${widget.miniMapBehindMeters.roundToInt()} m",
            style = MaterialTheme.typography.bodySmall,
        )
        Slider(
            value = widget.miniMapBehindMeters,
            onValueChange = { m -> onUpdate { it.copy(miniMapBehindMeters = m) } },
            valueRange = HudWidget.MIN_MINIMAP_BEHIND_M..HudWidget.MAX_MINIMAP_BEHIND_M,
            modifier = Modifier.testTag(MINIMAP_BEHIND_M_SLIDER_TAG),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MiniMapTrailAndAheadSection(
    widget: HudWidget,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Path ahead:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        FilterChip(
            selected = widget.miniMapShowAhead,
            onClick = { onUpdate { it.copy(miniMapShowAhead = true) } },
            label = { Text("Show ahead") },
            modifier = Modifier.testTag(MINIMAP_SHOW_AHEAD_TAG),
        )
        FilterChip(
            selected = !widget.miniMapShowAhead,
            onClick = { onUpdate { it.copy(miniMapShowAhead = false) } },
            label = { Text("Hide ahead") },
            modifier = Modifier.testTag(MINIMAP_HIDE_AHEAD_TAG),
        )
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Trail:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        for (trail in MiniMapTrailColor.entries) {
            FilterChip(
                selected = widget.miniMapTrailColor == trail,
                onClick = { onUpdate { it.copy(miniMapTrailColor = trail) } },
                label = { Text(trail.label) },
            )
        }
    }
    if (widget.miniMapTrailColor == MiniMapTrailColor.SOLID) {
        ColorSwatchRow(
            title = "Trail color:",
            autoArgb = HudCanvasRenderer.COLOR_PRIMARY_ACCENT,
            selectedArgb = widget.onColorArgb,
            swatches = HudBooleanIcons.onColorPalette,
            onSelect = { chosen -> onUpdate { it.copy(onColorArgb = chosen) } },
        )
    }
    MiniMapHighlightsRow(widget, onUpdate)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MiniMapHighlightsRow(
    widget: HudWidget,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Highlights:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        for (kind in MapHighlightKind.entries) {
            val active = kind in widget.miniMapHighlights
            FilterChip(
                selected = active,
                onClick = {
                    onUpdate { cur ->
                        val next = if (kind in cur.miniMapHighlights) {
                            cur.miniMapHighlights - kind
                        } else {
                            cur.miniMapHighlights + kind
                        }
                        cur.copy(miniMapHighlights = next)
                    }
                },
                label = { Text(kind.label) },
                modifier = Modifier.testTag("$MINIMAP_HIGHLIGHT_CHIP_PREFIX${kind.id}"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThresholdIndicatorSection(
    widget: HudWidget,
    signal: SignalDef?,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Mode:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        for (mode in ThresholdMode.entries) {
            FilterChip(
                selected = widget.thresholdMode == mode,
                onClick = { onUpdate { it.copy(thresholdMode = mode) } },
                label = { Text(mode.label) },
            )
        }
    }
    if (widget.thresholdMode == ThresholdMode.BINARY) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Active when:",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            for (comp in ThresholdComparator.entries) {
                FilterChip(
                    selected = widget.thresholdComparator == comp,
                    onClick = { onUpdate { it.copy(thresholdComparator = comp) } },
                    label = { Text(comp.symbol) },
                )
            }
        }
    } else {
        Text(
            text = "> neutral lights Green / Up, < neutral lights Red / Down, = neutral is OFF",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    ThresholdValueField(
        label = if (widget.thresholdMode == ThresholdMode.TERNARY) "Neutral value" else "Threshold value",
        value = widget.thresholdValue,
        onValueChange = { next -> onUpdate { it.copy(thresholdValue = next) } },
    )
    ThresholdVisualStyleRow(
        widget = widget,
        signalLabel = signal?.label.orEmpty(),
        onSelect = { next -> onUpdate { it.copy(thresholdVisual = next) } },
    )
    ThresholdColorsAndOpacitySection(widget = widget, onUpdate = onUpdate)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThresholdVisualStyleRow(
    widget: HudWidget,
    signalLabel: String,
    onSelect: (ThresholdVisualStyle) -> Unit,
) {
    val autoResolved = ThresholdVisualStyle.defaultVisualFor(widget.signalId, signalLabel)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Visual:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        for (style in ThresholdVisualStyle.entries) {
            val chipLabel = if (style == ThresholdVisualStyle.AUTO) {
                "Auto (${autoResolved.label})"
            } else {
                style.label
            }
            FilterChip(
                selected = widget.thresholdVisual == style,
                onClick = { onSelect(style) },
                label = { Text(chipLabel) },
            )
        }
    }
}

@Composable
private fun ThresholdColorsAndOpacitySection(
    widget: HudWidget,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    if (widget.thresholdMode == ThresholdMode.TERNARY) {
        ColorSwatchRow(
            title = "Greater (> neutral) color:",
            autoArgb = HudBooleanIcons.COLOR_ON_GREEN,
            selectedArgb = widget.onColorArgb,
            swatches = HudBooleanIcons.onColorPalette,
            onSelect = { chosen -> onUpdate { it.copy(onColorArgb = chosen) } },
        )
        ColorSwatchRow(
            title = "Lower (< neutral) color:",
            autoArgb = HudBooleanIcons.COLOR_ON_RED,
            selectedArgb = widget.lowColorArgb,
            swatches = HudBooleanIcons.onColorPalette,
            onSelect = { chosen -> onUpdate { it.copy(lowColorArgb = chosen) } },
        )
    } else {
        ColorSwatchRow(
            title = "Light color:",
            autoArgb = widget.thresholdComparator.defaultOnColorArgb(),
            selectedArgb = widget.onColorArgb,
            swatches = HudBooleanIcons.onColorPalette,
            onSelect = { chosen -> onUpdate { it.copy(onColorArgb = chosen) } },
        )
    }
    OpacitySliderRow(
        label = "ON opacity",
        fraction = widget.iconOnOpacity,
        sliderTag = ICON_ON_OPACITY_SLIDER_TAG,
        onFractionChange = { next -> onUpdate { it.copy(iconOnOpacity = next) } },
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "OFF opacity (${(widget.iconOffOpacity * PERCENT_SCALE).roundToInt()}%)",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = {
                val target = if (widget.iconOffOpacity > 0f) 0f else 1f
                onUpdate { it.copy(iconOffOpacity = target) }
            },
        ) {
            Text(if (widget.iconOffOpacity > 0f) "Hide when OFF" else "Show when OFF")
        }
    }
    Slider(
        value = widget.iconOffOpacity.coerceIn(0f, 1f),
        onValueChange = { next -> onUpdate { it.copy(iconOffOpacity = next) } },
        valueRange = 0f..1f,
        modifier = Modifier.testTag(ICON_OFF_OPACITY_SLIDER_TAG),
    )
    if (widget.iconOffOpacity > 0f) {
        ColorSwatchRow(
            title = "OFF color:",
            autoArgb = HudBooleanIcons.defaultOffColorFor(widget.signalId),
            selectedArgb = widget.offColorArgb,
            swatches = HudBooleanIcons.offColorPalette,
            onSelect = { chosen -> onUpdate { it.copy(offColorArgb = chosen) } },
        )
    }
}

@Composable
private fun ThresholdValueField(
    label: String,
    value: Double,
    onValueChange: (Double) -> Unit,
) {
    val formatted = remember(value) { formatThresholdNumber(value) }
    var text by remember { mutableStateOf(formatted) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(formatted, focused) {
        if (!focused) text = formatted
    }
    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            text = next
            next.trim().toDoubleOrNull()?.takeIf(Double::isFinite)?.let(onValueChange)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .testTag(THRESHOLD_VALUE_INPUT_TAG),
    )
}

private fun formatThresholdNumber(value: Double): String {
    val asLong = value.toLong()
    return if (value == asLong.toDouble()) {
        asLong.toString()
    } else {
        String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GaugeStyleRow(selected: GaugeStyle, onSelect: (GaugeStyle) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Gauge UI:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        for (style in GaugeStyle.entries) {
            FilterChip(
                selected = selected == style,
                onClick = { onSelect(style) },
                label = { Text(style.label) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BarStyleRow(selected: BarStyle, onSelect: (BarStyle) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Bar UI:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        for (style in BarStyle.entries) {
            FilterChip(
                selected = selected == style,
                onClick = { onSelect(style) },
                label = { Text(style.label) },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BarDirectionRow(selected: BarDirection, onSelect: (BarDirection) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Direction:",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        for (dir in BarDirection.entries) {
            FilterChip(
                selected = selected == dir,
                onClick = { onSelect(dir) },
                label = { Text(dir.label) },
                modifier = Modifier.testTag("bar_direction_${dir.id}"),
            )
        }
    }
}

@Composable
private fun BooleanColorSection(
    widget: HudWidget,
    signal: SignalDef?,
    includeOffState: Boolean,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    val label = signal?.label.orEmpty()
    val icon = HudBooleanIcons.iconFor(widget.signalId, label)
    val autoOn = HudBooleanIcons.defaultOnColorFor(widget.signalId, label)
    val autoOff = HudBooleanIcons.defaultOffColorFor(widget.signalId)
    val subtitle = if (includeOffState) {
        "SVG icon: ${icon.label}"
    } else {
        "SVG icon: ${icon.label} · Appears fast when ON, fades out when OFF"
    }
    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ColorSwatchRow(
        title = "ON color:",
        autoArgb = autoOn,
        selectedArgb = widget.onColorArgb,
        swatches = HudBooleanIcons.onColorPalette,
        onSelect = { chosen -> onUpdate { it.copy(onColorArgb = chosen) } },
    )
    if (includeOffState) {
        OpacitySliderRow(
            label = "ON icon opacity",
            fraction = widget.iconOnOpacity,
            sliderTag = ICON_ON_OPACITY_SLIDER_TAG,
            onFractionChange = { next -> onUpdate { it.copy(iconOnOpacity = next) } },
        )
        ColorSwatchRow(
            title = "OFF color:",
            autoArgb = autoOff,
            selectedArgb = widget.offColorArgb,
            swatches = HudBooleanIcons.offColorPalette,
            onSelect = { chosen -> onUpdate { it.copy(offColorArgb = chosen) } },
        )
        OpacitySliderRow(
            label = "OFF icon opacity",
            fraction = widget.iconOffOpacity,
            sliderTag = ICON_OFF_OPACITY_SLIDER_TAG,
            onFractionChange = { next -> onUpdate { it.copy(iconOffOpacity = next) } },
        )
    }
}

@Composable
private fun TextAndValueAppearanceSection(
    widget: HudWidget,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    ColorSwatchRow(
        title = "Text color:",
        autoArgb = HudCanvasRenderer.COLOR_LABEL,
        selectedArgb = widget.textColorArgb,
        swatches = HudCanvasRenderer.textColorPalette,
        onSelect = { chosen -> onUpdate { it.copy(textColorArgb = chosen) } },
    )
    OpacitySliderRow(
        label = "Text opacity",
        fraction = widget.textOpacity,
        sliderTag = TEXT_OPACITY_SLIDER_TAG,
        onFractionChange = { next -> onUpdate { it.copy(textOpacity = next) } },
    )
    ColorSwatchRow(
        title = "Value color:",
        autoArgb = HudCanvasRenderer.COLOR_VALUE,
        selectedArgb = widget.valueColorArgb,
        swatches = HudCanvasRenderer.valueColorPalette,
        onSelect = { chosen -> onUpdate { it.copy(valueColorArgb = chosen) } },
    )
    OpacitySliderRow(
        label = "Value opacity",
        fraction = widget.valueOpacity,
        sliderTag = VALUE_OPACITY_SLIDER_TAG,
        onFractionChange = { next -> onUpdate { it.copy(valueOpacity = next) } },
    )
}

@Composable
private fun OpacitySliderRow(
    label: String,
    fraction: Float,
    sliderTag: String,
    onFractionChange: (Float) -> Unit,
) {
    Text(
        text = "$label (${(fraction * PERCENT_SCALE).roundToInt()}%)",
        style = MaterialTheme.typography.bodySmall,
    )
    Slider(
        value = fraction.coerceIn(0f, 1f),
        onValueChange = onFractionChange,
        valueRange = 0f..1f,
        modifier = Modifier.testTag(sliderTag),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorSwatchRow(
    title: String,
    autoArgb: Int,
    selectedArgb: Int?,
    swatches: List<HudColorSwatch>,
    onSelect: (Int?) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = selectedArgb == null,
                onClick = { onSelect(null) },
                leadingIcon = { SwatchDot(autoArgb) },
                label = { Text("Auto") },
            )
            for (swatch in swatches) {
                FilterChip(
                    selected = selectedArgb == swatch.argb,
                    onClick = { onSelect(swatch.argb) },
                    leadingIcon = { SwatchDot(swatch.argb) },
                    label = { Text(swatch.label) },
                )
            }
        }
    }
}

@Composable
private fun SwatchDot(argb: Int) {
    Box(
        Modifier
            .size(10.dp)
            .background(Color(argb), CircleShape),
    )
}

@Composable
private fun RotationAndOpacitySection(
    widget: HudWidget,
    onUpdate: ((HudWidget) -> HudWidget) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DegreeField(
            degrees = widget.rotationDegrees,
            onDegrees = { deg -> onUpdate { it.copy(rotationDegrees = deg) } },
            modifier = Modifier.weight(1f),
        )
        PercentField(
            label = "Opacity %",
            fraction = widget.opacity,
            onFraction = { v -> onUpdate { it.copy(opacity = v) } },
            modifier = Modifier.weight(1f),
        )
        PercentField(
            label = "Bg %",
            fraction = widget.backgroundOpacity,
            onFraction = { v -> onUpdate { it.copy(backgroundOpacity = v) } },
            modifier = Modifier.weight(1f),
        )
    }
    Text("Rotation (${widget.rotationDegrees.roundToInt()}°)", style = MaterialTheme.typography.bodySmall)
    Slider(
        value = widget.rotationDegrees.coerceIn(-HALF_CIRCLE_DEG, HALF_CIRCLE_DEG),
        onValueChange = { deg -> onUpdate { it.copy(rotationDegrees = deg) } },
        valueRange = -HALF_CIRCLE_DEG..HALF_CIRCLE_DEG,
    )
    Text(
        text = "Element opacity (${(widget.opacity * PERCENT_SCALE).roundToInt()}%)",
        style = MaterialTheme.typography.bodySmall,
    )
    Slider(
        value = widget.opacity,
        onValueChange = { alpha -> onUpdate { it.copy(opacity = alpha) } },
        valueRange = 0f..1f,
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "Background (${(widget.backgroundOpacity * PERCENT_SCALE).roundToInt()}%)",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = {
                val target = if (widget.backgroundOpacity > 0f) 0f else 1f
                onUpdate { it.copy(backgroundOpacity = target) }
            },
        ) {
            Text(if (widget.backgroundOpacity > 0f) "Vanish background" else "Restore background")
        }
    }
    Slider(
        value = widget.backgroundOpacity,
        onValueChange = { bg -> onUpdate { it.copy(backgroundOpacity = bg) } },
        valueRange = 0f..1f,
    )
}

@Composable
private fun PercentField(
    label: String,
    fraction: Float,
    onFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val formatted = remember(fraction) { String.format(Locale.ROOT, "%.1f", fraction * PERCENT_SCALE) }
    var text by remember { mutableStateOf(formatted) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(formatted, focused) {
        if (!focused) text = formatted
    }
    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            text = next
            next.toFloatOrNull()?.let { onFraction(it / PERCENT_SCALE) }
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier.onFocusChanged { focused = it.isFocused },
    )
}

@Composable
private fun DegreeField(
    degrees: Float,
    onDegrees: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val formatted = remember(degrees) { String.format(Locale.ROOT, "%.0f", degrees) }
    var text by remember { mutableStateOf(formatted) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(formatted, focused) {
        if (!focused) text = formatted
    }
    OutlinedTextField(
        value = text,
        onValueChange = { next ->
            text = next
            next.toFloatOrNull()?.let(onDegrees)
        },
        label = { Text("Rot °") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = modifier.onFocusChanged { focused = it.isFocused },
    )
}

private fun presentationLabel(p: Presentation): String = when (p) {
    Presentation.VALUE -> "Value"
    Presentation.GAUGE -> "Gauge"
    Presentation.BAR -> "Bar"
    Presentation.THRESHOLD -> "Indicator"
    Presentation.MINIMAP -> "Mini-map"
    Presentation.ICON -> "Icon"
    Presentation.EPHEMERAL -> "Ephemeral"
}

@Composable
internal fun ExportStatusBanner(
    export: ExportJobSnapshot,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = LocalTilePalette.current.neutral,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val modeName = if (export.mode == ExportMode.WITH_HUD) "HUD video" else "Original video"
            when (export.status) {
                ExportStatus.RUNNING -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "Exporting $modeName · ${export.progressPercent}%",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onCancel) { Text("Cancel") }
                    }
                    LinearProgressIndicator(
                        progress = { export.progressPercent / PERCENT_SCALE },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                ExportStatus.SUCCEEDED -> {
                    Text(
                        "Exported $modeName (layout rev ${export.layoutRevision})",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    export.outputUri?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                ExportStatus.CANCELLED -> {
                    Text("Export cancelled", style = MaterialTheme.typography.titleSmall)
                }
                ExportStatus.FAILED -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Export failed",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            export.error?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        OutlinedButton(onClick = onRetry) { Text("Retry") }
                    }
                }
            }
        }
    }
}

internal const val ELEMENT_INVERT_BOOLEAN_TAG = "element_invert_boolean_switch"
internal const val ICON_ON_OPACITY_SLIDER_TAG = "element_icon_on_opacity_slider"
internal const val ICON_OFF_OPACITY_SLIDER_TAG = "element_icon_off_opacity_slider"
internal const val TEXT_OPACITY_SLIDER_TAG = "element_text_opacity_slider"
internal const val VALUE_OPACITY_SLIDER_TAG = "element_value_opacity_slider"
internal const val THRESHOLD_VALUE_INPUT_TAG = "element_threshold_value_input"
internal const val MINIMAP_SHOW_AHEAD_TAG = "element_minimap_show_ahead_chip"
internal const val MINIMAP_HIDE_AHEAD_TAG = "element_minimap_hide_ahead_chip"
internal const val MINIMAP_PERSPECTIVE_TOP_TAG = "element_minimap_perspective_top_chip"
internal const val MINIMAP_PERSPECTIVE_INCLINED_TAG = "element_minimap_perspective_inclined_chip"
internal const val MINIMAP_SHOW_RINGS_TAG = "element_minimap_show_rings_chip"
internal const val MINIMAP_HIDE_RINGS_TAG = "element_minimap_hide_rings_chip"
internal const val MINIMAP_TILT_SLIDER_TAG = "element_minimap_tilt_slider"
internal const val MINIMAP_WINDOW_SWITCH_TAG = "element_minimap_window_switch"
internal const val MINIMAP_AHEAD_M_SLIDER_TAG = "element_minimap_ahead_m_slider"
internal const val MINIMAP_BEHIND_M_SLIDER_TAG = "element_minimap_behind_m_slider"
internal const val MINIMAP_HIGHLIGHT_CHIP_PREFIX = "element_minimap_highlight_"

@Composable
internal fun SyncAdjustmentDialog(
    hudDelayMs: Long,
    report: SyncReport?,
    onSetDelayMs: (Long) -> Unit,
    onAdjustMs: (Long) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(hudDelayMs.toString()) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(hudDelayMs, focused) {
        if (!focused) text = hudDelayMs.toString()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Telemetry sync") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Positive delay moves the HUD later relative to the video. " +
                        "Reset returns to the automatic estimate.",
                    style = MaterialTheme.typography.bodySmall,
                )
                report?.let {
                    Text("Measured: ${TripFormat.sync(it)}", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { next ->
                        text = next
                        next.toLongOrNull()?.let(onSetDelayMs)
                    },
                    label = { Text("HUD delay (ms)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { onAdjustMs(-LARGE_SYNC_STEP_MS) }, Modifier.weight(1f)) { Text("-500") }
                    OutlinedButton(onClick = { onAdjustMs(-SMALL_SYNC_STEP_MS) }, Modifier.weight(1f)) { Text("-50") }
                    OutlinedButton(onClick = { onAdjustMs(SMALL_SYNC_STEP_MS) }, Modifier.weight(1f)) { Text("+50") }
                    OutlinedButton(onClick = { onAdjustMs(LARGE_SYNC_STEP_MS) }, Modifier.weight(1f)) { Text("+500") }
                }
            }
        },
        dismissButton = { TextButton(onClick = onReset) { Text("Reset to auto") } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@Composable
internal fun PresetsDialog(
    presets: List<HudPreset>,
    activePresetId: String?,
    onApply: (HudPreset) -> Unit,
    onSaveNew: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var newName by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("HUD presets") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = PRESET_LIST_MAX_DP.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(presets, key = { it.id }) { preset ->
                        PresetRow(
                            preset = preset,
                            selected = preset.id == activePresetId,
                            onApply = {
                                onApply(preset)
                                onDismiss()
                            },
                            onDelete = { onDelete(preset.id) },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("Save current as preset") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            onSaveNew(newName)
                            newName = ""
                        },
                    ) { Text("Save") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun PresetRow(
    preset: HudPreset,
    selected: Boolean,
    onApply: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        onClick = onApply,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = LocalTilePalette.current.neutral,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(preset.name, style = MaterialTheme.typography.titleSmall)
                Text("${preset.widgets.size} elements", style = MaterialTheme.typography.bodySmall)
            }
            if (!preset.builtIn) {
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "Delete preset")
                }
            }
        }
    }
}

/**
 * Drawer body listing every HUD element currently placed on the clip, ordered
 * from front layer to back layer, so hidden or ephemeral elements with vanished
 * backgrounds remain easy to find, select, edit, or delete.
 */
@Composable
internal fun AddedElementsListContent(
    widgets: List<HudWidget>,
    catalog: SignalCatalog?,
    selectedWidgetId: String?,
    onSelectWidget: (String) -> Unit,
    onRemoveWidget: (String) -> Unit,
    onAddElement: () -> Unit,
) {
    if (widgets.isEmpty()) {
        Text(
            text = "No HUD elements added to this clip yet.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        Text(
            text = "Tap any element to highlight it on the video and open its options.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        for (widget in widgets.asReversed()) {
            val signal = PhoneGpsSignals.resolveSignal(catalog, widget.signalId)
            AddedElementRow(
                widget = widget,
                title = signal?.label ?: widget.signalId,
                selected = widget.id == selectedWidgetId,
                onSelect = { onSelectWidget(widget.id) },
                onRemove = { onRemoveWidget(widget.id) },
            )
        }
    }
    OutlinedButton(
        onClick = onAddElement,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.Add, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text("Add element")
    }
}

@Composable
private fun AddedElementRow(
    widget: HudWidget,
    title: String,
    selected: Boolean,
    onSelect: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        onClick = onSelect,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("added_element_row_${widget.id}"),
        shape = RoundedCornerShape(12.dp),
        color = LocalTilePalette.current.neutral,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        ),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = summarizeWidgetMeta(widget),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Filled.Delete, contentDescription = "Remove $title")
            }
        }
    }
}

internal fun summarizeWidgetMeta(widget: HudWidget): String {
    val presentationText = when (widget.presentation) {
        Presentation.GAUGE -> "Gauge (${widget.gaugeStyle.label})"
        Presentation.BAR -> "Bar (${widget.barStyle.label} · ${widget.barDirection.label})"
        Presentation.MINIMAP ->
            "Mini-map (${widget.miniMapStyle.label} · ${widget.miniMapCamera.label})"
        Presentation.THRESHOLD -> {
            val refText = formatThresholdNumber(widget.thresholdValue)
            val modeText = if (widget.thresholdMode == ThresholdMode.TERNARY) {
                "Ternary · $refText"
            } else {
                "${widget.thresholdComparator.symbol} $refText"
            }
            "Indicator ($modeText)"
        }
        else -> presentationLabel(widget.presentation)
    }
    return listOfNotNull(
        presentationText,
        widget.designPackId?.let { "Pack: $it" },
        "Ahead hidden".takeIf { widget.presentation == Presentation.MINIMAP && !widget.miniMapShowAhead },
        "3D ${widget.miniMapTiltDegrees.roundToInt()}°".takeIf {
            widget.presentation == Presentation.MINIMAP &&
                widget.miniMapCamera.isFollow &&
                widget.miniMapPerspective == MiniMapPerspective.INCLINED_BEHIND
        },
        "No circles".takeIf {
            widget.presentation == Presentation.MINIMAP &&
                widget.miniMapStyle == MiniMapStyle.VECTOR &&
                !widget.miniMapShowRings
        },
        "${widget.miniMapHighlights.size} highlights".takeIf {
            widget.presentation == Presentation.MINIMAP && widget.miniMapHighlights.isNotEmpty()
        },
        "Inverted".takeIf { widget.invertBoolean },
        "No BG".takeIf { widget.backgroundOpacity <= 0f },
        "Layer ${widget.layerOrder + 1}",
    ).joinToString(" · ")
}

private const val PERCENT_SCALE = 100f
private const val HALF_CIRCLE_DEG = 180f
private const val PRESET_LIST_MAX_DP = 240
private const val SMALL_SYNC_STEP_MS = 50L
private const val LARGE_SYNC_STEP_MS = 500L
