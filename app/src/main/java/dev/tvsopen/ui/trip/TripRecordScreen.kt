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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.Session
import dev.tvsopen.transport.ConnectionState
import dev.tvsopen.trip.SyncReport
import dev.tvsopen.trip.TripCaptureController
import dev.tvsopen.trip.TripCaptureController.Phase
import dev.tvsopen.trip.TripEntry
import dev.tvsopen.ui.theme.AppSwitch
import dev.tvsopen.ui.theme.LocalTilePalette
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class TripPage { CAPTURE, RECORDINGS }

/**
 * Trip Record: a full-screen takeover from Home with camera capture, saved
 * recordings, and post-ride Review with HUD editing and MP4 export.
 */
@Composable
fun TripRecordScreen(vehicleModel: VehicleModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val controller = remember(ctx) { TripCaptureController.get(ctx) }
    val state by controller.state.collectAsStateWithLifecycle()
    var page by rememberSaveable { mutableStateOf(TripPage.CAPTURE) }
    var reviewTripId by rememberSaveable { mutableStateOf<String?>(null) }
    var autoOpenedId by rememberSaveable { mutableStateOf(state.last?.tripId) }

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
    val back = { if (busy) controller.stop() else onClose() }
    BackHandler(onBack = back)

    Column(Modifier.fillMaxSize()) {
        TripTopBar(page = page, busy = busy, onBack = back, onSelectPage = { page = it })
        when (page) {
            TripPage.CAPTURE -> CapturePane(
                controller = controller,
                state = state,
                vehicleModel = vehicleModel,
                onOpenReview = { reviewTripId = it },
                modifier = Modifier.weight(1f),
            )
            TripPage.RECORDINGS -> RecordingsPane(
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
    busy: Boolean,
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
            enabled = !busy,
        )
        Spacer(Modifier.width(8.dp))
        FilterChip(
            selected = page == TripPage.RECORDINGS,
            onClick = { onSelectPage(TripPage.RECORDINGS) },
            label = { Text("Recordings") },
            enabled = !busy,
        )
        Spacer(Modifier.width(12.dp))
    }
}

@Composable
private fun CapturePane(
    controller: TripCaptureController,
    state: TripCaptureController.State,
    vehicleModel: VehicleModel,
    onOpenReview: (String) -> Unit,
    modifier: Modifier,
) {
    val ctx = LocalContext.current
    var cameraGranted by remember { mutableStateOf(ctx.granted(Manifest.permission.CAMERA)) }
    var cameraAsked by rememberSaveable { mutableStateOf(false) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cameraGranted = it
        cameraAsked = true
    }
    LaunchedEffect(Unit) { if (!cameraGranted && !cameraAsked) cameraLauncher.launch(Manifest.permission.CAMERA) }

    var micOn by rememberSaveable { mutableStateOf(false) }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { micOn = it }

    val connection by Session.connection.collectAsStateWithLifecycle()
    val telemetry by Session.telemetry.collectAsStateWithLifecycle()
    val tick = rememberSecondTicker()
    val receiving = remember(telemetry, tick) { telemetry.isFresh() }
    val connected = connection.state == ConnectionState.CONNECTED

    val busy = state.phase != Phase.IDLE
    HoldOrientationAndScreen(busy)
    val previewView = remember(ctx) { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }

    Column(modifier.padding(horizontal = 16.dp)) {
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (cameraGranted) {
                CameraPreview(controller, previewView)
            } else {
                CameraPermissionPrompt(
                    onAsk = { cameraLauncher.launch(Manifest.permission.CAMERA) },
                    showSettings = cameraAsked,
                )
            }
            if (busy) {
                RecordingBadge(state, receiving, Modifier.align(Alignment.TopStart).padding(12.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        StatusLine(TripFormat.vehicleStatus(connected, receiving), active = receiving)
        MicrophoneRow(micOn, enabled = !busy) { want ->
            if (want && !ctx.granted(Manifest.permission.RECORD_AUDIO)) {
                micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                micOn = want
            }
        }
        state.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(8.dp))
        RecordButton(state.phase, cameraGranted) {
            if (busy) {
                controller.stop()
            } else {
                controller.start(
                    model = vehicleModel,
                    audio = micOn,
                    vehicleConnected = connected,
                    rotation = previewView.display?.rotation ?: Surface.ROTATION_0,
                )
            }
        }
        state.last?.takeIf { !busy }?.let {
            Spacer(Modifier.height(8.dp))
            LastTrip(it, onReview = { onOpenReview(it.tripId) })
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun MicrophoneRow(on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Microphone", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        AppSwitch(checked = on, onCheckedChange = onChange.takeIf { enabled })
    }
}

@Composable
private fun RecordButton(phase: Phase, cameraGranted: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = cameraGranted && (phase == Phase.IDLE || phase == Phase.RECORDING),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            when (phase) {
                Phase.IDLE -> "Record"
                Phase.STARTING -> "Starting…"
                Phase.RECORDING -> "Stop"
                Phase.FINALIZING -> "Saving…"
            },
        )
    }
}

@Composable
private fun CameraPreview(controller: TripCaptureController, view: PreviewView) {
    val owner = LocalLifecycleOwner.current
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
    DisposableEffect(owner, view) {
        controller.bind(owner, view.surfaceProvider)
        onDispose { controller.unbind() }
    }
}

@Composable
private fun CameraPermissionPrompt(onAsk: () -> Unit, showSettings: Boolean) {
    val ctx = LocalContext.current
    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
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
private fun RecordingBadge(state: TripCaptureController.State, receiving: Boolean, modifier: Modifier) {
    Surface(modifier = modifier, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(10.dp)
                    .background(MaterialTheme.colorScheme.error, CircleShape),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "${TripFormat.elapsed(state.recordedNanos)} · " +
                    if (receiving) "Receiving telemetry" else "No telemetry",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun StatusLine(text: String, active: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(8.dp)
                .background(
                    if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    CircleShape,
                ),
        )
        Spacer(Modifier.width(8.dp))
        Text("Vehicle: $text", style = MaterialTheme.typography.bodyMedium)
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
    modifier: Modifier,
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
                val reviewable = entry.manifest.video != null && entry.files.id != state.tripId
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
                    listOfNotNull(
                        TripFormat.state(m.state),
                        TripFormat.durationUs(m.video?.durationUs),
                        m.video?.let { "${it.width}×${it.height}" },
                        TripFormat.size(entry.sizeBytes),
                        "audio".takeIf { m.video?.hasAudio == true },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (m.anchors.videoZeroMonoNs != null) {
                    Text(
                        "Sync: ${TripFormat.sync(SyncReport.from(m.anchors))}",
                        style = MaterialTheme.typography.bodySmall,
                    )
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
 * While a clip records: keep the screen on and hold the orientation the rider
 * chose by rotating before Record, until the clip finalizes.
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
private fun rememberSecondTicker(): Long {
    var tick by remember { mutableLongStateOf(0L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(1_000)
                tick++
            }
        }
    }
    return tick
}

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
