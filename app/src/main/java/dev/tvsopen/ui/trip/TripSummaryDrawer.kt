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
import dev.tvsopen.trip.MiniMapCameraMode
import dev.tvsopen.trip.MiniMapStyle
import dev.tvsopen.trip.SummaryExportAspect
import dev.tvsopen.trip.SummaryImageFormat
import dev.tvsopen.trip.SummaryMediaItem
import dev.tvsopen.trip.SummaryPlacementKind
import dev.tvsopen.trip.SummaryStageBackground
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
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MiniMapStyle.entries.forEach { style ->
                FilterChip(
                    selected = config.gpsMapStyle == style,
                    onClick = { controller.setGpsMapStyle(style) },
                    label = { Text(style.label) },
                )
            }
            listOf(MiniMapCameraMode.FULL_TRACK, MiniMapCameraMode.FOLLOW_NORTH_UP).forEach { cam ->
                FilterChip(
                    selected = config.gpsCameraMode == cam,
                    onClick = { controller.setGpsCameraMode(cam) },
                    label = { Text(cam.label) },
                )
            }
        }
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
