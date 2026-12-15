package dev.tvsopen.ui.trip

import android.net.Uri
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tvsopen.trip.CaptureState
import dev.tvsopen.trip.ExportMode
import dev.tvsopen.trip.HudCanvasRenderer
import dev.tvsopen.trip.HudFrame
import dev.tvsopen.trip.HudWidget
import dev.tvsopen.trip.SyncReport
import dev.tvsopen.trip.TripExporter
import dev.tvsopen.trip.TripReviewController
import dev.tvsopen.trip.VideoViewport
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private enum class DragKind { MOVE, RESIZE }

private class ActiveDrag(val widgetId: String, val kind: DragKind)

private class StageHitInput(
    val vp: VideoViewport,
    val widgets: List<HudWidget>,
    val selected: HudWidget?,
    val handleHitRadiusPx: Float,
)

internal class WidgetEditCallbacks(
    val onUpdate: ((HudWidget) -> HudWidget) -> Unit,
    val onBringForward: () -> Unit,
    val onSendBackward: () -> Unit,
    val onDuplicate: () -> Unit,
    val onRemove: () -> Unit,
)

private enum class PendingDocAction { ORIGINAL, WITH_HUD, RETRY }

/**
 * Review, HUD editor, sync adjustment, and MP4 export screen for a saved trip.
 */
@Composable
fun TripReviewScreen(tripId: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val controller = remember(tripId) { TripReviewController(ctx, tripId) }
    val state by controller.state.collectAsStateWithLifecycle()

    DisposableEffect(controller) {
        onDispose { controller.close() }
    }
    PausePlaybackOnStop(controller)
    PollPlaybackClock(state.isPlaying, controller)
    BackHandler(onBack = onBack)

    var showPicker by rememberSaveable { mutableStateOf(false) }
    var showSync by rememberSaveable { mutableStateOf(false) }
    var showPresets by rememberSaveable { mutableStateOf(false) }
    val triggerExport = rememberExportTrigger(tripId, controller)

    Column(Modifier.fillMaxSize()) {
        ReviewHeader(state, onBack)
        ReviewMainContent(
            controller = controller,
            state = state,
            onOpenPicker = { showPicker = true },
            onOpenPresets = { showPresets = true },
            onOpenSync = { showSync = true },
            onExportOriginal = { triggerExport(PendingDocAction.ORIGINAL, ExportMode.ORIGINAL) },
            onExportHud = { triggerExport(PendingDocAction.WITH_HUD, ExportMode.WITH_HUD) },
            onRetryExport = {
                triggerExport(PendingDocAction.RETRY, state.export?.mode ?: ExportMode.WITH_HUD)
            },
        )
    }

    ReviewDialogs(
        controller = controller,
        state = state,
        showPicker = showPicker,
        showSync = showSync,
        showPresets = showPresets,
        onClosePicker = { showPicker = false },
        onCloseSync = { showSync = false },
        onClosePresets = { showPresets = false },
    )
}

@Composable
private fun rememberExportTrigger(
    tripId: String,
    controller: TripReviewController,
): (PendingDocAction, ExportMode) -> Unit {
    var pendingDoc by remember { mutableStateOf<PendingDocAction?>(null) }
    val docLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("video/mp4"),
    ) { uri: Uri? ->
        val action = pendingDoc
        pendingDoc = null
        if (uri != null && action != null) runExportAction(controller, action, uri)
    }
    return { action, mode ->
        if (TripExporter.requiresDocumentPicker()) {
            pendingDoc = action
            docLauncher.launch(TripExporter.suggestedFileName(tripId, mode))
        } else {
            runExportAction(controller, action, null)
        }
    }
}

private fun runExportAction(controller: TripReviewController, action: PendingDocAction, uri: Uri?) {
    when (action) {
        PendingDocAction.ORIGINAL -> controller.startExport(ExportMode.ORIGINAL, uri)
        PendingDocAction.WITH_HUD -> controller.startExport(ExportMode.WITH_HUD, uri)
        PendingDocAction.RETRY -> controller.retryLastExport(uri)
    }
}

