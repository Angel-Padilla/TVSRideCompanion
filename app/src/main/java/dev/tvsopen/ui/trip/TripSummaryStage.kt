package dev.tvsopen.ui.trip

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.TextureView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import dev.tvsopen.nav.maps.OsmTileStore
import dev.tvsopen.trip.HudMiniMapPerspective
import dev.tvsopen.trip.HudMiniMapRenderer
import dev.tvsopen.trip.HudTextStyle
import dev.tvsopen.trip.MapHighlightPoint
import dev.tvsopen.trip.ResolvedSummaryMedia
import dev.tvsopen.trip.SummaryInstantSample
import dev.tvsopen.trip.SummaryMediaItem
import dev.tvsopen.trip.SummaryMediaKind
import dev.tvsopen.trip.SummaryMediaResolver
import dev.tvsopen.trip.SummaryPlacementKind
import dev.tvsopen.trip.SummaryStageBackground
import dev.tvsopen.trip.SummaryStatMetric
import dev.tvsopen.trip.TripAnalytics
import dev.tvsopen.trip.TripCaptureMode
import dev.tvsopen.trip.TripFiles
import dev.tvsopen.trip.TripGpsTrack
import dev.tvsopen.trip.TripReviewController
import dev.tvsopen.trip.TripSummaryConfig
import dev.tvsopen.trip.TripSummaryController
import dev.tvsopen.trip.TripSummaryEngine
import dev.tvsopen.ui.theme.LocalTilePalette
import dev.tvsopen.ui.theme.NumberStyle
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val SUMMARY_STAGE_TAG = "trip_summary_stage"
internal const val SUMMARY_INSET_CARD_TAG = "trip_summary_inset_card"
internal const val SUMMARY_SWAP_BG_BUTTON_TAG = "trip_summary_swap_bg"
internal const val SUMMARY_TIMELINE_TAG = "trip_summary_timeline"

private const val SCRIM_TOP_FACTOR = 0.76f
private const val SCRIM_MID_FACTOR = 0.54f
private const val SCRIM_BOT_FACTOR = 1.05f
private const val CARD_ALPHA = 0.62f
private const val TIMELINE_CARD_ALPHA = 0.76f
private const val BORDER_ALPHA = 0.22f
private const val SUBTLE_TEXT_ALPHA = 0.80f
private const val INSET_ASPECT_RATIO = 1.55f
private const val MAX_BITMAP_DIM_PX = 1920
private const val VIDEO_DRIFT_SEEK_US = 350_000L
private const val MICROS_PER_MILLI = 1_000L
private const val READOUT_CAPACITY = 4
private const val CHART_HEIGHT_FRACTION = 0.74f
private const val STRIP_TOP_FRACTION = 0.79f
private const val MIN_RANGE_BAND_PX = 2f
private const val RANGE_ACTIVE_FILL_ALPHA = 0.22f
private const val RANGE_IDLE_FILL_ALPHA = 0.08f
private const val RANGE_ACTIVE_STROKE_ALPHA = 0.75f
private const val RANGE_IDLE_STROKE_ALPHA = 0.28f
private const val MIN_ALT_SPAN_M = 5.0
private const val ALT_PLOT_SCALE = 0.86f
private const val ALT_PLOT_BASE = 0.06f
private const val ALT_AREA_ALPHA = 0.18f
private const val DEFAULT_MAX_SPEED_KMH = 60.0
private const val MIN_MAX_SPEED_KMH = 10.0
private const val SPEED_PLOT_SCALE = 0.88f
private const val SPEED_PLOT_BASE = 0.05f
private const val STRIP_BG_WITH_PHOTO_ALPHA = 0.18f
private const val STRIP_BG_EMPTY_ALPHA = 0.07f
private const val RANGE_BAR_ALPHA = 0.78f
private const val STRIP_PAD_PX = 2f
private const val STRIP_PAD_TOTAL_PX = 4f
private const val MIN_RANGE_BAR_W_PX = 6f
private const val MIN_STRIP_BAR_H_PX = 2f
private const val MAX_PIN_RADIUS_FRAC = 0.5f
private const val PIN_HALO_ALPHA = 0.28f
private const val MIN_PIN_HALO_W_PX = 4f
private const val PIN_DOT_RADIUS_FRAC = 0.28f
private const val MIN_PIN_DOT_PX = 3f
private const val HALF_F = 0.5f
private const val MAP_BG_OPACITY = 0.9f
private const val DEFAULT_SAFE_TOP_FRAC = 0.14f
private const val DEFAULT_SAFE_BOT_CHROME_FRAC = 0.56f
private const val DEFAULT_SAFE_BOT_HIDDEN_FRAC = 0.74f
private const val MIN_SAFE_TOP_FRAC = 0.06f
private const val MAX_SAFE_TOP_FRAC = 0.36f
private const val MIN_SAFE_SPAN_FRAC = 0.18f
private const val MAX_SAFE_BOT_FRAC = 0.92f
private const val OVERLAY_TOP_PAD_DP = 60
private const val OVERLAY_BOT_PAD_DP = 12
private const val SAFE_EXTRA_CLEARANCE_DP = 8
private const val PRIMARY_ROW_COLS = 2

