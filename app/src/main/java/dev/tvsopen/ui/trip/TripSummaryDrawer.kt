package dev.tvsopen.ui.trip

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.tvsopen.trip.DataframeFormat
import dev.tvsopen.trip.ExportStatus
import dev.tvsopen.trip.HudWidget
import dev.tvsopen.trip.MapHighlightKind
import dev.tvsopen.trip.MiniMapCameraMode
import dev.tvsopen.trip.MiniMapPerspective
import dev.tvsopen.trip.MiniMapStyle
import dev.tvsopen.trip.MiniMapZoom
import dev.tvsopen.trip.SummaryExportAspect
import dev.tvsopen.trip.SummaryImageFormat
import dev.tvsopen.trip.SummaryMediaItem
import dev.tvsopen.trip.SummaryPlacementKind
import dev.tvsopen.trip.SummaryStageBackground
import dev.tvsopen.trip.SummaryStatMetric
import dev.tvsopen.trip.SummaryVideoPacing
import dev.tvsopen.trip.SummaryVideoScope
import dev.tvsopen.trip.TripReviewController
import dev.tvsopen.trip.TripSummaryConfig
import dev.tvsopen.trip.TripSummaryController
import dev.tvsopen.trip.TripSummaryExporter
import dev.tvsopen.ui.theme.AppSwitch
import dev.tvsopen.ui.theme.NumberStyle
import kotlin.math.max
import kotlin.math.roundToInt

internal const val REVIEW_SUMMARY_DRAWER_TAG = "review_summary_drawer"
internal const val REVIEW_SUMMARY_SCRIM_TAG = "review_summary_scrim"
internal const val SUMMARY_GPS_PERSPECTIVE_INCLINED_TAG = "summary_gps_perspective_inclined_chip"
internal const val SUMMARY_GPS_PERSPECTIVE_TOP_TAG = "summary_gps_perspective_top_chip"
internal const val SUMMARY_GPS_RINGS_SWITCH_TAG = "summary_gps_rings_switch"
internal const val SUMMARY_GPS_WINDOW_SWITCH_TAG = "summary_gps_window_switch"
internal const val SUMMARY_SLOT_TAB_PREFIX = "summary_slot_tab_"
internal const val SUMMARY_SLOT_METRIC_PREFIX = "summary_slot_metric_"
internal const val SUMMARY_MAP_HIGHLIGHT_PREFIX = "summary_map_highlight_"

private enum class PendingPhotoPickTarget { WHOLE_TRIP, PIN_AT_PLAYHEAD, SELECTED_RANGE }

/**
 * Slide-in Summary & Media options drawer content:
 * - Stage Background swap (`Photo / Video` <-> `GPS Track`) & Complementary Inset toggle/scale
 * - Background Grading Opacity slider (`0%..94%`)
 * - Selected `[Start, End]` timeline range + stats scope switch
 * - Approach A media attachments (Whole-trip photo, Point pins w/ EXIF matching, Range photos & synced video clips)
 * - Telemetry dataframe export (`CSV` / `JSON`)
 */