@Suppress("LongParameterList") // main review content host delegating actions
@Composable
private fun ReviewMainContent(
    controller: TripReviewController,
    state: TripReviewController.State,
    onOpenPicker: () -> Unit,
    onOpenPresets: () -> Unit,
    onOpenSync: () -> Unit,
    onExportOriginal: () -> Unit,
    onExportHud: () -> Unit,
    onRetryExport: () -> Unit,
) {
    when {
        state.loading -> Text("Loading trip…", Modifier.padding(16.dp))
        !state.playable -> Text(
            state.error ?: "This clip cannot be played.",
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(16.dp),
        )
        else -> ReviewBody(
            controller = controller,
            state = state,
            onOpenPicker = onOpenPicker,
            onOpenPresets = onOpenPresets,
            onOpenSync = onOpenSync,
            onExportOriginal = onExportOriginal,
            onExportHud = onExportHud,
            onRetryExport = onRetryExport,
        )
    }
}

@Suppress("LongParameterList") // dialog visibility flags and dismiss handlers
@Composable
private fun ReviewDialogs(
    controller: TripReviewController,
    state: TripReviewController.State,
    showPicker: Boolean,
    showSync: Boolean,
    showPresets: Boolean,
    onClosePicker: () -> Unit,
    onCloseSync: () -> Unit,
    onClosePresets: () -> Unit,
) {
    val catalog = state.catalog
    if (showPicker && catalog != null) {
        AddElementDialog(
            catalog = catalog,
            timeline = state.timeline,
            onPick = controller::addElement,
            onDismiss = onClosePicker,
        )
    }
    if (showSync) {
        SyncAdjustmentDialog(
            hudDelayMs = state.layout.hudDelayMs,
            report = state.manifest?.anchors?.let(SyncReport::from),
            onSetDelayMs = controller::setSyncDelayMs,
            onAdjustMs = controller::adjustSyncDelayMs,
            onReset = controller::resetSyncDelay,
            onDismiss = onCloseSync,
        )
    }
    if (showPresets) {
        PresetsDialog(
            presets = state.presets,
            activePresetId = state.layout.presetId,
            onApply = controller::applyPreset,
            onSaveNew = controller::saveCurrentAsPreset,
            onDelete = controller::deletePreset,
            onDismiss = onClosePresets,
        )
    }
}

