package dev.tvsopen.ui.trip

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tvsopen.nav.maps.OsmTileStore
import dev.tvsopen.protocol.SignalDef
import dev.tvsopen.trip.CaptureState
import dev.tvsopen.trip.DataframeFormat
import dev.tvsopen.trip.ExportMode
import dev.tvsopen.trip.HudCanvasRenderer
import dev.tvsopen.trip.HudDesignPackStore
import dev.tvsopen.trip.HudFrame
import dev.tvsopen.trip.HudWidget
import dev.tvsopen.trip.PhoneGpsSignals
import dev.tvsopen.trip.SyncReport
import dev.tvsopen.trip.TripDataframeExporter
import dev.tvsopen.trip.TripExporter
import dev.tvsopen.trip.TripReviewController
import dev.tvsopen.trip.TripShareController
import dev.tvsopen.trip.TripShareHelper
import dev.tvsopen.trip.TripSummaryController
import dev.tvsopen.trip.VideoViewport
import dev.tvsopen.ui.theme.AppSwitch
import dev.tvsopen.ui.theme.LocalTilePalette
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

@Suppress("LongParameterList") // cohesive bundle of clip-level review and export callbacks
internal class ReviewToolActions(
    val onOpenPicker: () -> Unit,
    val onPickElement: (SignalDef) -> Unit,
    val onOpenElementsList: () -> Unit,
    val onSelectListedElement: (String) -> Unit,
    val onRemoveListedElement: (String) -> Unit,
    val onOpenPresets: () -> Unit,
    val onOpenSync: () -> Unit,
    val onToggleLostFrameWarning: (Boolean) -> Unit,
    val onStartExport: (ExportMode) -> Unit,
    val onExportDataframes: (DataframeFormat) -> Unit,
    val onCancelExport: () -> Unit,
    val onRetryExport: () -> Unit,
    val designPackActions: DesignPackActions = DesignPackActions(),
)

private enum class PendingDocAction { ORIGINAL, WITH_HUD, RETRY }

internal enum class ReviewViewMode { VIDEO_HUD, SUMMARY }
internal const val REVIEW_VIEW_MODE_SWITCH_TAG = "review_view_mode_switch"

/**
 * Full-screen Review, HUD editor, Jog-Tracker Trip Summary, sync adjustment, and
 * MP4/dataframe export screen for a saved trip.
 */
