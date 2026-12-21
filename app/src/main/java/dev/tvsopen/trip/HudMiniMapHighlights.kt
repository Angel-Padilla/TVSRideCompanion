package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Draws georeferenced [MapHighlightPoint] anchor markers and collision-avoided
 * callout pills on both 2D top-down and 3D inclined mini-maps.
 */
internal object HudMiniMapHighlights {
    private const val HALF = 0.5f
    private const val DOT_RADIUS_RATIO = 0.017f
    private const val MIN_DOT_RADIUS_PX = 3.5f
    private const val HALO_MULTIPLIER = 2.0f
    private const val TEXT_SIZE_RATIO = 0.036f
    private const val MIN_TEXT_PX = 9.5f
    private const val MAX_TEXT_PX = 24f
    private const val PILL_HPAD_FACTOR = 0.55f
    private const val PILL_VPAD_FACTOR = 0.34f
    private const val PILL_OFFSET_Y_FACTOR = 0.85f
    private const val EDGE_INSET_PX = 6f
    private const val STROKE_WIDTH_PX = 1.5f
    private const val HALO_ALPHA = 0.36f
    private const val MAX_STACK_TRIES = 4
    private const val STACK_STEP_FACTOR = 1.18f

    private const val COLOR_PILL_BG = 0xD90B0E14.toInt()
    private const val COLOR_TEXT_WHITE = 0xFFFFFFFF.toInt()
    private const val COLOR_DOT_OUTLINE = 0xFF0B0E14.toInt()

    private data class ProjectedPin(
        val point: MapHighlightPoint,
        val screenX: Float,
        val screenY: Float,
    )

    @Suppress("LongParameterList") // projects enabled highlight points to screen space and draws badges
    fun draw(
        canvas: Canvas,
        w: Float,
        h: Float,
        shortSide: Float,
        highlights: List<MapHighlightPoint>,
        enabledKinds: Set<MapHighlightKind>,
        projectScreen: (MapHighlightPoint) -> Pair<Float, Float>?,
    ) {
        if (enabledKinds.isEmpty() || highlights.isEmpty()) return
        val halfW = w * HALF
        val halfH = h * HALF
        val visible = ArrayList<ProjectedPin>(enabledKinds.size)
        for (hp in highlights) {
            if (hp.kind in enabledKinds) {
                val projected = projectScreen(hp)
                if (projected != null && projected.first in -halfW..halfW && projected.second in -halfH..halfH) {
                    visible += ProjectedPin(hp, projected.first, projected.second)
                }
            }
        }
        if (visible.isEmpty()) return

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = STROKE_WIDTH_PX
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            color = COLOR_TEXT_WHITE
            textSize = (shortSide * TEXT_SIZE_RATIO).coerceIn(MIN_TEXT_PX, MAX_TEXT_PX)
        }
        val dotRadius = max(MIN_DOT_RADIUS_PX, shortSide * DOT_RADIUS_RATIO)
        val placedBoxes = ArrayList<RectF>(visible.size)
        val scratch = RectF()

        for (pin in visible) {
            val accent = pin.point.kind.accentArgb
            fillPaint.color = HudCanvasRenderer.scaleColorAlpha(accent, HALO_ALPHA)
            canvas.drawCircle(pin.screenX, pin.screenY, dotRadius * HALO_MULTIPLIER, fillPaint)
            fillPaint.color = accent
            canvas.drawCircle(pin.screenX, pin.screenY, dotRadius, fillPaint)
            strokePaint.color = COLOR_DOT_OUTLINE
            canvas.drawCircle(pin.screenX, pin.screenY, dotRadius, strokePaint)
        }

        for (pin in visible) {
            drawCalloutPill(
                canvas = canvas,
                pin = pin,
                halfW = halfW,
                halfH = halfH,
                dotRadius = dotRadius,
                fillPaint = fillPaint,
                strokePaint = strokePaint,
                textPaint = textPaint,
                placedBoxes = placedBoxes,
                scratch = scratch,
            )
        }
    }

    @Suppress("LongParameterList") // places and renders a non-overlapping frosted badge for one highlight point
    private fun drawCalloutPill(
        canvas: Canvas,
        pin: ProjectedPin,
        halfW: Float,
        halfH: Float,
        dotRadius: Float,
        fillPaint: Paint,
        strokePaint: Paint,
        textPaint: Paint,
        placedBoxes: MutableList<RectF>,
        scratch: RectF,
    ) {
        val label = pin.point.badgeText
        val ts = textPaint.textSize
        val hPad = ts * PILL_HPAD_FACTOR
        val vPad = ts * PILL_VPAD_FACTOR
        val pillW = min(halfW * 2f - EDGE_INSET_PX * 2f, textPaint.measureText(label) + hPad * 2f)
        val pillH = ts + vPad * 2f
        val minLeft = -halfW + EDGE_INSET_PX
        val maxLeft = max(minLeft, halfW - EDGE_INSET_PX - pillW)
        val left = (pin.screenX - pillW * HALF).coerceIn(minLeft, maxLeft)

        val baseTop = pin.screenY - dotRadius - pillH - dotRadius * PILL_OFFSET_Y_FACTOR
        val top = resolveNonOverlappingTop(left, baseTop, pillW, pillH, halfH, placedBoxes)
        scratch.set(left, top, left + pillW, top + pillH)
        placedBoxes += RectF(scratch)

        val corner = pillH * HALF
        fillPaint.color = COLOR_PILL_BG
        canvas.drawRoundRect(scratch, corner, corner, fillPaint)
        strokePaint.color = pin.point.kind.accentArgb
        canvas.drawRoundRect(scratch, corner, corner, strokePaint)

        val textBase = scratch.centerY() - (textPaint.ascent() + textPaint.descent()) * HALF
        canvas.drawText(label, scratch.left + hPad, textBase, textPaint)
    }

    @Suppress("LongParameterList") // nudges callout vertically if another highlight pill occupies the same band
    private fun resolveNonOverlappingTop(
        left: Float,
        preferredTop: Float,
        pillW: Float,
        pillH: Float,
        halfH: Float,
        placed: List<RectF>,
    ): Float {
        val minTop = -halfH + EDGE_INSET_PX
        val maxTop = max(minTop, halfH - EDGE_INSET_PX - pillH)
        var candidate = preferredTop.coerceIn(minTop, maxTop)
        val step = pillH * STACK_STEP_FACTOR
        for (attempt in 1..MAX_STACK_TRIES) {
            val overlaps = placed.any { box ->
                left < box.right && left + pillW > box.left &&
                    candidate < box.bottom && candidate + pillH > box.top
            }
            if (!overlaps) break
            val dir = if (attempt % 2 == 1) -1f else 1f
            val mag = ((attempt + 1) / 2).toFloat()
            val shifted = preferredTop + dir * mag * step
            candidate = if (abs(shifted) <= halfH) shifted.coerceIn(minTop, maxTop) else candidate
        }
        return candidate
    }
}
