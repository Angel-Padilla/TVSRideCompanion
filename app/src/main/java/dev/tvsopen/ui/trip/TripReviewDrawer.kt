package dev.tvsopen.ui.trip

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.tvsopen.ui.theme.LocalTilePalette
import kotlin.math.roundToInt

internal const val REVIEW_ELEMENT_DRAWER_TAG = "review_element_drawer"
internal const val REVIEW_ELEMENT_SCRIM_TAG = "review_element_scrim"
internal const val REVIEW_ELEMENTS_BUTTON_TAG = "review_added_elements_button"
internal const val REVIEW_ELEMENTS_DRAWER_TAG = "review_added_elements_drawer"
internal const val REVIEW_ELEMENTS_SCRIM_TAG = "review_added_elements_scrim"
internal const val REVIEW_TOOLS_BUTTON_TAG = "review_tools_button"
internal const val REVIEW_TOOLS_DRAWER_TAG = "review_tools_drawer"
internal const val REVIEW_TOOLS_SCRIM_TAG = "review_tools_scrim"
internal const val REVIEW_ADD_BUTTON_TAG = "review_add_element_button"
internal const val REVIEW_ADD_DRAWER_TAG = "review_add_element_drawer"
internal const val REVIEW_ADD_SCRIM_TAG = "review_add_element_scrim"
internal const val REVIEW_PACKS_BUTTON_TAG = "review_design_packs_button"
internal const val REVIEW_PACKS_DRAWER_TAG = "review_design_packs_drawer"
internal const val REVIEW_PACKS_SCRIM_TAG = "review_design_packs_scrim"
internal const val REVIEW_SHARE_BUTTON_TAG = "review_share_button"
internal const val REVIEW_SHARE_DRAWER_TAG = "review_share_drawer"
internal const val REVIEW_SHARE_SCRIM_TAG = "review_share_scrim"
internal const val REVIEW_EDIT_PILL_TAG = "review_edit_element_pill"
internal const val REVIEW_LOST_FRAME_SWITCH_TAG = "review_lost_frame_switch"
internal const val REVIEW_SCRUBBER_TAG = "review_scrubber_bar"
internal const val REVIEW_STAGE_TAG = "review_video_stage"

internal enum class ReviewDrawer {
    NONE,
    ELEMENT_OPTIONS,
    ADDED_ELEMENTS,
    ADD_ELEMENT,
    DESIGN_PACKS,
    TOOLS,
    SUMMARY_TOOLS,
    SHARE,
}

private const val REVIEW_DRAWER_ANIM_MS = 220
private const val REVIEW_DRAWER_WIDTH_FRACTION = 0.88f
private const val REVIEW_SCRIM_MAX_ALPHA = 0.45f
private const val REVIEW_DISMISS_DRAG_FRACTION = 0.22f
private const val REVIEW_HIDDEN_EPSILON = 0.999f
private val REVIEW_DRAWER_MAX_WIDTH: Dp = 384.dp
private val REVIEW_DRAWER_LANDSCAPE_MAX_WIDTH: Dp = 468.dp
private val LANDSCAPE_STAGE_THRESHOLD: Dp = 600.dp
private val COMPACT_DRAWER_HEIGHT: Dp = 460.dp

/**
 * Right-anchored slide-in drawer for the full-screen Trip Review editor.
 *
 * Used both for per-element HUD options (sliding in automatically when an
 * element is selected on the video) and for clip-level Review & Export tools.
 * Closes on outside scrim tap, rightward drag, the Close button, or system Back.
 */
