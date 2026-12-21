package dev.tvsopen.ui.trip

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.LinkDiagnosticsSnapshot
import dev.tvsopen.session.Session
import dev.tvsopen.session.Telemetry
import dev.tvsopen.transport.ConnectionState
import dev.tvsopen.trip.SupportedVideoCapabilities
import dev.tvsopen.trip.SyncReport
import dev.tvsopen.trip.TripCaptureController
import dev.tvsopen.trip.TripCaptureController.Phase
import dev.tvsopen.trip.TripCaptureMode
import dev.tvsopen.trip.TripEntry
import dev.tvsopen.trip.TripFrameRate
import dev.tvsopen.trip.TripVideoQuality
import dev.tvsopen.trip.TripVideoSettings
import dev.tvsopen.ui.theme.AppSwitch
import dev.tvsopen.ui.theme.LocalTilePalette
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class TripPage { CAPTURE, RECORDINGS }

private const val BLACKOUT_HINT_MS = 3_000L
private const val MIN_SCREEN_BRIGHTNESS = 0.01f
private const val FLOATING_SURFACE_ALPHA = 0.88f

/**
 * Trip Record: a full-screen takeover from Home with camera capture, quality
 * and frame-rate selection, background recording, an in-app OLED screen-off
 * battery saver, saved recordings, and post-ride Review with HUD export.
 */