@Composable
fun TripReviewScreen(tripId: String, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val controller = remember(tripId) { TripReviewController(ctx, tripId) }
    val summaryController = remember(tripId) { TripSummaryController(ctx, tripId) }
    val shareController = remember(tripId) { TripShareController(ctx, tripId) }
    val state by controller.state.collectAsStateWithLifecycle()
    val summaryState by summaryController.state.collectAsStateWithLifecycle()
    val shareState by shareController.state.collectAsStateWithLifecycle()

    DisposableEffect(controller, summaryController, shareController) {
        onDispose {
            shareController.close()
            summaryController.close()
            controller.close()
        }
    }
    LaunchedEffect(shareState.readyToShare) {
        val prepared = shareState.readyToShare ?: return@LaunchedEffect
        shareController.consumeReadyShare()
        runCatching {
            ctx.startActivity(TripShareHelper.buildChooserIntent(ctx, prepared))
        }
    }
    LaunchedEffect(state.loading, state.files, state.timeline, state.durationUs) {
        if (!state.loading) {
            summaryController.bindLoadedTrip(state.files, state.manifest, state.timeline, state.durationUs)
        }
    }
    PausePlaybackOnStop(controller)
    PollPlaybackClock(state.isPlaying, controller)
    BackHandler(onBack = onBack)

    var showSync by rememberSaveable { mutableStateOf(false) }
    var showPresets by rememberSaveable { mutableStateOf(false) }
    var chromeVisible by rememberSaveable { mutableStateOf(true) }
    var activeDrawer by rememberSaveable { mutableStateOf(ReviewDrawer.NONE) }
    var preferredMode by rememberSaveable { mutableStateOf(ReviewViewMode.VIDEO_HUD) }
    val effectiveMode = if (state.hasVideo) preferredMode else ReviewViewMode.SUMMARY
    val triggerExport = rememberExportTrigger(tripId, controller)
    val triggerDataframes = rememberDataframeExportTrigger(tripId, controller)
    val packActions = rememberDesignPackActions(
        controller = controller,
        onOpenPacksDrawer = {
            chromeVisible = true
            activeDrawer = ReviewDrawer.DESIGN_PACKS
        },
    )

    LaunchedEffect(state.selectedWidgetId) {
        if (state.selectedWidgetId == null && activeDrawer == ReviewDrawer.ELEMENT_OPTIONS) {
            activeDrawer = ReviewDrawer.NONE
        }
    }

    val toolActions = ReviewToolActions(
        onOpenPicker = {
            chromeVisible = true
            activeDrawer = ReviewDrawer.ADD_ELEMENT
        },
        onPickElement = { signal ->
            controller.addElement(signal)
            chromeVisible = true
            activeDrawer = ReviewDrawer.ELEMENT_OPTIONS
        },
        onOpenElementsList = {
            chromeVisible = true
            activeDrawer = ReviewDrawer.ADDED_ELEMENTS
        },
        onSelectListedElement = { widgetId ->
            controller.selectWidget(widgetId)
            chromeVisible = true
            activeDrawer = ReviewDrawer.ELEMENT_OPTIONS
        },
        onRemoveListedElement = controller::removeWidget,
        onOpenPresets = {
            activeDrawer = ReviewDrawer.NONE
            showPresets = true
        },
        onOpenSync = {
            activeDrawer = ReviewDrawer.NONE
            showSync = true
        },
        onToggleLostFrameWarning = controller::setShowLostFrameWarning,
        onStartExport = { mode ->
            activeDrawer = ReviewDrawer.NONE
            val action = if (mode == ExportMode.WITH_HUD) PendingDocAction.WITH_HUD else PendingDocAction.ORIGINAL
            triggerExport(action, mode)
        },
        onExportDataframes = { format ->
            activeDrawer = ReviewDrawer.NONE
            triggerDataframes(format)
        },
        onCancelExport = controller::cancelExport,
        onRetryExport = {
            activeDrawer = ReviewDrawer.NONE
            triggerExport(PendingDocAction.RETRY, state.export?.mode ?: ExportMode.WITH_HUD)
        },
        designPackActions = packActions,
    )

    Box(Modifier.fillMaxSize()) {
        ReviewMainContent(
            controller = controller,
            summaryController = summaryController,
            state = state,
            summaryState = summaryState,
            viewMode = effectiveMode,
            onSelectViewMode = { next ->
                activeDrawer = ReviewDrawer.NONE
                preferredMode = next
            },
            chromeVisible = chromeVisible,
            activeDrawer = activeDrawer,
            onBack = onBack,
            onChromeVisibleChange = { chromeVisible = it },
            onActiveDrawerChange = { drawer ->
                if (drawer != ReviewDrawer.NONE) chromeVisible = true
                activeDrawer = drawer
            },
            toolActions = toolActions,
        )
        ReviewSideDrawer(
            open = activeDrawer == ReviewDrawer.SHARE,
            title = "Share trip",
            drawerTag = REVIEW_SHARE_DRAWER_TAG,
            scrimTag = REVIEW_SHARE_SCRIM_TAG,
            onDismiss = { activeDrawer = ReviewDrawer.NONE },
        ) {
            TripShareDrawerContent(
                reviewState = state,
                summaryState = summaryState,
                summaryController = summaryController,
                shareState = shareState,
                shareController = shareController,
            )
        }
    }

    ReviewDialogs(
        controller = controller,
        state = state,
        showSync = showSync,
        showPresets = showPresets,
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

@Composable
private fun rememberDataframeExportTrigger(
    tripId: String,
    controller: TripReviewController,
): (DataframeFormat) -> Unit {
    val csvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(DataframeFormat.CSV.mimeType),
    ) { uri: Uri? ->
        if (uri != null) controller.exportDataframes(DataframeFormat.CSV, uri)
    }
    val jsonLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(DataframeFormat.JSON.mimeType),
    ) { uri: Uri? ->
        if (uri != null) controller.exportDataframes(DataframeFormat.JSON, uri)
    }
    return { format ->
        val suggested = TripDataframeExporter.suggestedFileName(tripId, format)
        when (format) {
            DataframeFormat.CSV -> csvLauncher.launch(suggested)
            DataframeFormat.JSON -> jsonLauncher.launch(suggested)
        }
    }
}