/**
 * Full-screen Jog-Tracker Trip Summary stage supporting Approach A crossfading
 * photos & synced video spans, adjustable grading-opacity scrim, interactive
 * multi-series timeline, and 1-tap swap between Media background (+ GPS Track
 * inset element) and GPS Track background (+ Media PiP inset element).
 */
@Suppress("LongParameterList") // top-level summary stage receiving review/summary state and timeline callbacks
@Composable
internal fun TripSummaryStage(
    reviewState: TripReviewController.State,
    summaryState: TripSummaryController.State,
    chromeVisible: Boolean,
    onToggleChrome: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeekUs: (Long) -> Unit,
    onSwapBackground: () -> Unit,
    onMoveInset: (Float, Float) -> Unit,
    onOpenSummaryTools: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTilePalette.current
    val config = summaryState.config
    val journalUs = reviewState.currentJournalUs
    val latestToggleChrome by rememberUpdatedState(onToggleChrome)
    val resolvedMedia = remember(config, reviewState.positionUs) {
        SummaryMediaResolver.resolveAt(config, reviewState.positionUs)
    }
    val highlights = summaryState.activeAnalytics?.mapHighlights
        ?: reviewState.timeline?.mapHighlights.orEmpty()
    val density = LocalDensity.current
    var headerHeightPx by remember { mutableIntStateOf(0) }
    var bottomStackHeightPx by remember { mutableIntStateOf(0) }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(palette.blackout)
            .testTag(SUMMARY_STAGE_TAG)
            .pointerInput(Unit) { detectTapGestures(onTap = { latestToggleChrome() }) },
    ) {
        val stageW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val stageH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val bgSafeBounds = remember(stageH, headerHeightPx, bottomStackHeightPx, chromeVisible, density) {
            computeStageSafeBounds(stageH, headerHeightPx, bottomStackHeightPx, chromeVisible, density)
        }

        SummaryPrimaryBackdrop(
            config = config,
            files = reviewState.files,
            resolvedMedia = resolvedMedia,
            gpsTrack = reviewState.timeline?.gpsTrack,
            highlights = highlights,
            safeVerticalBounds = bgSafeBounds,
            journalTimeUs = journalUs,
            isPlaying = reviewState.isPlaying,
        )
        SummaryGradingScrim(gradingOpacity = config.gradingOpacity)

        SummaryMetricsAndTimelineOverlay(
            reviewState = reviewState,
            summaryState = summaryState,
            resolvedMedia = resolvedMedia,
            chromeVisible = chromeVisible,
            onHeaderHeightMeasured = { headerHeightPx = it },
            onBottomHeightMeasured = { bottomStackHeightPx = it },
            onTogglePlay = onTogglePlay,
            onSeekUs = onSeekUs,
            onOpenSummaryTools = onOpenSummaryTools,
        )

        if (config.showInsetElement) {
            SummaryFloatingInsetElement(
                config = config,
                files = reviewState.files,
                resolvedMedia = resolvedMedia,
                gpsTrack = reviewState.timeline?.gpsTrack,
                highlights = highlights,
                journalTimeUs = journalUs,
                isPlaying = reviewState.isPlaying,
                chromeVisible = chromeVisible,
                stageWidthPx = stageW,
                stageHeightPx = stageH,
                onToggleChrome = { latestToggleChrome() },
                onSwapBackground = onSwapBackground,
                onMoveInset = onMoveInset,
            )
        }
    }
}

private fun computeStageSafeBounds(
    stageH: Float,
    headerHeightPx: Int,
    bottomStackHeightPx: Int,
    chromeVisible: Boolean,
    density: androidx.compose.ui.unit.Density,
): Pair<Float, Float> {
    if (stageH <= 1f) return DEFAULT_SAFE_TOP_FRAC to DEFAULT_SAFE_BOT_CHROME_FRAC
    val topPadPx = with(density) { OVERLAY_TOP_PAD_DP.dp.toPx() }
    val botPadPx = with(density) { OVERLAY_BOT_PAD_DP.dp.toPx() }
    val extraPx = with(density) { SAFE_EXTRA_CLEARANCE_DP.dp.toPx() }
    val topFrac = if (headerHeightPx > 0) {
        ((topPadPx + headerHeightPx + extraPx) / stageH).coerceIn(MIN_SAFE_TOP_FRAC, MAX_SAFE_TOP_FRAC)
    } else {
        DEFAULT_SAFE_TOP_FRAC
    }
    val fallbackBot = if (chromeVisible) DEFAULT_SAFE_BOT_CHROME_FRAC else DEFAULT_SAFE_BOT_HIDDEN_FRAC
    val botFrac = if (bottomStackHeightPx > 0) {
        ((stageH - botPadPx - bottomStackHeightPx - extraPx) / stageH)
            .coerceIn(topFrac + MIN_SAFE_SPAN_FRAC, MAX_SAFE_BOT_FRAC)
    } else {
        max(topFrac + MIN_SAFE_SPAN_FRAC, fallbackBot)
    }
    return topFrac to botFrac
}