@Composable
fun TripRecordScreen(vehicleModel: VehicleModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val controller = remember(ctx) { TripCaptureController.get(ctx) }
    val state by controller.state.collectAsStateWithLifecycle()
    val videoSettings by controller.videoSettings.collectAsStateWithLifecycle()
    val captureMode by controller.captureMode.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(TripPage.CAPTURE) }
    var screenOff by rememberSaveable { mutableStateOf(false) }
    var reviewTripId by rememberSaveable { mutableStateOf<String?>(null) }
    var autoOpenedId by rememberSaveable { mutableStateOf(state.last?.tripId) }

    LaunchedEffect(state.phase) {
        if (state.phase != Phase.RECORDING) {
            screenOff = false
        }
    }

    LaunchedEffect(state.last) {
        val finished = state.last
        if (finished != null && finished.tripId != autoOpenedId) {
            autoOpenedId = finished.tripId
            if (finished.playable) {
                reviewTripId = finished.tripId
            }
        }
    }

    val activeReviewId = reviewTripId
    if (activeReviewId != null) {
        TripReviewScreen(tripId = activeReviewId, onBack = { reviewTripId = null })
        return
    }

    val busy = state.phase != Phase.IDLE
    HoldOrientationAndScreen(busy)

    if (screenOff && state.phase == Phase.RECORDING) {
        val summaryText = if (state.mode == TripCaptureMode.LOG_ONLY) "Trip log" else videoSettings.summaryLabel
        BlackoutSaverOverlay(
            recordedNanos = state.recordedNanos,
            qualitySummary = summaryText,
            onWake = { screenOff = false },
        )
        return
    }

    // Leaving Trip Record while a clip is recording keeps it running in the background.
    BackHandler(onBack = onClose)

    when (page) {
        TripPage.CAPTURE -> CapturePane(
            controller = controller,
            state = state,
            captureMode = captureMode,
            videoSettings = videoSettings,
            vehicleModel = vehicleModel,
            onBack = onClose,
            onOpenRecordings = { page = TripPage.RECORDINGS },
            onScreenOff = { screenOff = true },
            onOpenReview = { reviewTripId = it },
            modifier = Modifier.fillMaxSize(),
        )
        TripPage.RECORDINGS -> Column(Modifier.fillMaxSize()) {
            TripTopBar(page = page, onBack = onClose, onSelectPage = { page = it })
            RecordingsPane(
                controller = controller,
                state = state,
                onOpenReview = { reviewTripId = it },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun TripTopBar(
    page: TripPage,
    onBack: () -> Unit,
    onSelectPage: (TripPage) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }
        Text("Trip record", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        FilterChip(
            selected = page == TripPage.CAPTURE,
            onClick = { onSelectPage(TripPage.CAPTURE) },
            label = { Text("Record") },
        )
        Spacer(Modifier.width(8.dp))
        FilterChip(
            selected = page == TripPage.RECORDINGS,
            onClick = { onSelectPage(TripPage.RECORDINGS) },
            label = { Text("Recordings") },
        )
        Spacer(Modifier.width(12.dp))
    }
}

@Suppress("LongParameterList") // capture screen container binding controller flows and navigation callbacks
@Composable
private fun CapturePane(
    controller: TripCaptureController,
    state: TripCaptureController.State,
    captureMode: TripCaptureMode,
    videoSettings: TripVideoSettings,
    vehicleModel: VehicleModel,
    onBack: () -> Unit,
    onOpenRecordings: () -> Unit,
    onScreenOff: () -> Unit,
    onOpenReview: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val capabilities by controller.capabilities.collectAsStateWithLifecycle()
    var cameraGranted by remember { mutableStateOf(ctx.granted(Manifest.permission.CAMERA)) }
    var cameraAsked by rememberSaveable { mutableStateOf(false) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cameraGranted = it
        cameraAsked = true
    }
    LaunchedEffect(captureMode) {
        if (captureMode == TripCaptureMode.RECORD_VIDEO && !cameraGranted && !cameraAsked) {
            cameraLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var micOn by rememberSaveable { mutableStateOf(false) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { micOn = it }
    var gpsOn by rememberSaveable {
        mutableStateOf(
            ctx.granted(Manifest.permission.ACCESS_FINE_LOCATION) ||
                ctx.granted(Manifest.permission.ACCESS_COARSE_LOCATION),
        )
    }
    val gpsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { gpsOn = it }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }

    val connection by Session.connection.collectAsStateWithLifecycle()
    val telemetry by Session.telemetry.collectAsStateWithLifecycle()
    val diag by Session.linkDiagnostics.collectAsStateWithLifecycle()
    val roninKeepalive by controller.roninKeepaliveFlow.collectAsStateWithLifecycle()
    val nowMs = rememberWallClockMs(diag.lastRawAtMs)
    val connected = connection.state == ConnectionState.CONNECTED
    val busy = state.phase != Phase.IDLE
    val previewView = remember(ctx) {
        PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }

    val activeMode = if (busy) state.mode else captureMode
    val displayRotation = previewView.display?.rotation ?: Surface.ROTATION_0

    Box(modifier.fillMaxSize()) {
        if (activeMode == TripCaptureMode.LOG_ONLY) {
            TripLogBackdrop(
                state = state,
                telemetry = telemetry,
                gpsEnabled = gpsOn,
            )
        } else {
            CameraBackdrop(
                controller = controller,
                previewView = previewView,
                cameraGranted = cameraGranted,
                cameraAsked = cameraAsked,
                onAskCamera = { cameraLauncher.launch(Manifest.permission.CAMERA) },
            )
        }
        CaptureTopBar(
            state = state,
            diag = diag,
            telemetry = telemetry,
            nowMs = nowMs,
            onBack = onBack,
            onOpenRecordings = onOpenRecordings,
            onOpenSettings = { settingsOpen = true },
            modifier = Modifier.align(Alignment.TopCenter),
        )
        CaptureBottomControls(
            state = state,
            mode = activeMode,
            cameraGranted = cameraGranted,
            onSelectMode = controller::setCaptureMode,
            onAskCamera = { cameraLauncher.launch(Manifest.permission.CAMERA) },
            onSnapMidLogPhoto = { controller.snapMidLogPhoto(displayRotation) },
            onToggleMidLogClip = { controller.toggleMidLogClip(micOn, displayRotation) },
            onScreenOff = onScreenOff,
            onOpenReview = onOpenReview,
            onToggleRecord = {
                if (busy) {
                    controller.stop()
                } else {
                    controller.start(
                        model = vehicleModel,
                        audio = micOn,
                        vehicleConnected = connected,
                        rotation = displayRotation,
                        gps = gpsOn,
                    )
                }
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        CaptureSettingsSheet(
            open = settingsOpen,
            busy = busy,
            ctx = ctx,
            controller = controller,
            state = state,
            videoSettings = videoSettings,
            capabilities = capabilities,
            vehicleModel = vehicleModel,
            connection = connection,
            diag = diag,
            telemetry = telemetry,
            nowMs = nowMs,
            roninKeepalive = roninKeepalive,
            micOn = micOn,
            gpsOn = gpsOn,
            onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            onSetMic = { micOn = it },
            onRequestGps = { gpsLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION) },
            onSetGps = { gpsOn = it },
            onDismiss = { settingsOpen = false },
        )
    }
}

@Suppress("LongParameterList") // settings drawer container forwarding capture preferences and health state
@Composable
private fun CaptureSettingsSheet(
    open: Boolean,
    busy: Boolean,
    ctx: Context,
    controller: TripCaptureController,
    state: TripCaptureController.State,
    videoSettings: TripVideoSettings,
    capabilities: SupportedVideoCapabilities,
    vehicleModel: VehicleModel,
    connection: dev.tvsopen.session.ConnectionSnapshot,
    diag: LinkDiagnosticsSnapshot,
    telemetry: Telemetry,
    nowMs: Long,
    roninKeepalive: Boolean,
    micOn: Boolean,
    gpsOn: Boolean,
    onRequestMic: () -> Unit,
    onSetMic: (Boolean) -> Unit,
    onRequestGps: () -> Unit,
    onSetGps: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    CaptureSettingsDrawer(open = open, onDismiss = onDismiss) {
        VideoSettingsSection(
            settings = videoSettings,
            capabilities = capabilities,
            onSelectQuality = controller::setQuality,
            onSelectFrameRate = controller::setFrameRate,
            onSelectLens = controller::setLens,
            enabled = !busy,
        )
        MicrophoneRow(on = micOn, enabled = !busy) { want ->
            if (want && !ctx.granted(Manifest.permission.RECORD_AUDIO)) onRequestMic() else onSetMic(want)
        }
        GpsTelemetryRow(on = gpsOn, enabled = !busy, state = state) { want ->
            val hasLoc = ctx.granted(Manifest.permission.ACCESS_FINE_LOCATION) ||
                ctx.granted(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (want && !hasLoc) onRequestGps() else onSetGps(want)
        }
        if (busy) {
            Text(
                "Continues recording if you switch to Maps, leave this screen, or turn screen off.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TelemetryHealthCard(
            vehicleModel = vehicleModel,
            connection = connection,
            diag = diag,
            telemetry = telemetry,
            captureState = state,
            nowMs = nowMs,
            roninKeepalive = roninKeepalive,
            onRoninKeepaliveChange = controller::setRoninKeepalive,
        )
    }
}

@Composable
private fun CameraBackdrop(
    controller: TripCaptureController,
    previewView: PreviewView,
    cameraGranted: Boolean,
    cameraAsked: Boolean,
    onAskCamera: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (cameraGranted) {
            CameraPreview(controller, previewView)
        } else {
            CameraPermissionPrompt(onAsk = onAskCamera, showSettings = cameraAsked)
        }
    }
}

@Composable
internal fun CaptureTopBar(
    state: TripCaptureController.State,
    diag: LinkDiagnosticsSnapshot,
    telemetry: Telemetry,
    nowMs: Long,
    onBack: () -> Unit,
    onOpenRecordings: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val busy = state.phase != Phase.IDLE
    val translucentSurface = MaterialTheme.colorScheme.surface.copy(alpha = FLOATING_SURFACE_ALPHA)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = if (busy) Alignment.Top else Alignment.CenterVertically,
    ) {
        Surface(
            onClick = onBack,
            modifier = Modifier.size(40.dp),
            shape = CircleShape,
            color = translucentSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        }
        Box(Modifier.weight(1f)) {
            if (busy) {
                LiveRecordingOverlay(
                    state = state,
                    diag = diag,
                    telemetry = telemetry,
                    nowMs = nowMs,
                )
            } else {
                TelemetryStatusPill(
                    diag = diag,
                    nowMs = nowMs,
                    onClick = onOpenSettings,
                )
            }
        }
        Surface(
            onClick = onOpenRecordings,
            modifier = Modifier.height(40.dp),
            shape = RoundedCornerShape(20.dp),
            color = translucentSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Box(
                Modifier.padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text("Recordings", style = MaterialTheme.typography.labelMedium)
            }
        }
        Surface(
            onClick = onOpenSettings,
            modifier = Modifier
                .size(40.dp)
                .testTag(CAPTURE_SETTINGS_BUTTON_TAG),
            shape = CircleShape,
            color = translucentSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.Tune, contentDescription = "Capture settings")
            }
        }
    }
}

@Composable
private fun TelemetryStatusPill(
    diag: LinkDiagnosticsSnapshot,
    nowMs: Long,
    onClick: () -> Unit,
) {
    val health = diag.health(nowMs)
    val warning = TripFormat.preRecordWarning(diag, nowMs)
    val dotColor = healthDotColor(health, diag.lastSetupFailure != null)
    val borderColor = if (warning != null) {
        MaterialTheme.colorScheme.error
    } else {
        MaterialTheme.colorScheme.outline
    }
    Surface(
        onClick = onClick,
        modifier = Modifier.height(40.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = FLOATING_SURFACE_ALPHA),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(8.dp).background(dotColor, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text(
                text = TripFormat.liveTelemetryHeadline(diag, nowMs),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Suppress("LongParameterList") // bottom capture HUD hosting mode chips, mid-log actions, and start/stop button
@Composable
private fun CaptureBottomControls(
    state: TripCaptureController.State,
    mode: TripCaptureMode,
    cameraGranted: Boolean,
    onSelectMode: (TripCaptureMode) -> Unit,
    onAskCamera: () -> Unit,
    onSnapMidLogPhoto: () -> Unit,
    onToggleMidLogClip: () -> Unit,
    onScreenOff: () -> Unit,
    onOpenReview: (String) -> Unit,
    onToggleRecord: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val busy = state.phase != Phase.IDLE
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!busy) {
            CaptureModeSelectorRow(
                mode = mode,
                enabled = true,
                onSelectMode = onSelectMode,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
        state.error?.let { err ->
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = FLOATING_SURFACE_ALPHA),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
            ) {
                Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    ErrorText(err)
                }
            }
        }
        state.last?.takeIf { !busy }?.let { lastResult ->
            LastTrip(lastResult, onReview = { onOpenReview(lastResult.tripId) })
        }
        if (state.phase == Phase.RECORDING && mode == TripCaptureMode.LOG_ONLY) {
            MidLogMediaActionRow(
                clipRecording = state.midLogClipRecording,
                cameraGranted = cameraGranted,
                onAskCamera = onAskCamera,
                onSnapPhoto = onSnapMidLogPhoto,
                onToggleShortClip = onToggleMidLogClip,
            )
        }
        CaptureActionRow(
            phase = state.phase,
            mode = mode,
            cameraGranted = cameraGranted,
            onScreenOff = onScreenOff,
            onToggleRecord = onToggleRecord,
        )
    }
}

internal const val CAPTURE_LENS_CHIP_PREFIX = "capture_lens_"

@Suppress("LongParameterList") // stateless camera capture options section for lens, quality, and frame rate
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VideoSettingsSection(
    settings: TripVideoSettings,
    capabilities: SupportedVideoCapabilities,
    onSelectQuality: (TripVideoQuality) -> Unit,
    onSelectFrameRate: (TripFrameRate) -> Unit,
    onSelectLens: (String) -> Unit = {},
    enabled: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (capabilities.lenses.size > 1) {
            val activeLensId = capabilities.activeLens(settings.lensId)?.id
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Lens",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    capabilities.lenses.forEach { lens ->
                        FilterChip(
                            selected = lens.id == activeLensId,
                            onClick = { onSelectLens(lens.id) },
                            enabled = enabled,
                            label = { Text(lens.label) },
                            modifier = Modifier.testTag("$CAPTURE_LENS_CHIP_PREFIX${lens.id}"),
                        )
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Quality",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TripVideoQuality.entries.forEach { quality ->
                    FilterChip(
                        selected = settings.quality == quality,
                        onClick = { onSelectQuality(quality) },
                        enabled = enabled && quality in capabilities.qualities,
                        label = { Text(quality.shortLabel) },
                    )
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "Rate",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TripFrameRate.entries.forEach { rate ->
                    FilterChip(
                        selected = settings.frameRate == rate,
                        onClick = { onSelectFrameRate(rate) },
                        enabled = enabled && rate in capabilities.frameRates,
                        label = { Text(rate.label) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun MicrophoneRow(on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Microphone", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        AppSwitch(checked = on, onCheckedChange = onChange.takeIf { enabled })
    }
}

@Composable
internal fun GpsTelemetryRow(
    on: Boolean,
    enabled: Boolean,
    state: TripCaptureController.State,
    onChange: (Boolean) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Phone GPS speed", style = MaterialTheme.typography.bodyLarge)
            Text(
                text = TripFormat.gpsCaptureSubtitle(on, state.clipGpsFixes, state.liveGpsSpeedKmh),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        AppSwitch(checked = on, onCheckedChange = onChange.takeIf { enabled })
    }
}

@Composable
private fun CaptureActionRow(
    phase: Phase,
    mode: TripCaptureMode,
    cameraGranted: Boolean,
    onScreenOff: () -> Unit,
    onToggleRecord: () -> Unit,
) {
    val isLogOnly = mode == TripCaptureMode.LOG_ONLY
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (phase == Phase.RECORDING) {
            OutlinedButton(
                onClick = onScreenOff,
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = FLOATING_SURFACE_ALPHA),
                ),
                modifier = Modifier.weight(1f),
            ) {
                Icon(Icons.Filled.Bedtime, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Screen off")
            }
        }
        Button(
            onClick = onToggleRecord,
            enabled = (isLogOnly || cameraGranted) && (phase == Phase.IDLE || phase == Phase.RECORDING),
            modifier = Modifier.weight(1f),
        ) {
            Text(
                when (phase) {
                    Phase.IDLE -> if (isLogOnly) "Log trip" else "Record"
                    Phase.STARTING -> "Starting…"
                    Phase.RECORDING -> if (isLogOnly) "Stop log" else "Stop"
                    Phase.FINALIZING -> "Saving…"
                },
            )
        }
    }
}

/**
 * Full-screen true-black OLED battery saver while recording in the foreground.
 *
 * Detaches the camera preview surface (via [CapturePane] leaving composition),
 * lowers backlight to the minimum override, hides system bars, and turns all
 * pixels off after a brief dim wake instruction. Single-tap peeks elapsed time;
 * double-tap or Back wakes the full capture UI without interrupting recording.
 */
@Composable
private fun BlackoutSaverOverlay(
    recordedNanos: Long,
    qualitySummary: String,
    onWake: () -> Unit,
) {
    val palette = LocalTilePalette.current
    var hintTrigger by remember { mutableIntStateOf(0) }
    var showHint by remember { mutableStateOf(true) }

    BackHandler(onBack = onWake)
    BlackoutWindowEffect()

    LaunchedEffect(hintTrigger) {
        showHint = true
        delay(BLACKOUT_HINT_MS)
        showHint = false
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(palette.blackout)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { hintTrigger++ },
                    onDoubleTap = { onWake() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (showHint) {
            Column(
                Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    TripFormat.blackoutStatus(recordedNanos, qualitySummary),
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.onBlackout,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Screen off · Double-tap or press Back to wake",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.onBlackout,
                )
            }
        }
    }
}

@Composable
private fun BlackoutWindowEffect() {
    val view = LocalView.current
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity, view) {
        val window = activity?.window
        val prevBrightness = window?.attributes?.screenBrightness
        val insets = window?.let { WindowCompat.getInsetsController(it, view) }
        if (window != null) {
            window.attributes = window.attributes.apply {
                screenBrightness = MIN_SCREEN_BRIGHTNESS
            }
        }
        if (insets != null) {
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (window != null && prevBrightness != null) {
                window.attributes = window.attributes.apply {
                    screenBrightness = prevBrightness
                }
            }
            insets?.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}

@Composable
private fun CameraPreview(controller: TripCaptureController, view: PreviewView) {
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
    LifecycleStartEffect(controller, view) {
        controller.attachPreview(view.surfaceProvider)
        onStopOrDispose { controller.detachPreview() }
    }
}

@Composable
private fun CameraPermissionPrompt(onAsk: () -> Unit, showSettings: Boolean) {
    val ctx = LocalContext.current
    Column(
        Modifier.padding(horizontal = 24.dp, vertical = 72.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "Trip record needs the camera to film the ride. The clip stays on this phone.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onAsk) { Text("Allow camera") }
        if (showSettings) {
            TextButton(onClick = { ctx.openAppSettings() }) { Text("Open settings") }
        }
    }
}

@Composable
private fun LastTrip(result: TripCaptureController.Result, onReview: () -> Unit) {
    TripCard(onClick = onReview.takeIf { result.playable }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Saved · ${TripFormat.state(result.state)} · ${result.framesRecorded} telemetry frames" +
                        if (result.framesDropped > 0) " (${result.framesDropped} lost)" else "",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text("Sync: ${TripFormat.sync(result.report)}", style = MaterialTheme.typography.bodySmall)
                TripFormat.savedTelemetryIssue(result.framesRecorded, result.telemetryDiagnostic)?.let {
                    ErrorText(it)
                }
                result.error?.let { ErrorText(it) }
            }
            if (result.playable) {
                TextButton(onClick = onReview) { Text("Review") }
            }
        }
    }
}

@Composable
private fun RecordingsPane(
    controller: TripCaptureController,
    state: TripCaptureController.State,
    onOpenReview: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var refresh by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf<List<TripEntry>?>(null) }
    LaunchedEffect(refresh, state.last) { entries = controller.list() }
    var pendingDelete by remember { mutableStateOf<TripEntry?>(null) }
    val scope = rememberCoroutineScope()

    LazyColumn(
        modifier.padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val list = entries
        when {
            list == null -> item { Text("Loading…", style = MaterialTheme.typography.bodyMedium) }
            list.isEmpty() -> item {
                Text(
                    "No recordings yet. Record a trip from the Record tab.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            else -> items(list, key = { it.files.id }) { entry ->
                val reviewable = (entry.manifest.video != null || entry.manifest.mode == TripCaptureMode.LOG_ONLY) &&
                    entry.files.id != state.tripId
                RecordingRow(
                    entry = entry,
                    deletable = entry.files.id != state.tripId,
                    onReview = if (reviewable) ({ onOpenReview(entry.files.id) }) else null,
                    onDelete = { pendingDelete = entry },
                )
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }

    pendingDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete recording?") },
            text = { Text("This removes the clip, its telemetry and its layout from this phone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        scope.launch {
                            controller.delete(entry.files.id)
                            refresh++
                        }
                    },
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun RecordingRow(
    entry: TripEntry,
    deletable: Boolean,
    onReview: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val m = entry.manifest
    val created = remember(m.createdWallMs) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(m.createdWallMs))
    }
    TripCard(onClick = onReview) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(created, style = MaterialTheme.typography.titleSmall)
                Text(
                    TripFormat.recordingMeta(m, entry.sizeBytes),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (m.anchors.videoZeroMonoNs != null) {
                    Text(
                        "Sync: ${TripFormat.sync(SyncReport.from(m.anchors))}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TripFormat.savedTelemetryIssue(m.telemetryFrames, m.telemetryDiagnostic)?.let {
                    ErrorText(it)
                }
                m.error?.let { ErrorText(it) }
            }
            if (onReview != null) {
                TextButton(onClick = onReview) { Text("Review") }
            }
            IconButton(onClick = onDelete, enabled = deletable) {
                Icon(Icons.Filled.Delete, contentDescription = "Delete recording")
            }
        }
    }
}

@Composable
private fun ErrorText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun TripCard(onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = LocalTilePalette.current.neutral,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Column(Modifier.padding(14.dp)) { content() }
        }
    } else {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = LocalTilePalette.current.neutral,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Column(Modifier.padding(14.dp)) { content() }
        }
    }
}

/**
 * While a clip records: keep the screen awake (even during OLED blackout so
 * strict OEM lock-screen policies never kill the camera) and hold the
 * orientation chosen before Record until the clip finalizes.
 */
@Composable
private fun HoldOrientationAndScreen(hold: Boolean) {
    val view = LocalView.current
    val activity = LocalContext.current.findActivity()
    DisposableEffect(hold, view, activity) {
        val prevKeepOn = view.keepScreenOn
        val prevOrientation = activity?.requestedOrientation
        if (hold) {
            view.keepScreenOn = true
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
        }
        onDispose {
            if (hold) {
                view.keepScreenOn = prevKeepOn
                if (prevOrientation != null) {
                    activity.requestedOrientation = prevOrientation
                }
            }
        }
    }
}

@Composable
private fun rememberWallClockMs(triggerKey: Long): Long {
    var now by remember(triggerKey) { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(CLOCK_POLL_MS)
                now = System.currentTimeMillis()
            }
        }
    }
    return now
}

private const val CLOCK_POLL_MS = 500L

private fun Context.granted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun Context.openAppSettings() {
    runCatching {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
