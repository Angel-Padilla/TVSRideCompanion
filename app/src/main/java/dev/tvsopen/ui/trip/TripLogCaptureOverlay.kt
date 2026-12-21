package dev.tvsopen.ui.trip

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.tvsopen.session.Telemetry
import dev.tvsopen.trip.TripCaptureController
import dev.tvsopen.trip.TripCaptureController.Phase
import dev.tvsopen.trip.TripCaptureMode
import dev.tvsopen.ui.theme.LocalTilePalette
import dev.tvsopen.ui.theme.NumberStyle
import java.util.Locale

internal const val CAPTURE_MODE_CHIP_PREFIX = "capture_mode_"
internal const val MID_LOG_SNAP_BUTTON_TAG = "mid_log_snap_photo"
internal const val MID_LOG_CLIP_BUTTON_TAG = "mid_log_short_clip"

/** Floating mode switcher (`Record trip` vs `Log trip`) shown on the Capture screen while idle. */
@Composable
internal fun CaptureModeSelectorRow(
    mode: TripCaptureMode,
    enabled: Boolean,
    onSelectMode: (TripCaptureMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TripCaptureMode.entries.forEach { entry ->
            FilterChip(
                selected = mode == entry,
                onClick = { onSelectMode(entry) },
                enabled = enabled,
                label = { Text(entry.label) },
                modifier = Modifier.testTag("$CAPTURE_MODE_CHIP_PREFIX${entry.id}"),
            )
        }
    }
}

/**
 * Low-power telemetry dashboard backdrop shown instead of the live CameraX
 * viewfinder when [TripCaptureMode.LOG_ONLY] is selected.
 */
@Composable
internal fun TripLogBackdrop(
    state: TripCaptureController.State,
    telemetry: Telemetry,
    gpsEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTilePalette.current
    val liveSpeed = state.liveGpsSpeedKmh ?: telemetry.speedKmh?.toDouble()
    val recording = state.phase == Phase.RECORDING

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(palette.blackout),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 96.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = if (recording) {
                    "LOGGING TRIP · ${TripFormat.elapsed(state.recordedNanos)}"
                } else {
                    "TRIP LOG · CAMERA OFF"
                },
                style = MaterialTheme.typography.labelLarge.merge(NumberStyle),
                color = palette.connected,
            )

            Text(
                text = liveSpeed?.let { String.format(Locale.ROOT, "%.1f km/h", it) } ?: "0.0 km/h",
                style = MaterialTheme.typography.headlineLarge.merge(NumberStyle),
                color = MaterialTheme.colorScheme.onPrimary,
            )

            Text(
                text = buildLogSensorLine(state, gpsEnabled),
                style = MaterialTheme.typography.bodySmall.merge(NumberStyle),
                color = palette.onBlackout,
                textAlign = TextAlign.Center,
            )

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LogLiveStatCard(
                    label = "Top speed",
                    value = state.liveTopSpeedKmh?.let { String.format(Locale.ROOT, "%.1f km/h", it) } ?: "—",
                    modifier = Modifier.weight(1f),
                )
                LogLiveStatCard(
                    label = "Altitude",
                    value = state.liveAltitudeM?.let { String.format(Locale.ROOT, "%.0f m", it) } ?: "—",
                    modifier = Modifier.weight(1f),
                )
                LogLiveStatCard(
                    label = "BLE frames",
                    value = state.clipFrames.toString(),
                    modifier = Modifier.weight(1f),
                )
            }

            state.midLogMessage?.let { note ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                ) {
                    Text(
                        text = note,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }
    }
}

private fun buildLogSensorLine(state: TripCaptureController.State, gpsEnabled: Boolean): String {
    val gpsPart = if (gpsEnabled) "GPS ${state.clipGpsFixes} fixes" else "GPS off"
    val baroPart = "Baro ${state.clipBaroSamples} samples"
    val mediaPart = if (state.midLogSnapshots > 0 || state.midLogClips > 0) {
        " · ${state.midLogSnapshots} snaps, ${state.midLogClips} clips"
    } else {
        ""
    }
    return "$gpsPart · $baroPart$mediaPart"
}

@Composable
private fun LogLiveStatCard(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = LocalTilePalette.current.neutral,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.merge(NumberStyle),
            )
        }
    }
}

/**
 * On-demand snapshot and short-clip buttons available while a [TripCaptureMode.LOG_ONLY]
 * trip is running, pinning media directly onto the active trip's Approach A timeline.
 */
@Composable
internal fun MidLogMediaActionRow(
    clipRecording: Boolean,
    cameraGranted: Boolean,
    onAskCamera: () -> Unit,
    onSnapPhoto: () -> Unit,
    onToggleShortClip: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedButton(
            onClick = { if (cameraGranted) onSnapPhoto() else onAskCamera() },
            enabled = !clipRecording,
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
            ),
            modifier = Modifier
                .weight(1f)
                .testTag(MID_LOG_SNAP_BUTTON_TAG),
        ) {
            Text("Snap photo")
        }
        Spacer(Modifier.width(2.dp))
        if (clipRecording) {
            Button(
                onClick = onToggleShortClip,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier
                    .weight(1f)
                    .testTag(MID_LOG_CLIP_BUTTON_TAG),
            ) {
                Text("Stop clip")
            }
        } else {
            OutlinedButton(
                onClick = { if (cameraGranted) onToggleShortClip() else onAskCamera() },
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag(MID_LOG_CLIP_BUTTON_TAG),
            ) {
                Text("Short clip")
            }
        }
    }
}
