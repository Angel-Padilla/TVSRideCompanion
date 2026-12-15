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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.tvsopen.ui.theme.LocalTilePalette
import kotlin.math.roundToInt

internal const val CAPTURE_SETTINGS_BUTTON_TAG = "capture_settings_button"
internal const val CAPTURE_SETTINGS_SCRIM_TAG = "capture_settings_scrim"
internal const val CAPTURE_SETTINGS_DRAWER_TAG = "capture_settings_drawer"

private const val DRAWER_ANIM_MS = 220
private const val DRAWER_WIDTH_FRACTION = 0.88f
private const val SCRIM_MAX_ALPHA = 0.45f
private const val DISMISS_DRAG_FRACTION = 0.22f
private const val HIDDEN_EPSILON = 0.999f
private val DRAWER_MAX_WIDTH: Dp = 360.dp

/**
 * Right-anchored slide-in drawer for Trip Record capture settings and live link
 * diagnostics. Displaces smoothly into view over the full-screen camera preview
 * and closes via outside tap, rightward drag, the close button, or system Back.
 */
@Composable
internal fun CaptureSettingsDrawer(
    open: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    var widthPx by remember { mutableIntStateOf(0) }

    val hiddenFraction by animateFloatAsState(
        targetValue = if (open) 0f else 1f,
        animationSpec = tween(durationMillis = DRAWER_ANIM_MS),
        label = "captureSettingsDrawerHidden",
    )

    val fullyHidden = !open && hiddenFraction >= HIDDEN_EPSILON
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
    val scrimAlpha = SCRIM_MAX_ALPHA * (1f - effectiveFraction)

    Box(modifier = modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(LocalTilePalette.current.blackout.copy(alpha = scrimAlpha))
                .testTag(CAPTURE_SETTINGS_SCRIM_TAG)
                .pointerInput(open) {
                    if (open) {
                        detectTapGestures { currentOnDismiss() }
                    }
                },
        )
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .drawerWidth(fraction = DRAWER_WIDTH_FRACTION, maxWidth = DRAWER_MAX_WIDTH)
                .fillMaxHeight()
                .onSizeChanged { widthPx = it.width }
                .testTag(CAPTURE_SETTINGS_DRAWER_TAG)
                .pointerInput(open) {
                    if (!open) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (widthPx > 0 && dragOffsetPx >= widthPx * DISMISS_DRAG_FRACTION) {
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
            DrawerSurface(onDismiss = onDismiss, content = content)
        }
    }
}

@Composable
private fun DrawerSurface(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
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
                    .padding(start = 8.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Capture settings",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close settings",
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content,
                )
            }
        }
    }
}

private fun Modifier.drawerWidth(fraction: Float, maxWidth: Dp): Modifier =
    layout { measurable, constraints ->
        val fractionPx = (constraints.maxWidth * fraction).roundToInt()
        val targetWidth = minOf(fractionPx, maxWidth.roundToPx())
            .coerceIn(constraints.minWidth, constraints.maxWidth)
        val placeable = measurable.measure(
            constraints.copy(minWidth = targetWidth, maxWidth = targetWidth),
        )
        layout(placeable.width, placeable.height) {
            placeable.placeRelative(0, 0)
        }
    }