@Suppress("LongParameterList") // top-level review state switch delegating to HUD editor or Jog-Tracker Summary
@Composable
private fun ReviewMainContent(
    controller: TripReviewController,
    summaryController: TripSummaryController,
    state: TripReviewController.State,
    summaryState: TripSummaryController.State,
    viewMode: ReviewViewMode,
    onSelectViewMode: (ReviewViewMode) -> Unit,
    chromeVisible: Boolean,
    activeDrawer: ReviewDrawer,
    onBack: () -> Unit,
    onChromeVisibleChange: (Boolean) -> Unit,
    onActiveDrawerChange: (ReviewDrawer) -> Unit,
    toolActions: ReviewToolActions,
) {
    when {
        state.loading -> Box(
            Modifier.fillMaxSize().background(LocalTilePalette.current.blackout),
            contentAlignment = Alignment.Center,
        ) {
            Text("Loading trip…", color = MaterialTheme.colorScheme.onSurface)
        }
        !state.playable -> UnplayableTripScreen(
            error = state.error ?: "This clip cannot be played.",
            onBack = onBack,
        )
        viewMode == ReviewViewMode.SUMMARY -> SummaryReviewFullScreenBody(
            controller = controller,
            summaryController = summaryController,
            state = state,
            summaryState = summaryState,
            chromeVisible = chromeVisible,
            activeDrawer = activeDrawer,
            onBack = onBack,
            onSwitchToHud = if (state.hasVideo) ({ onSelectViewMode(ReviewViewMode.VIDEO_HUD) }) else null,
            onChromeVisibleChange = onChromeVisibleChange,
            onActiveDrawerChange = onActiveDrawerChange,
            onExportDataframes = toolActions.onExportDataframes,
        )
        else -> ReviewFullScreenBody(
            controller = controller,
            state = state,
            chromeVisible = chromeVisible,
            activeDrawer = activeDrawer,
            onBack = onBack,
            onSwitchToSummary = { onSelectViewMode(ReviewViewMode.SUMMARY) },
            onChromeVisibleChange = onChromeVisibleChange,
            onActiveDrawerChange = onActiveDrawerChange,
            toolActions = toolActions,
        )
    }
}

@Suppress("LongParameterList") // full-screen jog-tracker summary stage plus floating top bar and media/range drawer
@Composable
private fun SummaryReviewFullScreenBody(
    controller: TripReviewController,
    summaryController: TripSummaryController,
    state: TripReviewController.State,
    summaryState: TripSummaryController.State,
    chromeVisible: Boolean,
    activeDrawer: ReviewDrawer,
    onBack: () -> Unit,
    onSwitchToHud: (() -> Unit)?,
    onChromeVisibleChange: (Boolean) -> Unit,
    onActiveDrawerChange: (ReviewDrawer) -> Unit,
    onExportDataframes: (DataframeFormat) -> Unit,
) {
    Box(Modifier.fillMaxSize().background(LocalTilePalette.current.blackout)) {
        TripSummaryStage(
            reviewState = state,
            summaryState = summaryState,
            chromeVisible = chromeVisible,
            onToggleChrome = { onChromeVisibleChange(!chromeVisible) },
            onTogglePlay = controller::togglePlay,
            onSeekUs = controller::seekToUs,
            onSwapBackground = summaryController::swapStageAndInset,
            onMoveInset = summaryController::updateInsetPosition,
            onOpenSummaryTools = { onActiveDrawerChange(ReviewDrawer.SUMMARY_TOOLS) },
        )
        if (chromeVisible) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FloatingIconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Spacer(Modifier.weight(1f))
                if (onSwitchToHud != null) {
                    EditElementPill(
                        label = "Video HUD",
                        onClick = onSwitchToHud,
                        testTag = REVIEW_VIEW_MODE_SWITCH_TAG,
                    )
                }
                FloatingIconButton(onClick = summaryController::swapStageAndInset) {
                    Icon(Icons.Filled.SwapHoriz, contentDescription = "Swap GPS and media background")
                }
                FloatingIconButton(
                    onClick = {
                        controller.pause()
                        onActiveDrawerChange(ReviewDrawer.SHARE)
                    },
                    modifier = Modifier.testTag(REVIEW_SHARE_BUTTON_TAG),
                ) {
                    Icon(Icons.Filled.Share, contentDescription = "Share trip")
                }
                FloatingIconButton(onClick = { onActiveDrawerChange(ReviewDrawer.SUMMARY_TOOLS) }) {
                    Icon(Icons.Filled.Tune, contentDescription = "Summary & media options")
                }
            }
        }
        ReviewSideDrawer(
            open = activeDrawer == ReviewDrawer.SUMMARY_TOOLS,
            title = "Summary & media",
            drawerTag = REVIEW_SUMMARY_DRAWER_TAG,
            scrimTag = REVIEW_SUMMARY_SCRIM_TAG,
            onDismiss = { onActiveDrawerChange(ReviewDrawer.NONE) },
        ) {
            TripSummaryDrawerContent(
                reviewState = state,
                summaryState = summaryState,
                summaryController = summaryController,
                onSeekUs = controller::seekToUs,
                onExportDataframes = onExportDataframes,
            )
        }
    }
}