@Suppress("LongParameterList") // cohesive summary drawer wiring controller actions and SAF document pickers
@Composable
internal fun TripSummaryDrawerContent(
    reviewState: TripReviewController.State,
    summaryState: TripSummaryController.State,
    summaryController: TripSummaryController,
    onSeekUs: (Long) -> Unit,
    onExportDataframes: (DataframeFormat) -> Unit,
) {
    var photoTarget by remember { mutableStateOf<PendingPhotoPickTarget?>(null) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        val target = photoTarget
        photoTarget = null
        if (uri != null && target != null) {
            when (target) {
                PendingPhotoPickTarget.WHOLE_TRIP -> summaryController.importWholeTripPhoto(uri)
                PendingPhotoPickTarget.PIN_AT_PLAYHEAD ->
                    summaryController.pinPhotoFromUri(uri, reviewState.positionUs)
                PendingPhotoPickTarget.SELECTED_RANGE ->
                    summaryController.assignPhotoRangeFromUri(uri, summaryState.rangeStartUs, summaryState.rangeEndUs)
            }
        }
    }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            summaryController.assignVideoRangeFromUri(uri, summaryState.rangeStartUs, summaryState.rangeEndUs)
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        summaryState.statusMessage?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = if (summaryState.statusIsError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
        }
        SummaryBackgroundAndInsetSection(config = summaryState.config, controller = summaryController)
        HorizontalDivider()
        SummaryGradingOpacitySection(
            opacity = summaryState.config.gradingOpacity,
            onChange = summaryController::setGradingOpacity,
        )
        HorizontalDivider()
        SummaryRangeSelectionSection(
            positionUs = reviewState.positionUs,
            totalDurationUs = max(reviewState.durationUs, summaryState.totalDurationUs),
            rangeStartUs = summaryState.rangeStartUs,
            rangeEndUs = summaryState.rangeEndUs,
            filterStats = summaryState.filterStatsToRange,
            onRangeChange = summaryController::setSelectedRange,
            onFilterChange = summaryController::setFilterStatsToRange,
        )
        HorizontalDivider()
        SummaryMediaAttachmentsSection(
            hasMainVideo = reviewState.hasVideo,
            positionUs = reviewState.positionUs,
            summaryState = summaryState,
            summaryController = summaryController,
            onPickPhoto = { target ->
                photoTarget = target
                photoPicker.launch("image/*")
            },
            onPickRangeVideo = { videoPicker.launch("video/*") },
            onJumpToUs = onSeekUs,
        )
        HorizontalDivider()
        SummaryVisualExportSection(
            tripId = reviewState.manifest?.id ?: summaryController.tripId,
            positionUs = reviewState.positionUs,
            summaryState = summaryState,
            summaryController = summaryController,
        )
        HorizontalDivider()
        SummaryDataframeExportSection(reviewState = reviewState, onExportDataframes = onExportDataframes)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryVisualExportSection(
    tripId: String,
    positionUs: Long,
    summaryState: TripSummaryController.State,
    summaryController: TripSummaryController,
) {
    val opts = summaryState.exportOptions
    val exporting = summaryState.isExporting
    val pngDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(SummaryImageFormat.PNG.mimeType),
    ) { uri: Uri? ->
        if (uri != null) summaryController.exportStaticCard(SummaryImageFormat.PNG, positionUs, uri)
    }
    val jpgDoc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(SummaryImageFormat.JPEG.mimeType),
    ) { uri: Uri? ->
        if (uri != null) summaryController.exportStaticCard(SummaryImageFormat.JPEG, positionUs, uri)
    }
    val mp4Doc = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("video/mp4"),
    ) { uri: Uri? ->
        if (uri != null) summaryController.exportAnimatedVideo(uri)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Export summary card & video", style = MaterialTheme.typography.titleMedium)

        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SummaryExportAspect.entries.forEach { aspect ->
                FilterChip(
                    selected = opts.aspect == aspect,
                    onClick = { summaryController.updateExportOptions { it.copy(aspect = aspect) } },
                    enabled = !exporting,
                    label = { Text(aspect.label) },
                )
            }
        }

        Text(
            "Static summary card (at ${TripFormat.durationUs(positionUs)})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    if (TripSummaryExporter.requiresDocumentPicker()) {
                        pngDoc.launch(TripSummaryExporter.suggestedImageName(tripId, SummaryImageFormat.PNG))
                    } else {
                        summaryController.exportStaticCard(SummaryImageFormat.PNG, positionUs)
                    }
                },
                enabled = !exporting,
                modifier = Modifier.weight(1f),
            ) {
                Text("Export PNG")
            }
            OutlinedButton(
                onClick = {
                    if (TripSummaryExporter.requiresDocumentPicker()) {
                        jpgDoc.launch(TripSummaryExporter.suggestedImageName(tripId, SummaryImageFormat.JPEG))
                    } else {
                        summaryController.exportStaticCard(SummaryImageFormat.JPEG, positionUs)
                    }
                },
                enabled = !exporting,
                modifier = Modifier.weight(1f),
            ) {
                Text("Export JPEG")
            }
        }

        SummaryAnimatedVideoExportBlock(
            tripId = tripId,
            summaryState = summaryState,
            summaryController = summaryController,
            onLaunchMp4Picker = { name -> mp4Doc.launch(name) },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryAnimatedVideoExportBlock(
    tripId: String,
    summaryState: TripSummaryController.State,
    summaryController: TripSummaryController,
    onLaunchMp4Picker: (String) -> Unit,
) {
    val opts = summaryState.exportOptions
    val exporting = summaryState.isExporting
    val progress = summaryState.exportProgress

    Text(
        "Animated summary video (MP4)",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SummaryVideoScope.entries.forEach { scope ->
            FilterChip(
                selected = opts.videoScope == scope,
                onClick = { summaryController.updateExportOptions { it.copy(videoScope = scope) } },
                enabled = !exporting,
                label = { Text(scope.label) },
            )
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SummaryVideoPacing.entries.forEach { pacing ->
            FilterChip(
                selected = opts.videoPacing == pacing,
                onClick = { summaryController.updateExportOptions { it.copy(videoPacing = pacing) } },
                enabled = !exporting,
                label = { Text(pacing.label) },
            )
        }
    }
    if (exporting) {
        LinearProgressIndicator(
            progress = { ((progress?.percent ?: 0) / PERCENT_DIVISOR).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(progress?.label.orEmpty(), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = summaryController::cancelSummaryExport) { Text("Cancel") }
        }
    } else {
        Button(
            onClick = {
                if (TripSummaryExporter.requiresDocumentPicker()) {
                    onLaunchMp4Picker(TripSummaryExporter.suggestedVideoName(tripId, opts.videoPacing))
                } else {
                    summaryController.exportAnimatedVideo()
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Export summary MP4 (${opts.videoPacing.label})")
        }
        progress?.let { done ->
            val msg = if (done.status == ExportStatus.FAILED) done.error ?: done.label else done.label
            val tone = if (done.status == ExportStatus.FAILED) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.primary
            }
            Text(msg, style = MaterialTheme.typography.bodySmall, color = tone)
        }
    }
}

private const val PERCENT_DIVISOR = 100f

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryBackgroundAndInsetSection(
    config: TripSummaryConfig,
    controller: TripSummaryController,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Stage layout", style = MaterialTheme.typography.titleMedium)
        Text(
            "Background layer",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SummaryStageBackground.entries.forEach { bg ->
                FilterChip(
                    selected = config.stageBackground == bg,
                    onClick = { controller.setStageBackground(bg) },
                    label = { Text(bg.label) },
                )
            }
        }
        val insetLabel = if (config.stageBackground == SummaryStageBackground.MEDIA) {
            "Show GPS Track element"
        } else {
            "Show Photo / Video element"
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(insetLabel, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            AppSwitch(checked = config.showInsetElement, onCheckedChange = controller::setShowInsetElement)
        }
        if (config.showInsetElement) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Element size (${(config.insetScale * 100).roundToInt()}%)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Slider(
                value = config.insetScale,
                onValueChange = controller::setInsetScale,
                valueRange = 0.22f..0.52f,
            )
        }
        SummaryGpsMapOptionsSection(config = config, controller = controller)
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        SummaryElementsCustomizationSection(config = config, controller = controller)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryElementsCustomizationSection(
    config: TripSummaryConfig,
    controller: TripSummaryController,
) {
    var selectedSlot by remember { mutableIntStateOf(0) }
    val primary = TripSummaryConfig.normalizeSlots(
        config.primaryMetrics,
        TripSummaryConfig.PRIMARY_SLOT_COUNT,
        TripSummaryConfig.DEFAULT_PRIMARY_METRICS,
    )
    val secondary = TripSummaryConfig.normalizeSlots(
        config.secondaryMetrics,
        TripSummaryConfig.SECONDARY_SLOT_COUNT,
        TripSummaryConfig.DEFAULT_SECONDARY_METRICS,
    )
    val isDefault = primary == TripSummaryConfig.DEFAULT_PRIMARY_METRICS &&
        secondary == TripSummaryConfig.DEFAULT_SECONDARY_METRICS

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Summary elements", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (!isDefault) {
            TextButton(
                onClick = {
                    controller.updateGpsMapConfig {
                        it.copy(
                            primaryMetrics = TripSummaryConfig.DEFAULT_PRIMARY_METRICS,
                            secondaryMetrics = TripSummaryConfig.DEFAULT_SECONDARY_METRICS,
                        )
                    }
                },
            ) {
                Text("Reset")
            }
        }
    }
    Text(
        "Select a tile or chip slot to change what it displays",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    SummarySlotSelectorTabs(primary, secondary, selectedSlot) { selectedSlot = it }
    val currentMetric = if (selectedSlot < TripSummaryConfig.PRIMARY_SLOT_COUNT) {
        primary[selectedSlot]
    } else {
        secondary[selectedSlot - TripSummaryConfig.PRIMARY_SLOT_COUNT]
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SummaryStatMetric.entries.forEach { metric ->
            FilterChip(
                selected = currentMetric == metric,
                onClick = {
                    controller.updateGpsMapConfig { cfg ->
                        if (selectedSlot < TripSummaryConfig.PRIMARY_SLOT_COUNT) {
                            cfg.withPrimaryMetric(selectedSlot, metric)
                        } else {
                            cfg.withSecondaryMetric(selectedSlot - TripSummaryConfig.PRIMARY_SLOT_COUNT, metric)
                        }
                    }
                },
                label = { Text(metric.label) },
                modifier = Modifier.testTag("$SUMMARY_SLOT_METRIC_PREFIX${metric.id}"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummarySlotSelectorTabs(
    primary: List<SummaryStatMetric>,
    secondary: List<SummaryStatMetric>,
    selectedSlot: Int,
    onSelectSlot: (Int) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        primary.forEachIndexed { idx, metric ->
            FilterChip(
                selected = selectedSlot == idx,
                onClick = { onSelectSlot(idx) },
                label = { Text("Tile ${idx + 1}: ${metric.label}") },
                modifier = Modifier.testTag("$SUMMARY_SLOT_TAB_PREFIX$idx"),
            )
        }
        secondary.forEachIndexed { idx, metric ->
            val slotIdx = TripSummaryConfig.PRIMARY_SLOT_COUNT + idx
            FilterChip(
                selected = selectedSlot == slotIdx,
                onClick = { onSelectSlot(slotIdx) },
                label = { Text("Chip ${idx + 1}: ${metric.label}") },
                modifier = Modifier.testTag("$SUMMARY_SLOT_TAB_PREFIX$slotIdx"),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryGpsMapOptionsSection(
    config: TripSummaryConfig,
    controller: TripSummaryController,
) {
    Text(
        "GPS map style & camera",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MiniMapStyle.entries.forEach { style ->
            FilterChip(
                selected = config.gpsMapStyle == style,
                onClick = { controller.setGpsMapStyle(style) },
                label = { Text(style.label) },
            )
        }
    }
    if (config.gpsMapStyle == MiniMapStyle.STREET_TILES) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = config.gpsDarkTiles,
                onClick = { controller.updateGpsMapConfig { it.copy(gpsDarkTiles = true) } },
                label = { Text("Dark HUD") },
            )
            FilterChip(
                selected = !config.gpsDarkTiles,
                onClick = { controller.updateGpsMapConfig { it.copy(gpsDarkTiles = false) } },
                label = { Text("Light OSM") },
            )
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MiniMapCameraMode.entries.forEach { cam ->
            FilterChip(
                selected = config.gpsCameraMode == cam,
                onClick = { controller.setGpsCameraMode(cam) },
                label = { Text(cam.label) },
            )
        }
    }
    SummaryGpsPerspectiveAndExtras(config = config, controller = controller)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryGpsPerspectiveAndExtras(
    config: TripSummaryConfig,
    controller: TripSummaryController,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(
            selected = config.gpsPerspective == MiniMapPerspective.TOP_DOWN,
            onClick = { controller.updateGpsMapConfig { it.copy(gpsPerspective = MiniMapPerspective.TOP_DOWN) } },
            label = { Text(MiniMapPerspective.TOP_DOWN.label) },
            modifier = Modifier.testTag(SUMMARY_GPS_PERSPECTIVE_TOP_TAG),
        )
        FilterChip(
            selected = config.gpsPerspective == MiniMapPerspective.INCLINED_BEHIND,
            onClick = {
                controller.updateGpsMapConfig {
                    it.copy(
                        gpsCameraMode = MiniMapCameraMode.FOLLOW_HEADING_UP,
                        gpsPerspective = MiniMapPerspective.INCLINED_BEHIND,
                    )
                }
            },
            label = { Text(MiniMapPerspective.INCLINED_BEHIND.label) },
            modifier = Modifier.testTag(SUMMARY_GPS_PERSPECTIVE_INCLINED_TAG),
        )
    }
    if (config.gpsCameraMode.isFollow) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MiniMapZoom.entries.forEach { zoom ->
                FilterChip(
                    selected = config.gpsZoom == zoom,
                    onClick = { controller.updateGpsMapConfig { it.copy(gpsZoom = zoom) } },
                    label = { Text(zoom.label) },
                )
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Show path ahead", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            AppSwitch(
                checked = config.gpsShowAhead,
                onCheckedChange = { show -> controller.updateGpsMapConfig { it.copy(gpsShowAhead = show) } },
            )
        }
    }
    if (config.gpsPerspective == MiniMapPerspective.INCLINED_BEHIND && config.gpsCameraMode.isFollow) {
        SummaryGpsInclinedControls(config = config, controller = controller)
    }
    SummaryGpsRingsToggleIfVector(config = config, controller = controller)
}

@Composable
private fun SummaryGpsRingsToggleIfVector(
    config: TripSummaryConfig,
    controller: TripSummaryController,
) {
    if (config.gpsMapStyle == MiniMapStyle.VECTOR) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Show concentric circles",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            AppSwitch(
                checked = config.gpsShowRings,
                onCheckedChange = { show -> controller.updateGpsMapConfig { it.copy(gpsShowRings = show) } },
                modifier = Modifier.testTag(SUMMARY_GPS_RINGS_SWITCH_TAG),
            )
        }
    }
    SummaryGpsHighlightsChips(config = config, controller = controller)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryGpsHighlightsChips(
    config: TripSummaryConfig,
    controller: TripSummaryController,
) {
    Text(
        "Map highlights",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        MapHighlightKind.entries.forEach { kind ->
            FilterChip(
                selected = kind in config.gpsHighlights,
                onClick = { controller.updateGpsMapConfig { it.toggleGpsHighlight(kind) } },
                label = { Text(kind.label) },
                modifier = Modifier.testTag("$SUMMARY_MAP_HIGHLIGHT_PREFIX${kind.id}"),
            )
        }
    }
}

@Composable
private fun SummaryGpsInclinedControls(
    config: TripSummaryConfig,
    controller: TripSummaryController,
) {
    Text(
        "Tilt angle (${config.gpsTiltDegrees.roundToInt()}°)",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Slider(
        value = config.gpsTiltDegrees,
        onValueChange = { deg -> controller.updateGpsMapConfig { it.copy(gpsTiltDegrees = deg) } },
        valueRange = HudWidget.MIN_MINIMAP_TILT_DEG..HudWidget.MAX_MINIMAP_TILT_DEG,
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "Limit range ahead & behind",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        AppSwitch(
            checked = config.gpsWindowEnabled,
            onCheckedChange = { enabled -> controller.updateGpsMapConfig { it.copy(gpsWindowEnabled = enabled) } },
            modifier = Modifier.testTag(SUMMARY_GPS_WINDOW_SWITCH_TAG),
        )
    }
    if (config.gpsWindowEnabled) {
        Text(
            "In front (${config.gpsAheadMeters.roundToInt()} m)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = config.gpsAheadMeters,
            onValueChange = { m -> controller.updateGpsMapConfig { it.copy(gpsAheadMeters = m) } },
            valueRange = HudWidget.MIN_MINIMAP_AHEAD_M..HudWidget.MAX_MINIMAP_AHEAD_M,
        )
        Text(
            "Behind (${config.gpsBehindMeters.roundToInt()} m)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = config.gpsBehindMeters,
            onValueChange = { m -> controller.updateGpsMapConfig { it.copy(gpsBehindMeters = m) } },
            valueRange = HudWidget.MIN_MINIMAP_BEHIND_M..HudWidget.MAX_MINIMAP_BEHIND_M,
        )
    }
}

@Composable
private fun SummaryGradingOpacitySection(
    opacity: Float,
    onChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Background grading opacity", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "${(opacity * 100).roundToInt()}%",
                style = MaterialTheme.typography.bodyMedium.merge(NumberStyle),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = opacity,
            onValueChange = onChange,
            valueRange = TripSummaryConfig.MIN_GRADING_OPACITY..TripSummaryConfig.MAX_GRADING_OPACITY,
        )
    }
}

@Suppress("LongParameterList") // range bounds sliders + playhead snap buttons + stats filter toggle
@Composable
private fun SummaryRangeSelectionSection(
    positionUs: Long,
    totalDurationUs: Long,
    rangeStartUs: Long,
    rangeEndUs: Long,
    filterStats: Boolean,
    onRangeChange: (Long, Long) -> Unit,
    onFilterChange: (Boolean) -> Unit,
) {
    val safeTotal = totalDurationUs.coerceAtLeast(1L)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Selected timeline range", style = MaterialTheme.typography.titleMedium)
                Text(
                    "${TripFormat.durationUs(rangeStartUs)} – ${TripFormat.durationUs(rangeEndUs)}",
                    style = MaterialTheme.typography.bodySmall.merge(NumberStyle),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Filter stats to selected range",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            AppSwitch(checked = filterStats, onCheckedChange = onFilterChange)
        }
        Text("Start: ${TripFormat.durationUs(rangeStartUs)}", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = (rangeStartUs.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f),
            onValueChange = { frac ->
                val nextStart = (frac * safeTotal).toLong().coerceAtMost(rangeEndUs)
                onRangeChange(nextStart, rangeEndUs)
            },
        )
        Text("End: ${TripFormat.durationUs(rangeEndUs)}", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = (rangeEndUs.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f),
            onValueChange = { frac ->
                val nextEnd = (frac * safeTotal).toLong().coerceAtLeast(rangeStartUs)
                onRangeChange(rangeStartUs, nextEnd)
            },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { onRangeChange(positionUs.coerceAtMost(rangeEndUs), rangeEndUs) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Start @ Playhead")
            }
            OutlinedButton(
                onClick = { onRangeChange(rangeStartUs, positionUs.coerceAtLeast(rangeStartUs)) },
                modifier = Modifier.weight(1f),
            ) {
                Text("End @ Playhead")
            }
        }
    }
}

@Suppress("LongParameterList") // Approach A whole-trip, point-pin, and range-span media controls
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SummaryMediaAttachmentsSection(
    hasMainVideo: Boolean,
    positionUs: Long,
    summaryState: TripSummaryController.State,
    summaryController: TripSummaryController,
    onPickPhoto: (PendingPhotoPickTarget) -> Unit,
    onPickRangeVideo: () -> Unit,
    onJumpToUs: (Long) -> Unit,
) {
    val config = summaryState.config
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Background pictures & synced clips", style = MaterialTheme.typography.titleMedium)

        val fallbackName = config.wholeTripPhotoLabel.takeIf { config.wholeTripPhotoPath != null } ?: "None"
        Text(
            "Whole-trip fallback picture: $fallbackName",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { onPickPhoto(PendingPhotoPickTarget.WHOLE_TRIP) }) {
                Text("Choose picture")
            }
            if (hasMainVideo) {
                OutlinedButton(onClick = { summaryController.grabTripVideoFrame(positionUs, asWholeTrip = true) }) {
                    Text("Use video frame")
                }
            }
            if (config.wholeTripPhotoPath != null) {
                TextButton(onClick = summaryController::clearWholeTripPhoto) { Text("Clear") }
            }
        }

        Text(
            "Point in time (${TripFormat.durationUs(positionUs)})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { onPickPhoto(PendingPhotoPickTarget.PIN_AT_PLAYHEAD) }) {
                Text("+ Pin picture")
            }
            if (hasMainVideo) {
                OutlinedButton(onClick = { summaryController.grabTripVideoFrame(positionUs) }) {
                    Text("+ Pin video snapshot")
                }
            }
        }

        Text(
            "Selected range (${TripFormat.durationUs(summaryState.rangeStartUs)}–" +
                "${TripFormat.durationUs(summaryState.rangeEndUs)})",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { onPickPhoto(PendingPhotoPickTarget.SELECTED_RANGE) }) {
                Text("+ Picture on range")
            }
            Button(onClick = onPickRangeVideo) {
                Text("+ Sync video clip")
            }
            if (hasMainVideo) {
                OutlinedButton(
                    onClick = {
                        summaryController.syncMainRecordingToRange(summaryState.rangeStartUs, summaryState.rangeEndUs)
                    },
                ) {
                    Text("+ Sync trip video")
                }
            }
        }

        if (config.items.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            config.items.forEach { item ->
                SummaryAttachedItemRow(
                    item = item,
                    onJump = {
                        val target = if (item.placement == SummaryPlacementKind.POINT) item.atUs else item.startUs
                        onJumpToUs(target)
                    },
                    onRemove = { summaryController.removeMediaItem(item.id) },
                )
            }
        }
    }
}

@Composable
private fun SummaryAttachedItemRow(
    item: SummaryMediaItem,
    onJump: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        onClick = onJump,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = item.label.ifBlank { item.relativePath },
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            TextButton(onClick = onRemove) { Text("Remove") }
        }
    }
}

@Composable
private fun SummaryDataframeExportSection(
    reviewState: TripReviewController.State,
    onExportDataframes: (DataframeFormat) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Export telemetry", style = MaterialTheme.typography.titleMedium)
        reviewState.dataframeMessage?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = if (reviewState.dataframeError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { onExportDataframes(DataframeFormat.CSV) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Export CSV")
            }
            OutlinedButton(
                onClick = { onExportDataframes(DataframeFormat.JSON) },
                modifier = Modifier.weight(1f),
            ) {
                Text("Export JSON")
            }
        }
    }
}