@Suppress("LongParameterList") // primary background switcher between Approach A media and GPS route map
@Composable
private fun SummaryPrimaryBackdrop(
    config: TripSummaryConfig,
    files: TripFiles?,
    resolvedMedia: ResolvedSummaryMedia,
    gpsTrack: TripGpsTrack?,
    highlights: List<MapHighlightPoint>,
    safeVerticalBounds: Pair<Float, Float>,
    journalTimeUs: Long,
    isPlaying: Boolean,
) {
    if (config.stageBackground == SummaryStageBackground.GPS_TRACK) {
        SummaryGpsMapCanvas(
            gpsTrack = gpsTrack,
            highlights = highlights,
            journalTimeUs = journalTimeUs,
            config = config,
            safeVerticalBounds = safeVerticalBounds,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        SummaryMediaSurface(
            files = files,
            resolvedMedia = resolvedMedia,
            isPlaying = isPlaying,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun SummaryGradingScrim(gradingOpacity: Float) {
    val blackout = LocalTilePalette.current.blackout
    val topAlpha = (gradingOpacity * SCRIM_TOP_FACTOR).coerceIn(0f, 0.96f)
    val midAlpha = (gradingOpacity * SCRIM_MID_FACTOR).coerceIn(0f, 0.94f)
    val botAlpha = (gradingOpacity * SCRIM_BOT_FACTOR).coerceIn(0f, 0.98f)
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        blackout.copy(alpha = topAlpha),
                        blackout.copy(alpha = midAlpha),
                        blackout.copy(alpha = botAlpha),
                    ),
                ),
            ),
    )
}

@Composable
private fun SummaryMediaSurface(
    files: TripFiles?,
    resolvedMedia: ResolvedSummaryMedia,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTilePalette.current
    val dir = files?.dir
    val primaryFile = remember(dir, resolvedMedia.primaryPath) {
        if (dir != null && resolvedMedia.primaryPath != null) File(dir, resolvedMedia.primaryPath) else null
    }
    val secondaryFile = remember(dir, resolvedMedia.secondaryPhotoPath) {
        val secPath = resolvedMedia.secondaryPhotoPath
        if (dir != null && secPath != null) File(dir, secPath) else null
    }

    Box(modifier.background(palette.blackout), contentAlignment = Alignment.Center) {
        if (secondaryFile != null && resolvedMedia.secondaryBlend > 0.01f) {
            CachedSummaryPhoto(
                file = secondaryFile,
                alpha = resolvedMedia.secondaryBlend.coerceIn(0f, 1f),
                modifier = Modifier.fillMaxSize(),
            )
        }
        when (resolvedMedia.primaryKind) {
            SummaryMediaKind.PHOTO -> if (primaryFile != null) {
                CachedSummaryPhoto(
                    file = primaryFile,
                    alpha = (1f - resolvedMedia.secondaryBlend).coerceIn(0f, 1f),
                    modifier = Modifier.fillMaxSize(),
                )
            }
            SummaryMediaKind.VIDEO -> if (primaryFile != null) {
                SyncedClipVideoPlayer(
                    videoFile = primaryFile,
                    targetSeekUs = resolvedMedia.primaryVideoSeekUs ?: 0L,
                    parentPlaying = isPlaying,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            null -> EmptyMediaPlaceholder()
        }
    }
}

@Composable
private fun EmptyMediaPlaceholder() {
    val scheme = MaterialTheme.colorScheme
    val blackout = LocalTilePalette.current.blackout
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        scheme.primary.copy(alpha = 0.22f),
                        blackout,
                    ),
                ),
            ),
    )
}

@Composable
private fun CachedSummaryPhoto(file: File, alpha: Float, modifier: Modifier = Modifier) {
    var bitmap by remember(file.absolutePath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(file.absolutePath) {
        bitmap = withContext(Dispatchers.IO) { decodeSampledBitmap(file) }
    }
    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            alpha = alpha,
            modifier = modifier,
        )
    }
}