@Composable
private fun UnplayableTripScreen(error: String, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text("Review trip", style = MaterialTheme.typography.titleLarge)
        }
        Text(
            text = error,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Composable
private fun ReviewDialogs(
    controller: TripReviewController,
    state: TripReviewController.State,
    showSync: Boolean,
    showPresets: Boolean,
    onCloseSync: () -> Unit,
    onClosePresets: () -> Unit,
) {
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

@Suppress("LongParameterList") // full-screen video stage plus floating chrome and drawers
@Composable
private fun ReviewFullScreenBody(
    controller: TripReviewController,
    state: TripReviewController.State,
    chromeVisible: Boolean,
    activeDrawer: ReviewDrawer,
    onBack: () -> Unit,
    onSwitchToSummary: (() -> Unit)? = null,
    onChromeVisibleChange: (Boolean) -> Unit,
    onActiveDrawerChange: (ReviewDrawer) -> Unit,
    toolActions: ReviewToolActions,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(LocalTilePalette.current.blackout),
    ) {
        VideoEditorStage(
            controller = controller,
            state = state,
            showSelectionOverlay = chromeVisible,
            onTapStage = { hitId ->
                if (hitId != null) {
                    controller.selectWidget(hitId)
                    onChromeVisibleChange(true)
                    onActiveDrawerChange(ReviewDrawer.ELEMENT_OPTIONS)
                } else {
                    val nextVisible = !chromeVisible
                    onChromeVisibleChange(nextVisible)
                    if (!nextVisible) {
                        controller.selectWidget(null)
                    }
                }
            },
            onDragSelect = controller::selectWidget,
            modifier = Modifier.fillMaxSize(),
        )
        ReviewInteractiveChrome(
            state = state,
            chromeVisible = chromeVisible,
            activeDrawer = activeDrawer,
            onBack = onBack,
            onTogglePlay = controller::togglePlay,
            onSeekUs = controller::seekToUs,
            onActiveDrawerChange = onActiveDrawerChange,
            elementCallbacksFor = { widgetId ->
                WidgetEditCallbacks(
                    onUpdate = { transform -> controller.updateWidget(widgetId, transform) },
                    onBringForward = controller::bringSelectedForward,
                    onSendBackward = controller::sendSelectedBackward,
                    onDuplicate = controller::duplicateSelected,
                    onRemove = controller::removeSelected,
                )
            },
            toolActions = toolActions,
            onSwitchToSummary = onSwitchToSummary,
            onOpenShare = {
                controller.pause()
                onActiveDrawerChange(ReviewDrawer.SHARE)
            },
        )
    }
}

/**
 * Floating top bar, bottom playback scrubber, automatic per-element options
 * drawer, added-elements submenu drawer, and review/export drawer layered over
 * the full-screen video stage. Tapping empty video hides the floating chrome
 * while keeping HUD elements rendered on the preview.
 */
@Suppress("LongParameterList") // stateless chrome layer shared by ReviewFullScreenBody and UI tests
@Composable
internal fun ReviewInteractiveChrome(
    state: TripReviewController.State,
    chromeVisible: Boolean,
    activeDrawer: ReviewDrawer,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekUs: (Long) -> Unit,
    onActiveDrawerChange: (ReviewDrawer) -> Unit,
    elementCallbacksFor: (String) -> WidgetEditCallbacks,
    toolActions: ReviewToolActions,
    onSwitchToSummary: (() -> Unit)? = null,
    onOpenShare: (() -> Unit)? = null,
) {
    val selected = state.selectedWidget
    var cachedSelected by remember { mutableStateOf<HudWidget?>(null) }
    if (selected != null) {
        cachedSelected = selected
    }
    val drawerWidget = selected ?: cachedSelected
    val drawerSignal = drawerWidget?.let { PhoneGpsSignals.resolveSignal(state.catalog, it.signalId) }
    val selectedTitle = drawerSignal?.label ?: drawerWidget?.signalId ?: "Element options"
    val elementDrawerOpen = activeDrawer == ReviewDrawer.ELEMENT_OPTIONS
    val elementsDrawerOpen = activeDrawer == ReviewDrawer.ADDED_ELEMENTS
    val addDrawerOpen = activeDrawer == ReviewDrawer.ADD_ELEMENT
    val packsDrawerOpen = activeDrawer == ReviewDrawer.DESIGN_PACKS
    val toolsDrawerOpen = activeDrawer == ReviewDrawer.TOOLS

    Box(Modifier.fillMaxSize()) {
        if (chromeVisible) {
            ReviewTopOverlay(
                state = state,
                selectedTitle = selected?.let {
                    PhoneGpsSignals.resolveSignal(state.catalog, it.signalId)?.label ?: it.signalId
                },
                showEditPill = selected != null && !elementDrawerOpen,
                onBack = onBack,
                onSwitchToSummary = onSwitchToSummary,
                onOpenShare = onOpenShare,
                onOpenSelectedOptions = { onActiveDrawerChange(ReviewDrawer.ELEMENT_OPTIONS) },
                onOpenElementsList = toolActions.onOpenElementsList,
                onOpenPicker = toolActions.onOpenPicker,
                onOpenTools = { onActiveDrawerChange(ReviewDrawer.TOOLS) },
                modifier = Modifier.align(Alignment.TopCenter),
            )
            ReviewBottomOverlay(
                state = state,
                toolsDrawerOpen = toolsDrawerOpen,
                onTogglePlay = onTogglePlay,
                onSeekUs = onSeekUs,
                onCancelExport = toolActions.onCancelExport,
                onRetryExport = toolActions.onRetryExport,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        ReviewSideDrawer(
            open = elementDrawerOpen && selected != null,
            title = selectedTitle,
            drawerTag = REVIEW_ELEMENT_DRAWER_TAG,
            scrimTag = REVIEW_ELEMENT_SCRIM_TAG,
            onDismiss = { onActiveDrawerChange(ReviewDrawer.NONE) },
        ) {
            drawerWidget?.let { activeWidget ->
                SelectedElementPanel(
                    widget = activeWidget,
                    signal = drawerSignal,
                    callbacks = elementCallbacksFor(activeWidget.id),
                    embedded = true,
                    designPacks = state.designPacks,
                    layoutDesignPackId = state.layout.designPackId,
                )
            }
        }
        val orderedWidgets = remember(state.layout) { state.layout.orderedWidgets() }
        ReviewSideDrawer(
            open = elementsDrawerOpen,
            title = "Added elements (${orderedWidgets.size})",
            drawerTag = REVIEW_ELEMENTS_DRAWER_TAG,
            scrimTag = REVIEW_ELEMENTS_SCRIM_TAG,
            onDismiss = { onActiveDrawerChange(ReviewDrawer.NONE) },
        ) {
            AddedElementsListContent(
                widgets = orderedWidgets,
                catalog = state.catalog,
                selectedWidgetId = state.selectedWidgetId,
                onSelectWidget = toolActions.onSelectListedElement,
                onRemoveWidget = toolActions.onRemoveListedElement,
                onAddElement = toolActions.onOpenPicker,
            )
        }
        ReviewSideDrawer(
            open = addDrawerOpen,
            title = "Add HUD element",
            drawerTag = REVIEW_ADD_DRAWER_TAG,
            scrimTag = REVIEW_ADD_SCRIM_TAG,
            scrollableContent = false,
            onDismiss = { onActiveDrawerChange(ReviewDrawer.NONE) },
        ) {
            AddElementPickerContent(
                catalog = state.catalog,
                timeline = state.timeline,
                onPick = toolActions.onPickElement,
                modifier = Modifier.fillMaxSize(),
            )
        }
        ReviewSideDrawer(
            open = packsDrawerOpen,
            title = "Design packs",
            drawerTag = REVIEW_PACKS_DRAWER_TAG,
            scrimTag = REVIEW_PACKS_SCRIM_TAG,
            onDismiss = { onActiveDrawerChange(ReviewDrawer.NONE) },
        ) {
            DesignPacksDrawerContent(
                packs = state.designPacks,
                layoutPresets = state.presets.filter { it.designPackId != null },
                activePackId = state.layout.designPackId,
                activePresetId = state.layout.presetId,
                statusMessage = state.packMessage,
                statusIsError = state.packError,
                onSelectPack = toolActions.designPackActions.onSelectLayoutPack,
                onImportPack = toolActions.designPackActions.onImportPack,
                onExportSamplePack = toolActions.designPackActions.onExportSamplePack,
                onDeletePack = toolActions.designPackActions.onDeletePack,
                onApplyLayout = toolActions.designPackActions.onApplyLayout,
            )
        }
        ReviewSideDrawer(
            open = toolsDrawerOpen,
            title = "Review & export",
            drawerTag = REVIEW_TOOLS_DRAWER_TAG,
            scrimTag = REVIEW_TOOLS_SCRIM_TAG,
            onDismiss = { onActiveDrawerChange(ReviewDrawer.NONE) },
        ) {
            ReviewToolsDrawerContent(state = state, actions = toolActions)
        }
    }
}

@Suppress("LongParameterList") // floating top bar inputs and callbacks
@Composable
private fun ReviewTopOverlay(
    state: TripReviewController.State,
    selectedTitle: String?,
    showEditPill: Boolean,
    onBack: () -> Unit,
    onSwitchToSummary: (() -> Unit)? = null,
    onOpenShare: (() -> Unit)? = null,
    onOpenSelectedOptions: () -> Unit,
    onOpenElementsList: () -> Unit,
    onOpenPicker: () -> Unit,
    onOpenTools: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interrupted = state.manifest?.state == CaptureState.INTERRUPTED || state.journal?.complete == false
    val issue = if (!state.loading) TripFormat.reviewTelemetryIssue(state.manifest, state.journal) else null

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FloatingIconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }
        Box(Modifier.weight(1f)) {
            when {
                showEditPill && selectedTitle != null -> EditElementPill(
                    label = "$selectedTitle · Options",
                    onClick = onOpenSelectedOptions,
                )
                issue != null -> WarningStatusPill(
                    text = issue,
                    isError = true,
                    onClick = onOpenTools,
                )
                interrupted -> WarningStatusPill(
                    text = "Recovered interrupted capture",
                    isError = false,
                    onClick = onOpenTools,
                )
            }
        }
        if (onSwitchToSummary != null) {
            EditElementPill(
                label = "Summary",
                onClick = onSwitchToSummary,
                testTag = REVIEW_VIEW_MODE_SWITCH_TAG,
            )
        }
        FloatingIconButton(
            onClick = onOpenElementsList,
            modifier = Modifier.testTag(REVIEW_ELEMENTS_BUTTON_TAG),
        ) {
            Icon(Icons.Filled.Layers, contentDescription = "Added elements")
        }
        FloatingIconButton(
            onClick = onOpenPicker,
            modifier = Modifier.testTag(REVIEW_ADD_BUTTON_TAG),
        ) {
            Icon(Icons.Filled.Add, contentDescription = "Add HUD element")
        }
        if (onOpenShare != null) {
            FloatingIconButton(
                onClick = onOpenShare,
                modifier = Modifier.testTag(REVIEW_SHARE_BUTTON_TAG),
            ) {
                Icon(Icons.Filled.Share, contentDescription = "Share trip")
            }
        }
        FloatingIconButton(
            onClick = onOpenTools,
            modifier = Modifier.testTag(REVIEW_TOOLS_BUTTON_TAG),
        ) {
            Icon(Icons.Filled.Tune, contentDescription = "Review options")
        }
    }
}

@Composable
private fun FloatingIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = FLOATING_CHROME_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier,
    ) {
        IconButton(onClick = onClick, enabled = enabled) {
            icon()
        }
    }
}