@Suppress("LongParameterList") // reusable right-hand slide-in drawer with optional inner scroll container
@Composable
internal fun ReviewSideDrawer(
    open: Boolean,
    title: String,
    drawerTag: String,
    scrimTag: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    scrollableContent: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    var widthPx by remember { mutableIntStateOf(0) }

    val hiddenFraction by animateFloatAsState(
        targetValue = if (open) 0f else 1f,
        animationSpec = tween(durationMillis = REVIEW_DRAWER_ANIM_MS),
        label = "reviewSideDrawerHidden",
    )

    val fullyHidden = !open && hiddenFraction >= REVIEW_HIDDEN_EPSILON
    LaunchedEffect(open, fullyHidden) {
        if (open || fullyHidden) {
            dragOffsetPx = 0f
        }
    }

    BackHandler(enabled = open, onBack = onDismiss)

    if (fullyHidden) {
        return
    }

    val dragFraction = if (widthPx > 0) (dragOffsetPx / widthPx).coerceIn(0f, 1f) else 0f
    val effectiveFraction = (hiddenFraction + (1f - hiddenFraction) * dragFraction).coerceIn(0f, 1f)
    val scrimAlpha = REVIEW_SCRIM_MAX_ALPHA * (1f - effectiveFraction)

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(LocalTilePalette.current.blackout.copy(alpha = scrimAlpha))
                .testTag(scrimTag)
                .pointerInput(open) {
                    if (open) {
                        detectTapGestures { currentOnDismiss() }
                    }
                },
        )
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .reviewDrawerWidth(fraction = REVIEW_DRAWER_WIDTH_FRACTION, maxWidth = REVIEW_DRAWER_MAX_WIDTH)
                .fillMaxHeight()
                .onSizeChanged { widthPx = it.width }
                .testTag(drawerTag)
                .pointerInput(open) {
                    if (!open) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (widthPx > 0 && dragOffsetPx >= widthPx * REVIEW_DISMISS_DRAG_FRACTION) {
                                currentOnDismiss()
                            } else {
                                dragOffsetPx = 0f
                            }
                        },
                        onDragCancel = { dragOffsetPx = 0f },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            dragOffsetPx = (dragOffsetPx + dragAmount).coerceAtLeast(0f)
                        },
                    )
                }
                .offset {
                    IntOffset((effectiveFraction * widthPx).roundToInt(), 0)
                },
        ) {
            ReviewDrawerSurface(
                title = title,
                scrollableContent = scrollableContent,
                onDismiss = onDismiss,
                content = content,
            )
        }
    }
}

@Composable
private fun ReviewDrawerSurface(
    title: String,
    scrollableContent: Boolean,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compactHeight = maxHeight < COMPACT_DRAWER_HEIGHT
            val topPad = if (compactHeight) 6.dp else 12.dp
            val bottomPad = if (compactHeight) 8.dp else 16.dp
            val headerGap = if (compactHeight) 4.dp else 8.dp
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .padding(start = 8.dp, end = 4.dp)
                        .width(4.dp)
                        .height(40.dp)
                        .background(
                            color = MaterialTheme.colorScheme.outline,
                            shape = RoundedCornerShape(2.dp),
                        ),
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(start = 8.dp, end = 16.dp, top = topPad, bottom = bottomPad),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onDismiss,
                            modifier = if (compactHeight) Modifier.size(36.dp) else Modifier,
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Close drawer",
                            )
                        }
                    }
                    Spacer(Modifier.height(headerGap))
                    val bodyModifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .let { base ->
                            if (scrollableContent) base.verticalScroll(rememberScrollState()) else base
                        }
                    Column(
                        modifier = bodyModifier,
                        verticalArrangement = Arrangement.spacedBy(if (compactHeight) 8.dp else 12.dp),
                        content = content,
                    )
                }
            }
        }
    }
}

private fun Modifier.reviewDrawerWidth(fraction: Float, maxWidth: Dp): Modifier =
    layout { measurable, constraints ->
        val capDp = if (constraints.maxWidth > LANDSCAPE_STAGE_THRESHOLD.roundToPx()) {
            REVIEW_DRAWER_LANDSCAPE_MAX_WIDTH
        } else {
            maxWidth
        }
        val fractionPx = (constraints.maxWidth * fraction).roundToInt()
        val targetWidth = minOf(fractionPx, capDp.roundToPx())
            .coerceIn(constraints.minWidth, constraints.maxWidth)
        val placeable = measurable.measure(
            constraints.copy(minWidth = targetWidth, maxWidth = targetWidth),
        )
        layout(placeable.width, placeable.height) {
            placeable.placeRelative(0, 0)
        }
    }
