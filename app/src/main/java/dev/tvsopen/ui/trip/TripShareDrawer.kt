package dev.tvsopen.ui.trip

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.tvsopen.trip.ExportMode
import dev.tvsopen.trip.ExportStatus
import dev.tvsopen.trip.SummaryExportAspect
import dev.tvsopen.trip.SummaryImageFormat
import dev.tvsopen.trip.SummaryVideoPacing
import dev.tvsopen.trip.SummaryVideoScope
import dev.tvsopen.trip.TripReviewController
import dev.tvsopen.trip.TripShareController
import dev.tvsopen.trip.TripShareHelper
import dev.tvsopen.trip.TripSummaryController
import dev.tvsopen.ui.theme.AppSwitch

internal const val SHARE_PNG_CARD_BUTTON_TAG = "share_png_card_button"
internal const val SHARE_JPEG_CARD_BUTTON_TAG = "share_jpeg_card_button"
internal const val SHARE_SUMMARY_MP4_BUTTON_TAG = "share_summary_mp4_button"
internal const val SHARE_HUD_VIDEO_BUTTON_TAG = "share_hud_video_button"
internal const val SHARE_CAPTION_SWITCH_TAG = "share_caption_switch"

private const val SHARE_PERCENT_DIVISOR = 100f

/**
 * Slide-in **Share trip** drawer for sending static Summary Cards (`PNG` / `JPEG`),
 * Animated Summary Videos (`15s` / `30s` / `60s` / `1×` `MP4` reels), or
 * HUD-rendered ride videos directly to social media and messaging apps via
 * Android's system share sheet (`Intent.ACTION_SEND`).
 */
@Composable
internal fun TripShareDrawerContent(
    reviewState: TripReviewController.State,
    summaryState: TripSummaryController.State,
    summaryController: TripSummaryController,
    shareState: TripShareController.State,
    shareController: TripShareController,
) {
    val busy = shareState.isPreparing
    val captionPreview = remember(summaryState.activeAnalytics) {
        TripShareHelper.formatRideCaption(summaryState.activeAnalytics)
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ShareProgressBanner(shareState = shareState, onCancel = shareController::cancelShare)

        ShareGeneralOptionsSection(
            includeCaption = shareState.includeCaption,
            captionPreview = captionPreview,
            alsoSaveToGallery = shareState.alsoSaveToGallery,
            aspect = summaryState.exportOptions.aspect,
            enabled = !busy,
            onToggleCaption = shareController::setIncludeCaption,
            onToggleSaveCopy = shareController::setAlsoSaveToGallery,
            onSelectAspect = { aspect -> summaryController.updateExportOptions { it.copy(aspect = aspect) } },
        )

        HorizontalDivider()
        ShareSummaryCardSection(
            positionUs = reviewState.positionUs,
            enabled = !busy,
            onShareFormat = { fmt ->
                shareController.shareSummaryCard(fmt, reviewState.positionUs, reviewState, summaryState)
            },
        )

        HorizontalDivider()
        ShareSummaryVideoSection(
            summaryState = summaryState,
            enabled = !busy,
            onSelectScope = { sc -> summaryController.updateExportOptions { it.copy(videoScope = sc) } },
            onSelectPacing = { pc -> summaryController.updateExportOptions { it.copy(videoPacing = pc) } },
            onShareSummaryMp4 = { shareController.shareSummaryVideo(reviewState, summaryState) },
        )

        if (reviewState.hasVideo) {
            HorizontalDivider()
            ShareCameraRecordingSection(
                enabled = !busy,
                onShareHudVideo = {
                    shareController.shareRideRecording(ExportMode.WITH_HUD, reviewState, summaryState)
                },
                onShareOriginalVideo = {
                    shareController.shareRideRecording(ExportMode.ORIGINAL, reviewState, summaryState)
                },
            )
        }
    }
}