@Composable
private fun ReviewHeader(state: TripReviewController.State, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }
        Column(Modifier.weight(1f)) {
            Text("Review trip", style = MaterialTheme.typography.titleLarge)
            val interrupted = state.manifest?.state == CaptureState.INTERRUPTED || state.journal?.complete == false
            if (interrupted) {
                Text(
                    "Recovered interrupted capture",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
            if (!state.loading) {
                TripFormat.reviewTelemetryIssue(state.manifest, state.journal)?.let { issue ->
                    Text(
                        text = issue,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Suppress("LongParameterList") // callbacks from ReviewBody to the dialog/export hosts
@Composable
private fun ReviewBody(
    controller: TripReviewController,
    state: TripReviewController.State,
    onOpenPicker: () -> Unit,
    onOpenPresets: () -> Unit,
    onOpenSync: () -> Unit,
    onExportOriginal: () -> Unit,
    onExportHud: () -> Unit,
    onRetryExport: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        VideoEditorStage(
            controller = controller,
            state = state,
            modifier = Modifier
                .fillMaxWidth()
                .height(STAGE_HEIGHT_DP.dp),
        )
        ScrubberBar(
            isPlaying = state.isPlaying,
            positionUs = state.positionUs,
            durationUs = state.durationUs,
            onTogglePlay = controller::togglePlay,
            onSeekUs = controller::seekToUs,
        )
        ReviewActionRow(
            hasCatalog = state.catalog != null,
            hudDelayMs = state.layout.hudDelayMs,
            exporting = state.exporting,
            onOpenPicker = onOpenPicker,
            onOpenPresets = onOpenPresets,
            onOpenSync = onOpenSync,
            onExportOriginal = onExportOriginal,
            onExportHud = onExportHud,
        )
        state.export?.let { job ->
            ExportStatusBanner(
                export = job,
                onCancel = controller::cancelExport,
                onRetry = onRetryExport,
            )
        }
        val selected = state.selectedWidget
        if (selected != null) {
            SelectedElementPanel(
                widget = selected,
                signal = state.catalog?.signal(selected.signalId),
                callbacks = WidgetEditCallbacks(
                    onUpdate = { transform -> controller.updateWidget(selected.id, transform) },
                    onBringForward = controller::bringSelectedForward,
                    onSendBackward = controller::sendSelectedBackward,
                    onDuplicate = controller::duplicateSelected,
                    onRemove = controller::removeSelected,
                ),
            )
        } else {
            Text(
                "Tap a HUD element on the video to drag, resize, rotate, or layer it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun VideoEditorStage(
    controller: TripReviewController,
    state: TripReviewController.State,
    modifier: Modifier,
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val renderer = remember { HudCanvasRenderer() }
    val textureView = remember(ctx) { TextureView(ctx) }
    var stageSize by remember { mutableStateOf(IntSize.Zero) }

    val viewport = remember(stageSize, state.orientedWidth, state.orientedHeight) {
        VideoViewport.fit(
            containerWidth = stageSize.width.toFloat(),
            containerHeight = stageSize.height.toFloat(),
            videoWidth = state.orientedWidth,
            videoHeight = state.orientedHeight,
        )
    }

    DisposableEffect(controller, textureView) {
        controller.attachTextureView(textureView)
        onDispose { controller.detachTextureView(textureView) }
    }

    val handleHitPx = with(density) { HANDLE_TOUCH_RADIUS_DP.dp.toPx() }
    val selectionColor = MaterialTheme.colorScheme.primary
    val handleFill = MaterialTheme.colorScheme.onPrimary

    Box(
        modifier
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
            .onSizeChanged { stageSize = it }
            .hudStageGestures(
                viewport = viewport,
                widgets = state.layout.widgets,
                selectedWidget = state.selectedWidget,
                handleHitRadiusPx = handleHitPx,
                onSelect = controller::selectWidget,
                onUpdateWidget = controller::updateWidget,
            ),
    ) {
        if (viewport.width > 0f && viewport.height > 0f) {
            val vpW = with(density) { viewport.width.toDp() }
            val vpH = with(density) { viewport.height.toDp() }
            AndroidView(
                factory = { textureView },
                modifier = Modifier
                    .offset { IntOffset(viewport.left.roundToInt(), viewport.top.roundToInt()) }
                    .size(vpW, vpH),
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            renderer.renderInViewport(
                canvas = drawContext.canvas.nativeCanvas,
                viewport = viewport,
                frame = HudFrame(
                    catalog = state.catalog,
                    layout = state.layout,
                    timeline = state.timeline,
                    journalTimeUs = state.currentJournalUs,
                ),
            )
            state.selectedWidget?.let { selected ->
                drawSelectionOverlay(viewport, selected, selectionColor, handleFill)
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSelectionOverlay(
    viewport: VideoViewport,
    widget: HudWidget,
    strokeColor: Color,
    handleFill: Color,
) {
    if (viewport.width <= 0f || viewport.height <= 0f) return
    val cx = viewport.toPixelX(widget.centerX)
    val cy = viewport.toPixelY(widget.centerY)
    val w = widget.width * viewport.width
    val h = widget.height * viewport.height
    withTransform({
        translate(cx, cy)
        rotate(widget.rotationDegrees, Offset.Zero)
    }) {
        drawRect(
            color = strokeColor,
            topLeft = Offset(-w / 2f, -h / 2f),
            size = Size(w, h),
            style = Stroke(width = SELECTION_STROKE_PX),
        )
    }
    val handle = viewport.resizeHandlePx(widget)
    val center = Offset(handle.first, handle.second)
    drawCircle(color = strokeColor, radius = HANDLE_OUTER_PX, center = center)
    drawCircle(color = handleFill, radius = HANDLE_INNER_PX, center = center)
}

@Suppress("LongParameterList") // gesture modifier binding viewport state and callbacks
@Composable
private fun Modifier.hudStageGestures(
    viewport: VideoViewport,
    widgets: List<HudWidget>,
    selectedWidget: HudWidget?,
    handleHitRadiusPx: Float,
    onSelect: (String?) -> Unit,
    onUpdateWidget: (String, (HudWidget) -> HudWidget) -> Unit,
): Modifier {
    val currentViewport by rememberUpdatedState(viewport)
    val currentWidgets by rememberUpdatedState(widgets)
    val currentSelected by rememberUpdatedState(selectedWidget)

    return this
        .pointerInput(Unit) {
            detectTapGestures { pos ->
                val vp = currentViewport
                if (vp.contains(pos.x, pos.y)) {
                    onSelect(vp.hitTest(currentWidgets, pos.x, pos.y)?.id)
                }
            }
        }
        .pointerInput(Unit) {
            var activeDrag: ActiveDrag? = null
            var pointerPos = Offset.Zero
            detectDragGestures(
                onDragStart = { start ->
                    pointerPos = start
                    activeDrag = resolveDragTarget(
                        input = StageHitInput(currentViewport, currentWidgets, currentSelected, handleHitRadiusPx),
                        start = start,
                        onSelect = onSelect,
                    )
                },
                onDrag = { change, dragAmount ->
                    pointerPos += dragAmount
                    val drag = activeDrag
                    val vp = currentViewport
                    if (drag != null && vp.width > 0f && vp.height > 0f) {
                        change.consume()
                        applyStageDrag(drag, vp, pointerPos, dragAmount, onUpdateWidget)
                    }
                },
                onDragEnd = { activeDrag = null },
                onDragCancel = { activeDrag = null },
            )
        }
}

private fun resolveDragTarget(
    input: StageHitInput,
    start: Offset,
    onSelect: (String?) -> Unit,
): ActiveDrag? {
    val selected = input.selected
    if (selected != null) {
        val handle = input.vp.resizeHandlePx(selected)
        val dist = hypot(start.x - handle.first, start.y - handle.second)
        if (dist <= input.handleHitRadiusPx) {
            return ActiveDrag(selected.id, DragKind.RESIZE)
        }
    }
    val hit = input.vp.hitTest(input.widgets, start.x, start.y)
    return if (hit != null) {
        onSelect(hit.id)
        ActiveDrag(hit.id, DragKind.MOVE)
    } else {
        null
    }
}

private fun applyStageDrag(
    drag: ActiveDrag,
    vp: VideoViewport,
    pointerPos: Offset,
    dragAmount: Offset,
    onUpdateWidget: (String, (HudWidget) -> HudWidget) -> Unit,
) {
    when (drag.kind) {
        DragKind.MOVE -> {
            val dx = dragAmount.x / vp.width
            val dy = dragAmount.y / vp.height
            onUpdateWidget(drag.widgetId) { w ->
                w.copy(centerX = w.centerX + dx, centerY = w.centerY + dy)
            }
        }
        DragKind.RESIZE -> {
            onUpdateWidget(drag.widgetId) { w ->
                val local = vp.toWidgetLocalPx(w, pointerPos.x, pointerPos.y)
                w.copy(
                    width = (abs(local.first) * 2f) / vp.width,
                    height = (abs(local.second) * 2f) / vp.height,
                )
            }
        }
    }
}

@Composable
private fun ScrubberBar(
    isPlaying: Boolean,
    positionUs: Long,
    durationUs: Long,
    onTogglePlay: () -> Unit,
    onSeekUs: (Long) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onTogglePlay) {
            Icon(
                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Pause" else "Play",
            )
        }
        val safeDuration = durationUs.coerceAtLeast(1L)
        Slider(
            value = (positionUs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f),
            onValueChange = { fraction -> onSeekUs((fraction * safeDuration).roundToLong()) },
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "${TripFormat.durationUs(positionUs)} / ${TripFormat.durationUs(durationUs)}",
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Suppress("LongParameterList") // toolbar actions for Review
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewActionRow(
    hasCatalog: Boolean,
    hudDelayMs: Long,
    exporting: Boolean,
    onOpenPicker: () -> Unit,
    onOpenPresets: () -> Unit,
    onOpenSync: () -> Unit,
    onExportOriginal: () -> Unit,
    onExportHud: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(onClick = onOpenPicker, enabled = hasCatalog) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text("Add element")
        }
        OutlinedButton(onClick = onOpenPresets) {
            Icon(Icons.Filled.Layers, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text("Presets")
        }
        OutlinedButton(onClick = onOpenSync) {
            Icon(Icons.Filled.Tune, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            val delayTag = if (hudDelayMs == 0L) "Sync" else "Sync (${hudDelayMs}ms)"
            Text(delayTag)
        }
        OutlinedButton(onClick = onExportOriginal, enabled = !exporting) {
            Icon(Icons.Filled.FileDownload, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text("Export original")
        }
        Button(onClick = onExportHud, enabled = !exporting) {
            Icon(Icons.Filled.FileDownload, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text("Export with HUD")
        }
    }
}

@Composable
private fun PausePlaybackOnStop(controller: TripReviewController) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) controller.pause()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun PollPlaybackClock(isPlaying: Boolean, controller: TripReviewController) {
    LaunchedEffect(isPlaying, controller) {
        while (isPlaying) {
            withFrameNanos { controller.syncPlayerClock() }
        }
    }
}

private const val STAGE_HEIGHT_DP = 300
private const val HANDLE_TOUCH_RADIUS_DP = 24
private const val SELECTION_STROKE_PX = 4f
private const val HANDLE_OUTER_PX = 14f
private const val HANDLE_INNER_PX = 7f