@Composable
private fun EditElementPill(
    label: String,
    onClick: () -> Unit,
    testTag: String = REVIEW_EDIT_PILL_TAG,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = FLOATING_CHROME_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
        modifier = Modifier.testTag(testTag),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun WarningStatusPill(text: String, isError: Boolean, onClick: () -> Unit) {
    val borderColor = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = FLOATING_CHROME_ALPHA),
        border = BorderStroke(1.dp, borderColor),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = borderColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Suppress("LongParameterList") // bottom scrubber and active export status pill
@Composable
private fun ReviewBottomOverlay(
    state: TripReviewController.State,
    toolsDrawerOpen: Boolean,
    onTogglePlay: () -> Unit,
    onSeekUs: (Long) -> Unit,
    onCancelExport: () -> Unit,
    onRetryExport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val activeExport = state.export
        if (activeExport != null && !toolsDrawerOpen) {
            ExportStatusBanner(
                export = activeExport,
                onCancel = onCancelExport,
                onRetry = onRetryExport,
            )
        }
        val dfMessage = state.dataframeMessage
        if (dfMessage != null && !toolsDrawerOpen) {
            DataframeStatusPill(message = dfMessage, isError = state.dataframeError)
        }
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(REVIEW_SCRUBBER_TAG),
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = FLOATING_CHROME_ALPHA),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            ScrubberBar(
                isPlaying = state.isPlaying,
                positionUs = state.positionUs,
                durationUs = state.durationUs,
                onTogglePlay = onTogglePlay,
                onSeekUs = onSeekUs,
                modifier = Modifier.padding(end = 14.dp),
            )
        }
    }
}

