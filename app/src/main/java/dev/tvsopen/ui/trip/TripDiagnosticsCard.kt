package dev.tvsopen.ui.trip

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.tvsopen.protocol.FrameDropKind
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.ConnectionSnapshot
import dev.tvsopen.session.LinkDiagnosticsSnapshot
import dev.tvsopen.session.Telemetry
import dev.tvsopen.session.TelemetryHealth
import dev.tvsopen.trip.TripCaptureController
import dev.tvsopen.ui.theme.AppSwitch
import dev.tvsopen.ui.theme.LocalTilePalette

/** Viewfinder badge shown during recording, making 0-frame, partial, or stalled telemetry unmistakable on the go. */
@Composable
internal fun LiveRecordingOverlay(
    state: TripCaptureController.State,
    diag: LinkDiagnosticsSnapshot,
    telemetry: Telemetry,
    nowMs: Long,
    modifier: Modifier = Modifier,
) {
    val health = diag.health(nowMs)
    val healthy = health == TelemetryHealth.RECEIVING && state.clipFrames > 0
    val showReadings = healthy || (health == TelemetryHealth.PARTIAL_STREAM && state.clipFrames > 0)
    val clipRejected = (diag.rejectedCount - state.clipRejectedStart).coerceAtLeast(0L)
    val dotColor = if (healthy) LocalTilePalette.current.connected else MaterialTheme.colorScheme.error
    val borderColor = if (healthy) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.error

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        border = BorderStroke(if (healthy) 1.dp else 2.dp, borderColor),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(dotColor, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = TripFormat.recordingOverlayText(
                        elapsedNanos = state.recordedNanos,
                        clipFrames = state.clipFrames,
                        clipRejected = clipRejected,
                        diag = diag,
                        nowMs = nowMs,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (healthy) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                )
            }
            if (showReadings) {
                TripFormat.liveReadingsLine(telemetry)?.let { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (state.clipGpsFixes > 0) {
                Text(
                    text = TripFormat.gpsCaptureSubtitle(true, state.clipGpsFixes, state.liveGpsSpeedKmh),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Live BLE GATT + inbound frame monitor shown below the camera preview before
 * and during recording. Tapping expands the packet and GATT stage inspector.
 */
@Suppress("LongParameterList") // read-only snapshot inputs for the live diagnostic card
@Composable
internal fun TelemetryHealthCard(
    vehicleModel: VehicleModel,
    connection: ConnectionSnapshot,
    diag: LinkDiagnosticsSnapshot,
    telemetry: Telemetry,
    captureState: TripCaptureController.State,
    nowMs: Long,
    roninKeepalive: Boolean = false,
    onRoninKeepaliveChange: (Boolean) -> Unit = {},
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val health = diag.health(nowMs)
    val dotColor = healthDotColor(health, diag.lastSetupFailure != null)
    val warning = TripFormat.preRecordWarning(diag, nowMs)
    val activeModel = if (connection.model != VehicleModel.UNKNOWN) connection.model else vehicleModel
    val showRoninOptIn = activeModel == VehicleModel.RONIN_U368 && (expanded || warning != null || roninKeepalive)

    Surface(
        onClick = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = LocalTilePalette.current.neutral,
        border = BorderStroke(
            width = if (warning != null) 1.5.dp else 1.dp,
            color = if (warning != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
        ),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).background(dotColor, CircleShape))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = TripFormat.liveTelemetryHeadline(diag, nowMs),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (expanded) "Hide" else "Details",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            TripFormat.liveFamiliesLine(diag)?.let { families ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = families,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TripFormat.liveReadingsLine(telemetry)?.let { readings ->
                Spacer(Modifier.height(2.dp))
                Text(readings, style = MaterialTheme.typography.bodySmall)
            }
            warning?.let { msg ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (showRoninOptIn) {
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Ronin 5B 4A keepalive (opt-in)",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    AppSwitch(checked = roninKeepalive, onCheckedChange = onRoninKeepaliveChange)
                }
            }
            if (expanded) {
                Spacer(Modifier.height(8.dp))
                ExpandedFrameInspector(vehicleModel, connection, diag, captureState)
            }
        }
    }
}

@Composable
private fun ExpandedFrameInspector(
    vehicleModel: VehicleModel,
    connection: ConnectionSnapshot,
    diag: LinkDiagnosticsSnapshot,
    captureState: TripCaptureController.State,
) {
    val activeDriverModel = if (connection.model != VehicleModel.UNKNOWN) connection.model else vehicleModel
    Text(
        text = "Driver: ${activeDriverModel.displayName}",
        style = MaterialTheme.typography.bodySmall,
    )
    if (connection.model != VehicleModel.UNKNOWN && connection.model != vehicleModel) {
        Text(
            text = "Model mismatch: link is running ${connection.model.displayName}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    val stageDetail = diag.stageDetail?.let { " · $it" }.orEmpty()
    Text(
        text = "GATT stage: ${diag.stage.name}$stageDetail",
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        text = "Link packets: ${diag.rawInboundCount} raw · " +
            "${diag.acceptedCount} valid · ${diag.rejectedCount} ignored",
        style = MaterialTheme.typography.bodySmall,
    )
    if (captureState.phase != TripCaptureController.Phase.IDLE) {
        val clipFam = LinkDiagnosticsSnapshot.formatFamilyCounts(captureState.clipFamilies)
        Text(
            text = "Current clip: ${captureState.clipFrames} recorded · ${captureState.clipDropped} lost ($clipFam)",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Text(
        text = "Frame families: ${diag.familyBreakdownText()}",
        style = MaterialTheme.typography.bodySmall,
    )
    if (diag.unchangedStreak >= 2L) {
        Text(
            text = "Identical payload streak: x${diag.unchangedStreak}",
            style = MaterialTheme.typography.bodySmall,
            color = if (diag.unchangedStreak >= STATIC_STREAK_ALERT) {
                MaterialTheme.colorScheme.tertiary
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        )
    }
    diag.lastRejection?.let { rej ->
        val benignTraffic = diag.acceptedCount > 0L &&
            (rej.kind == FrameDropKind.NON_TELEMETRY_START || rej.kind == FrameDropKind.ALL_ZERO)
        Text(
            text = "Last ignored: ${rej.summary} [${rej.headHex}]",
            style = MaterialTheme.typography.bodySmall,
            color = if (benignTraffic) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
        )
    }
}

private const val STATIC_STREAK_ALERT = 10L

@Composable
internal fun healthDotColor(health: TelemetryHealth, hasPastFailure: Boolean): Color = when (health) {
    TelemetryHealth.RECEIVING -> LocalTilePalette.current.connected
    TelemetryHealth.DISCONNECTED ->
        if (hasPastFailure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline
    else -> MaterialTheme.colorScheme.error
}