private fun decodeSampledBitmap(file: File): Bitmap? = runCatching {
    if (!file.isFile) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    var sample = 1
    while (bounds.outWidth / sample > MAX_BITMAP_DIM_PX || bounds.outHeight / sample > MAX_BITMAP_DIM_PX) {
        sample *= 2
    }
    BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
}.getOrNull()

@Composable
private fun SyncedClipVideoPlayer(
    videoFile: File,
    targetSeekUs: Long,
    parentPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val player = remember(videoFile.absolutePath) {
        ExoPlayer.Builder(ctx.applicationContext).build().apply {
            repeatMode = Player.REPEAT_MODE_OFF
            volume = 0f
            setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
            prepare()
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
    LaunchedEffect(player, parentPlaying) {
        if (parentPlaying) player.play() else player.pause()
    }
    LaunchedEffect(player, targetSeekUs, parentPlaying) {
        val targetMs = (targetSeekUs / MICROS_PER_MILLI).coerceAtLeast(0L)
        val driftUs = abs(player.currentPosition * MICROS_PER_MILLI - targetSeekUs)
        if (!parentPlaying || driftUs > VIDEO_DRIFT_SEEK_US) {
            player.seekTo(targetMs)
        }
    }
    AndroidView(
        factory = { viewCtx ->
            TextureView(viewCtx).also { player.setVideoTextureView(it) }
        },
        onRelease = { view -> player.clearVideoTextureView(view) },
        modifier = modifier,
    )
}

@Suppress("LongParameterList") // renders full-bleed or inset GPS track with optional safe-zone framing & highlights
@Composable
private fun SummaryGpsMapCanvas(
    gpsTrack: TripGpsTrack?,
    highlights: List<MapHighlightPoint>,
    journalTimeUs: Long,
    config: TripSummaryConfig,
    modifier: Modifier = Modifier,
    safeVerticalBounds: Pair<Float, Float> = HudMiniMapPerspective.DEFAULT_SAFE_VERTICAL_BOUNDS,
) {
    val ctx = LocalContext.current
    var tileTick by remember { mutableIntStateOf(0) }
    val tileStore = remember(ctx) { OsmTileStore.shared(ctx) }
    val renderer = remember(tileStore) {
        HudMiniMapRenderer(tileStore = tileStore, onTileLoaded = { tileTick++ })
    }
    val mapWidget = remember(config) {
        config.toMiniMapWidget(id = "summary-gps", backgroundOpacity = MAP_BG_OPACITY)
    }
    val textStyle = remember { HudTextStyle() }

    Canvas(modifier) {
        // Read tileTick so asynchronous OSM tile arrivals trigger redraw.
        if (tileTick >= 0 && size.width > 4f && size.height > 4f) {
            val native = drawContext.canvas.nativeCanvas
            val save = native.save()
            native.translate(size.width * 0.5f, size.height * 0.5f)
            renderer.draw(
                canvas = native,
                w = size.width,
                h = size.height,
                track = gpsTrack,
                journalTimeUs = journalTimeUs,
                widget = mapWidget,
                textStyle = textStyle,
                highlights = highlights,
                safeVerticalBounds = safeVerticalBounds,
            )
            native.restoreToCount(save)
        }
    }
}

@Suppress("LongParameterList") // draggable inset element hosting either GPS Track or Photo/Video PiP
@Composable
private fun SummaryFloatingInsetElement(
    config: TripSummaryConfig,
    files: TripFiles?,
    resolvedMedia: ResolvedSummaryMedia,
    gpsTrack: TripGpsTrack?,
    highlights: List<MapHighlightPoint>,
    journalTimeUs: Long,
    isPlaying: Boolean,
    chromeVisible: Boolean,
    stageWidthPx: Float,
    stageHeightPx: Float,
    onToggleChrome: () -> Unit,
    onSwapBackground: () -> Unit,
    onMoveInset: (Float, Float) -> Unit,
) {
    val density = LocalDensity.current
    val cardW = (stageWidthPx * config.insetScale).coerceAtLeast(120f)
    val cardH = (cardW / INSET_ASPECT_RATIO).coerceAtLeast(78f)
    val leftPx = (config.insetX * stageWidthPx - cardW * 0.5f)
        .coerceIn(8f, max(8f, stageWidthPx - cardW - 8f))
    val topPx = (config.insetY * stageHeightPx - cardH * 0.5f)
        .coerceIn(56f, max(56f, stageHeightPx - cardH - 12f))
    val latestX by rememberUpdatedState(config.insetX)
    val latestY by rememberUpdatedState(config.insetY)
    val latestToggle by rememberUpdatedState(onToggleChrome)
    val blackout = LocalTilePalette.current.blackout
    val cardShape = RoundedCornerShape(14.dp)

    Box(
        modifier = Modifier
            .offset { IntOffset(leftPx.roundToInt(), topPx.roundToInt()) }
            .size(
                width = with(density) { cardW.toDp() },
                height = with(density) { cardH.toDp() },
            )
            .clip(cardShape)
            .background(blackout.copy(alpha = TIMELINE_CARD_ALPHA), cardShape)
            .border(1.dp, Color.White.copy(alpha = BORDER_ALPHA), cardShape)
            .testTag(SUMMARY_INSET_CARD_TAG)
            .pointerInput(Unit) { detectTapGestures(onTap = { latestToggle() }) }
            .pointerInput(stageWidthPx, stageHeightPx) {
                detectDragGestures { change, dragAmount ->
                    change.consume()
                    val nx = latestX + dragAmount.x / stageWidthPx
                    val ny = latestY + dragAmount.y / stageHeightPx
                    onMoveInset(nx, ny)
                }
            },
    ) {
        if (config.stageBackground == SummaryStageBackground.MEDIA) {
            SummaryGpsMapCanvas(
                gpsTrack = gpsTrack,
                highlights = highlights,
                journalTimeUs = journalTimeUs,
                config = config,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            SummaryMediaSurface(
                files = files,
                resolvedMedia = resolvedMedia,
                isPlaying = isPlaying,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (chromeVisible) {
            IconButton(
                onClick = onSwapBackground,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(28.dp)
                    .background(blackout.copy(alpha = CARD_ALPHA), CircleShape)
                    .testTag(SUMMARY_SWAP_BG_BUTTON_TAG),
            ) {
                Icon(
                    imageVector = Icons.Filled.SwapHoriz,
                    contentDescription = "Swap background and inset",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Suppress("LongParameterList") // foreground jog-tracker metrics cards and interactive timeline
@Composable
private fun SummaryMetricsAndTimelineOverlay(
    reviewState: TripReviewController.State,
    summaryState: TripSummaryController.State,
    resolvedMedia: ResolvedSummaryMedia,
    chromeVisible: Boolean,
    onHeaderHeightMeasured: (Int) -> Unit,
    onBottomHeightMeasured: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onSeekUs: (Long) -> Unit,
    onOpenSummaryTools: () -> Unit,
) {
    val analytics = summaryState.activeAnalytics
    val timeline = reviewState.timeline
    val instantSample = remember(timeline, analytics, reviewState.currentJournalUs) {
        if (timeline != null && analytics != null) {
            TripSummaryEngine.sampleAt(timeline, analytics.elevation, reviewState.currentJournalUs)
        } else {
            null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp)
            .padding(top = OVERLAY_TOP_PAD_DP.dp, bottom = OVERLAY_BOT_PAD_DP.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(Modifier.onSizeChanged { onHeaderHeightMeasured(it.height) }) {
            SummaryHeaderBadges(
                manifestMode = reviewState.manifest?.mode ?: TripCaptureMode.RECORD_VIDEO,
                analytics = analytics,
                filterStatsToRange = summaryState.filterStatsToRange,
                resolvedMedia = resolvedMedia,
            )
        }

        Column(
            modifier = Modifier.onSizeChanged { onBottomHeightMeasured(it.height) },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            summaryState.exportProgress?.takeIf { it.isRunning }?.let { activeExp ->
                SummaryCompactChip(
                    label = activeExp.label,
                    value = "${activeExp.percent}%",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (analytics != null) {
                SummaryPrimaryStatsGrid(analytics, summaryState.config.primaryMetrics)
                SummaryMotoSecondaryRow(analytics, summaryState.config.secondaryMetrics)
            }
            if (chromeVisible) {
                SummaryTimelineCard(
                    reviewState = reviewState,
                    summaryState = summaryState,
                    analytics = analytics,
                    instantSample = instantSample,
                    onTogglePlay = onTogglePlay,
                    onSeekUs = onSeekUs,
                    onOpenSummaryTools = onOpenSummaryTools,
                )
            }
        }
    }
}

@Composable
private fun SummaryHeaderBadges(
    manifestMode: TripCaptureMode,
    analytics: TripAnalytics?,
    filterStatsToRange: Boolean,
    resolvedMedia: ResolvedSummaryMedia,
) {
    val blackout = LocalTilePalette.current.blackout
    val connected = LocalTilePalette.current.connected
    val badgeShape = RoundedCornerShape(12.dp)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val modeText = if (manifestMode == TripCaptureMode.LOG_ONLY) "LOGGED TRIP" else "RECORDED TRIP"
            Box(
                Modifier
                    .background(connected.copy(alpha = 0.24f), badgeShape)
                    .border(1.dp, connected.copy(alpha = 0.65f), badgeShape),
            ) {
                Text(
                    text = modeText,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
            resolvedMedia.primaryLabel?.let { mediaLabel ->
                Box(
                    Modifier
                        .background(blackout.copy(alpha = CARD_ALPHA), badgeShape)
                        .border(1.dp, Color.White.copy(alpha = BORDER_ALPHA), badgeShape),
                ) {
                    Text(
                        text = mediaLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
        }
        val scopePrefix = if (filterStatsToRange && analytics != null) {
            "Selected range (${TripFormat.durationUs(analytics.windowStartUs)}–" +
                "${TripFormat.durationUs(analytics.windowEndUs)})"
        } else {
            "Full trip · ${TripFormat.durationUs(analytics?.totalDurationUs)}"
        }
        val altSource = analytics?.elevation?.source?.label ?: "Telemetry"
        Text(
            text = "$scopePrefix · Altitude: $altSource",
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = SUBTLE_TEXT_ALPHA),
        )
    }
}

@Composable
private fun SummaryPrimaryStatsGrid(
    analytics: TripAnalytics,
    slots: List<SummaryStatMetric>,
) {
    val normalized = TripSummaryConfig.normalizeSlots(
        slots,
        TripSummaryConfig.PRIMARY_SLOT_COUNT,
        TripSummaryConfig.DEFAULT_PRIMARY_METRICS,
    )
    val row1 = normalized.subList(0, PRIMARY_ROW_COLS).filter { it != SummaryStatMetric.NONE }
    val row2 = normalized.subList(PRIMARY_ROW_COLS, TripSummaryConfig.PRIMARY_SLOT_COUNT)
        .filter { it != SummaryStatMetric.NONE }
    if (row1.isEmpty() && row2.isEmpty()) return

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (row1.isNotEmpty()) {
            SummaryPrimaryStatsRow(analytics, row1)
        }
        if (row2.isNotEmpty()) {
            SummaryPrimaryStatsRow(analytics, row2)
        }
    }
}

@Composable
private fun SummaryPrimaryStatsRow(
    analytics: TripAnalytics,
    rowMetrics: List<SummaryStatMetric>,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (metric in rowMetrics) {
            val formatted = metric.format(analytics)
            SummaryMetricTile(
                label = formatted.label,
                value = formatted.value,
                subtitle = formatted.subtitle,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SummaryMotoSecondaryRow(
    analytics: TripAnalytics,
    slots: List<SummaryStatMetric>,
) {
    val normalized = TripSummaryConfig.normalizeSlots(
        slots,
        TripSummaryConfig.SECONDARY_SLOT_COUNT,
        TripSummaryConfig.DEFAULT_SECONDARY_METRICS,
    )
    val chips = normalized.mapIndexedNotNull { idx, metric ->
        if (metric == SummaryStatMetric.NONE) {
            null
        } else {
            val stat = metric.format(analytics)
            val isDefaultSlot = metric == TripSummaryConfig.DEFAULT_SECONDARY_METRICS.getOrNull(idx)
            if (stat.hasData || !isDefaultSlot) stat else null
        }
    }
    if (chips.isEmpty()) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (chip in chips) {
            SummaryCompactChip(label = chip.label, value = chip.compactValue, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun SummaryMetricTile(
    label: String,
    value: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    val blackout = LocalTilePalette.current.blackout
    val tileShape = RoundedCornerShape(14.dp)
    Box(
        modifier = modifier
            .background(blackout.copy(alpha = CARD_ALPHA), tileShape)
            .border(1.dp, Color.White.copy(alpha = BORDER_ALPHA), tileShape),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = SUBTLE_TEXT_ALPHA))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.merge(NumberStyle),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.merge(NumberStyle),
                color = Color.White.copy(alpha = SUBTLE_TEXT_ALPHA),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SummaryCompactChip(label: String, value: String, modifier: Modifier = Modifier) {
    val blackout = LocalTilePalette.current.blackout
    val chipShape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .background(blackout.copy(alpha = CARD_ALPHA), chipShape)
            .border(1.dp, Color.White.copy(alpha = BORDER_ALPHA), chipShape),
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = SUBTLE_TEXT_ALPHA))
            Spacer(Modifier.width(4.dp))
            Text(value, style = MaterialTheme.typography.bodySmall.merge(NumberStyle), color = Color.White)
        }
    }
}

@Suppress("LongParameterList") // interactive bottom timeline card with play button, instant readout, and canvas
@Composable
private fun SummaryTimelineCard(
    reviewState: TripReviewController.State,
    summaryState: TripSummaryController.State,
    analytics: TripAnalytics?,
    instantSample: SummaryInstantSample?,
    onTogglePlay: () -> Unit,
    onSeekUs: (Long) -> Unit,
    onOpenSummaryTools: () -> Unit,
) {
    val blackout = LocalTilePalette.current.blackout
    val durationUs = max(reviewState.durationUs, summaryState.totalDurationUs).coerceAtLeast(1L)

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = blackout.copy(alpha = TIMELINE_CARD_ALPHA),
        border = BorderStroke(1.dp, Color.White.copy(alpha = BORDER_ALPHA)),
    ) {
        Column(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onTogglePlay, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = if (reviewState.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = if (reviewState.isPlaying) "Pause" else "Play",
                            tint = Color.White,
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = formatInstantReadout(reviewState.positionUs, instantSample),
                        style = MaterialTheme.typography.bodySmall.merge(NumberStyle),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Surface(
                    onClick = onOpenSummaryTools,
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primary,
                ) {
                    Text(
                        text = "Media & Range",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            SummaryTimelineCanvas(
                points = summaryState.fullAnalytics?.chartPoints ?: analytics?.chartPoints.orEmpty(),
                mediaItems = summaryState.config.items,
                hasWholeTripPhoto = summaryState.config.wholeTripPhotoPath != null,
                positionUs = reviewState.positionUs,
                durationUs = durationUs,
                rangeStartUs = summaryState.rangeStartUs,
                rangeEndUs = summaryState.rangeEndUs,
                highlightRange = summaryState.filterStatsToRange,
                onSeekUs = onSeekUs,
            )
        }
    }
}

private fun formatInstantReadout(positionUs: Long, sample: SummaryInstantSample?): String {
    val parts = ArrayList<String>(READOUT_CAPACITY)
    parts += TripFormat.durationUs(positionUs)
    sample?.effectiveSpeedKmh?.let { parts += String.format(Locale.ROOT, "%.0f km/h", it) }
    sample?.altitudeM?.let { parts += String.format(Locale.ROOT, "%.0f m", it) }
    sample?.rpm?.takeIf { it > 0 }?.let { parts += "$it rpm" }
    return parts.joinToString(" · ")
}

private class TimelineRangeSpec(
    val startUs: Long,
    val endUs: Long,
    val highlight: Boolean,
)

@Suppress("LongParameterList") // scrubbable speed + altitude + Approach A media timeline canvas
@Composable
private fun SummaryTimelineCanvas(
    points: List<SummaryInstantSample>,
    mediaItems: List<SummaryMediaItem>,
    hasWholeTripPhoto: Boolean,
    positionUs: Long,
    durationUs: Long,
    rangeStartUs: Long,
    rangeEndUs: Long,
    highlightRange: Boolean,
    onSeekUs: (Long) -> Unit,
) {
    val speedColor = MaterialTheme.colorScheme.primary
    val altColor = LocalTilePalette.current.connected
    val videoSpanColor = MaterialTheme.colorScheme.tertiary
    val latestDur by rememberUpdatedState(durationUs.coerceAtLeast(1L))
    val latestSeek by rememberUpdatedState(onSeekUs)

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(92.dp)
            .clip(RoundedCornerShape(8.dp))
            .testTag(SUMMARY_TIMELINE_TAG)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    latestSeek((frac * latestDur).toLong())
                }
            }
            .pointerInput(Unit) {
                detectDragGestures { change, _ ->
                    change.consume()
                    val frac = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    latestSeek((frac * latestDur).toLong())
                }
            },
    ) {
        val chartH = size.height * CHART_HEIGHT_FRACTION
        val stripTop = size.height * STRIP_TOP_FRACTION
        val stripH = size.height - stripTop
        val rangeSpec = TimelineRangeSpec(rangeStartUs, rangeEndUs, highlightRange)
        drawRangeBand(durationUs, rangeSpec, chartH, altColor)
        drawAltitudeAndSpeedCurves(points, durationUs, chartH, altColor, speedColor)
        drawMediaTrackStrip(mediaItems, hasWholeTripPhoto, durationUs, stripTop, stripH, altColor, videoSpanColor)
        val playX = ((positionUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f)) * size.width
        drawLine(Color.White, Offset(playX, 0f), Offset(playX, size.height), strokeWidth = 2.dp.toPx())
    }
}

private fun DrawScope.drawRangeBand(
    durationUs: Long,
    spec: TimelineRangeSpec,
    chartH: Float,
    accent: Color,
) {
    val sx = (spec.startUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f) * size.width
    val ex = (spec.endUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f) * size.width
    val w = max(MIN_RANGE_BAND_PX, ex - sx)
    val fillColor = if (spec.highlight) {
        accent.copy(alpha = RANGE_ACTIVE_FILL_ALPHA)
    } else {
        Color.White.copy(alpha = RANGE_IDLE_FILL_ALPHA)
    }
    val strokeColor = if (spec.highlight) {
        accent.copy(alpha = RANGE_ACTIVE_STROKE_ALPHA)
    } else {
        Color.White.copy(alpha = RANGE_IDLE_STROKE_ALPHA)
    }
    drawRect(color = fillColor, topLeft = Offset(sx, 0f), size = Size(w, chartH))
    drawRect(color = strokeColor, topLeft = Offset(sx, 0f), size = Size(w, chartH), style = Stroke(1.dp.toPx()))
}

private fun DrawScope.drawAltitudeAndSpeedCurves(
    points: List<SummaryInstantSample>,
    durationUs: Long,
    chartH: Float,
    altColor: Color,
    speedColor: Color,
) {
    if (points.size < 2) return
    val alts = points.mapNotNull { it.altitudeM }
    if (alts.size >= 2) {
        val minA = alts.min()
        val spanA = (alts.max() - minA).coerceAtLeast(MIN_ALT_SPAN_M)
        val area = Path()
        val line = Path()
        var started = false
        for (pt in points) {
            val a = pt.altitudeM ?: continue
            val x = (pt.tUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f) * size.width
            val normA = ((a - minA) / spanA).toFloat().coerceIn(0f, 1f)
            val y = chartH - (normA * (chartH * ALT_PLOT_SCALE) + chartH * ALT_PLOT_BASE)
            if (!started) {
                area.moveTo(x, chartH)
                area.lineTo(x, y)
                line.moveTo(x, y)
                started = true
            } else {
                area.lineTo(x, y)
                line.lineTo(x, y)
            }
        }
        area.lineTo(size.width, chartH)
        area.close()
        drawPath(area, altColor.copy(alpha = ALT_AREA_ALPHA))
        drawPath(line, altColor, style = Stroke(width = 1.5.dp.toPx()))
    }

    val maxSpd = (points.mapNotNull { it.effectiveSpeedKmh }.maxOrNull() ?: DEFAULT_MAX_SPEED_KMH)
        .coerceAtLeast(MIN_MAX_SPEED_KMH)
    val spdPath = Path()
    var spdStarted = false
    for (pt in points) {
        val spd = pt.effectiveSpeedKmh ?: continue
        val x = (pt.tUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f) * size.width
        val normS = (spd / maxSpd).toFloat().coerceIn(0f, 1f)
        val y = chartH - (normS * (chartH * SPEED_PLOT_SCALE) + chartH * SPEED_PLOT_BASE)
        if (!spdStarted) {
            spdPath.moveTo(x, y)
            spdStarted = true
        } else {
            spdPath.lineTo(x, y)
        }
    }
    if (spdStarted) drawPath(spdPath, speedColor, style = Stroke(width = 2.dp.toPx()))
}

@Suppress("LongParameterList") // Approach A bottom media track visualizer for point pins and range spans
private fun DrawScope.drawMediaTrackStrip(
    mediaItems: List<SummaryMediaItem>,
    hasWholeTripPhoto: Boolean,
    durationUs: Long,
    stripTop: Float,
    stripH: Float,
    pinColor: Color,
    rangeColor: Color,
) {
    val bgAlpha = if (hasWholeTripPhoto) STRIP_BG_WITH_PHOTO_ALPHA else STRIP_BG_EMPTY_ALPHA
    drawRect(color = Color.White.copy(alpha = bgAlpha), topLeft = Offset(0f, stripTop), size = Size(size.width, stripH))
    val barH = (stripH - STRIP_PAD_TOTAL_PX).coerceAtLeast(MIN_STRIP_BAR_H_PX)
    for (item in mediaItems) {
        if (item.placement == SummaryPlacementKind.RANGE) {
            val sx = (item.startUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f) * size.width
            val ex = (item.endUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f) * size.width
            val barColor = if (item.kind == SummaryMediaKind.VIDEO) rangeColor else pinColor
            drawRect(
                color = barColor.copy(alpha = RANGE_BAR_ALPHA),
                topLeft = Offset(sx, stripTop + STRIP_PAD_PX),
                size = Size(max(MIN_RANGE_BAR_W_PX, ex - sx), barH),
            )
        } else {
            val px = (item.atUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f) * size.width
            val radW = (item.radiusUs.toFloat() / durationUs.toFloat()).coerceIn(0f, MAX_PIN_RADIUS_FRAC) * size.width
            drawRect(
                color = pinColor.copy(alpha = PIN_HALO_ALPHA),
                topLeft = Offset((px - radW).coerceAtLeast(0f), stripTop + STRIP_PAD_PX),
                size = Size((radW * STRIP_PAD_PX).coerceAtLeast(MIN_PIN_HALO_W_PX), barH),
            )
            drawCircle(
                color = pinColor,
                radius = (stripH * PIN_DOT_RADIUS_FRAC).coerceAtLeast(MIN_PIN_DOT_PX),
                center = Offset(px, stripTop + stripH * HALF_F),
            )
        }
    }
}