@Composable
private fun ShareProgressBanner(
    shareState: TripShareController.State,
    onCancel: () -> Unit,
) {
    val progress = shareState.progress ?: return
    if (progress.isRunning) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            LinearProgressIndicator(
                progress = { (progress.percent / SHARE_PERCENT_DIVISOR).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(progress.label, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onCancel) { Text("Cancel") }
            }
        }
    } else {
        val text = if (progress.status == ExportStatus.FAILED) progress.error ?: progress.label else progress.label
        val color = if (progress.status == ExportStatus.FAILED) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.primary
        }
        Text(text = text, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

@Suppress("LongParameterList") // general share switches (caption, gallery backup, Stories/Feed aspect ratio)
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShareGeneralOptionsSection(
    includeCaption: Boolean,
    captionPreview: String?,
    alsoSaveToGallery: Boolean,
    aspect: SummaryExportAspect,
    enabled: Boolean,
    onToggleCaption: (Boolean) -> Unit,
    onToggleSaveCopy: (Boolean) -> Unit,
    onSelectAspect: (SummaryExportAspect) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Social format & options", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SummaryExportAspect.entries.forEach { entry ->
                FilterChip(
                    selected = aspect == entry,
                    onClick = { onSelectAspect(entry) },
                    enabled = enabled,
                    label = { Text(entry.label) },
                )
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Include ride stats caption", style = MaterialTheme.typography.bodyMedium)
                if (includeCaption && captionPreview != null) {
                    Text(
                        text = captionPreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            AppSwitch(
                checked = includeCaption,
                onCheckedChange = onToggleCaption.takeIf { enabled },
                modifier = Modifier.testTag(SHARE_CAPTION_SWITCH_TAG),
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Also save copy to device gallery",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            AppSwitch(checked = alsoSaveToGallery, onCheckedChange = onToggleSaveCopy.takeIf { enabled })
        }
    }
}

@Composable
private fun ShareSummaryCardSection(
    positionUs: Long,
    enabled: Boolean,
    onShareFormat: (SummaryImageFormat) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Share summary card", style = MaterialTheme.typography.titleMedium)
        Text(
            "Snapshot at ${TripFormat.durationUs(positionUs)} with current background & stats",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { onShareFormat(SummaryImageFormat.PNG) },
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .testTag(SHARE_PNG_CARD_BUTTON_TAG),
            ) {
                Text("Share PNG")
            }
            OutlinedButton(
                onClick = { onShareFormat(SummaryImageFormat.JPEG) },
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .testTag(SHARE_JPEG_CARD_BUTTON_TAG),
            ) {
                Text("Share JPEG")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShareSummaryVideoSection(
    summaryState: TripSummaryController.State,
    enabled: Boolean,
    onSelectScope: (SummaryVideoScope) -> Unit,
    onSelectPacing: (SummaryVideoPacing) -> Unit,
    onShareSummaryMp4: () -> Unit,
) {
    val opts = summaryState.exportOptions
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Share animated summary video", style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SummaryVideoScope.entries.forEach { scope ->
                FilterChip(
                    selected = opts.videoScope == scope,
                    onClick = { onSelectScope(scope) },
                    enabled = enabled,
                    label = { Text(scope.label) },
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SummaryVideoPacing.entries.forEach { pacing ->
                FilterChip(
                    selected = opts.videoPacing == pacing,
                    onClick = { onSelectPacing(pacing) },
                    enabled = enabled,
                    label = { Text(pacing.label) },
                )
            }
        }
        Button(
            onClick = onShareSummaryMp4,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(SHARE_SUMMARY_MP4_BUTTON_TAG),
        ) {
            Text("Share summary MP4 (${opts.videoPacing.label})")
        }
    }
}

@Composable
private fun ShareCameraRecordingSection(
    enabled: Boolean,
    onShareHudVideo: () -> Unit,
    onShareOriginalVideo: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Share camera recording", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onShareHudVideo,
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .testTag(SHARE_HUD_VIDEO_BUTTON_TAG),
            ) {
                Text("With HUD")
            }
            OutlinedButton(
                onClick = onShareOriginalVideo,
                enabled = enabled,
                modifier = Modifier.weight(1f),
            ) {
                Text("Original MP4")
            }
        }
    }
}