@Composable
private fun ReviewToolsDrawerContent(
    state: TripReviewController.State,
    actions: ReviewToolActions,
) {
    val interrupted = state.manifest?.state == CaptureState.INTERRUPTED || state.journal?.complete == false
    if (interrupted) {
        Text(
            text = "Recovered interrupted capture",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.tertiary,
        )
    }
    TripFormat.reviewTelemetryIssue(state.manifest, state.journal)?.let { issue ->
        Text(
            text = issue,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
    Text(
        text = "Tap any HUD element on the video to slide open its options, or drag it directly on the preview.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    LostFrameWarningSwitchRow(
        checked = state.layout.showLostFrameWarning,
        onCheckedChange = actions.onToggleLostFrameWarning,
    )
    OutlinedButton(
        onClick = actions.onOpenElementsList,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.Layers, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text("Added elements (${state.layout.widgets.size})")
    }
    OutlinedButton(
        onClick = actions.onOpenPicker,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.Add, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text("Add element")
    }
    OutlinedButton(
        onClick = actions.onOpenPresets,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.Layers, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text("Presets")
    }
    OutlinedButton(
        onClick = actions.designPackActions.onOpenPacksDrawer,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(REVIEW_PACKS_BUTTON_TAG),
    ) {
        Icon(Icons.Filled.Layers, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        val activePackName = state.layout.designPackId?.let { id ->
            state.designPacks.firstOrNull { it.id == id }?.name ?: id
        }
        Text(if (activePackName != null) "Design packs ($activePackName)" else "Design packs")
    }
    OutlinedButton(
        onClick = actions.onOpenSync,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.Tune, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        val delayTag = if (state.layout.hudDelayMs == 0L) "Sync" else "Sync (${state.layout.hudDelayMs}ms)"
        Text(delayTag)
    }
    Button(
        onClick = { actions.onStartExport(ExportMode.WITH_HUD) },
        enabled = !state.exporting,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.FileDownload, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text("Export with HUD")
    }
    OutlinedButton(
        onClick = { actions.onStartExport(ExportMode.ORIGINAL) },
        enabled = !state.exporting,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Icon(Icons.Filled.FileDownload, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text("Export original")
    }
    Text(
        text = "Telemetry dataframes",
        style = MaterialTheme.typography.titleSmall,
    )
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val hasFrames = state.journal != null
        OutlinedButton(
            onClick = { actions.onExportDataframes(DataframeFormat.CSV) },
            enabled = hasFrames,
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Filled.FileDownload, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text("Export CSV")
        }
        OutlinedButton(
            onClick = { actions.onExportDataframes(DataframeFormat.JSON) },
            enabled = hasFrames,
            modifier = Modifier.weight(1f),
        ) {
            Icon(Icons.Filled.FileDownload, contentDescription = null)
            Spacer(Modifier.width(4.dp))
            Text("Export JSON")
        }
    }
    state.dataframeMessage?.let { msg ->
        DataframeStatusPill(message = msg, isError = state.dataframeError)
    }
    state.export?.let { job ->
        ExportStatusBanner(
            export = job,
            onCancel = actions.onCancelExport,
            onRetry = actions.onRetryExport,
        )
    }
}

@Composable
private fun LostFrameWarningSwitchRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        onClick = { onCheckedChange(!checked) },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(REVIEW_LOST_FRAME_SWITCH_TAG),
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
                    text = "Lost-frame corner mark",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = "Show a small warning icon when holding a value across lost packets",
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
private fun DataframeStatusPill(message: String, isError: Boolean) {
    val border = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline
    val textColor = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = FLOATING_CHROME_ALPHA),
        border = BorderStroke(1.dp, border),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = textColor,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

@Suppress("LongParameterList") // binds controller, stage state, selection visibility, and gesture callbacks
@Composable
private fun VideoEditorStage(
    controller: TripReviewController,
    state: TripReviewController.State,
    showSelectionOverlay: Boolean,
    onTapStage: (String?) -> Unit,
    onDragSelect: (String) -> Unit,
    modifier: Modifier,
) {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    var tileGeneration by remember { mutableIntStateOf(0) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val renderer = remember(ctx) {
        HudCanvasRenderer(
            tileStore = OsmTileStore.shared(ctx),
            designPackStore = HudDesignPackStore.shared(ctx),
            onTileLoaded = { mainHandler.post { tileGeneration++ } },
        )
    }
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
            .background(LocalTilePalette.current.blackout)
            .testTag(REVIEW_STAGE_TAG)
            .onSizeChanged { stageSize = it }
            .hudStageGestures(
                viewport = viewport,
                widgets = state.layout.widgets,
                selectedWidget = state.selectedWidget,
                handleHitRadiusPx = handleHitPx,
                onTapSelect = onTapStage,
                onDragSelect = onDragSelect,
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
            if (tileGeneration + state.packGeneration >= 0) {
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
            }
            if (showSelectionOverlay) {
                state.selectedWidget?.let { selected ->
                    drawSelectionOverlay(viewport, selected, selectionColor, handleFill)
                }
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

@Suppress("LongParameterList") // gesture modifier binding viewport state and tap/drag selection callbacks
@Composable
internal fun Modifier.hudStageGestures(
    viewport: VideoViewport,
    widgets: List<HudWidget>,
    selectedWidget: HudWidget?,
    handleHitRadiusPx: Float,
    onTapSelect: (String?) -> Unit,
    onDragSelect: (String) -> Unit,
    onUpdateWidget: (String, (HudWidget) -> HudWidget) -> Unit,
): Modifier {
    val currentViewport by rememberUpdatedState(viewport)
    val currentWidgets by rememberUpdatedState(widgets)
    val currentSelected by rememberUpdatedState(selectedWidget)
    val currentOnTapSelect by rememberUpdatedState(onTapSelect)
    val currentOnDragSelect by rememberUpdatedState(onDragSelect)

    return this
        .pointerInput(Unit) {
            detectTapGestures { pos ->
                val vp = currentViewport
                if (vp.contains(pos.x, pos.y)) {
                    currentOnTapSelect(vp.hitTest(currentWidgets, pos.x, pos.y)?.id)
                } else {
                    currentOnTapSelect(null)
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
                        onSelect = currentOnDragSelect,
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
    onSelect: (String) -> Unit,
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
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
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

private const val FLOATING_CHROME_ALPHA = 0.88f
private const val HANDLE_TOUCH_RADIUS_DP = 24
private const val SELECTION_STROKE_PX = 4f
private const val HANDLE_OUTER_PX = 14f
private const val HANDLE_INNER_PX = 7f
