package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Visual variants for linear numeric HUD bars ([dev.tvsopen.protocol.Presentation.BAR]). */
enum class BarStyle(val id: String, val label: String) {
    /** Smooth rounded capsule progress bar. */
    CONTINUOUS("continuous", "Solid"),

    /** Digital motorcycle LCD rev-bar with discrete rounded LED segments. */
    SEGMENTED("segmented", "Segments"),

    /** Graduated linear telemetry scale with major/minor tick marks and a cursor marker. */
    TICKS("ticks", "Scale"),
    ;

    companion object {
        fun fromIdOrName(raw: String?): BarStyle {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: CONTINUOUS
        }
    }
}

/** Fill and scale orientation for linear numeric HUD bars. */
enum class BarDirection(val id: String, val label: String, val isVertical: Boolean, val isReversed: Boolean) {
    LEFT_TO_RIGHT("ltr", "Horiz →", isVertical = false, isReversed = false),
    RIGHT_TO_LEFT("rtl", "Horiz ←", isVertical = false, isReversed = true),
    BOTTOM_TO_TOP("btt", "Vert ↑", isVertical = true, isReversed = false),
    TOP_TO_BOTTOM("ttb", "Vert ↓", isVertical = true, isReversed = true),
    ;

    companion object {
        private val aliases = mapOf(
            "left_to_right" to LEFT_TO_RIGHT,
            "horizontal" to LEFT_TO_RIGHT,
            "right_to_left" to RIGHT_TO_LEFT,
            "bottom_to_top" to BOTTOM_TO_TOP,
            "vertical" to BOTTOM_TO_TOP,
            "top_to_bottom" to TOP_TO_BOTTOM,
        )

        fun fromIdOrName(raw: String?): BarDirection {
            val token = raw?.trim().orEmpty()
            val normalized = token.lowercase()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: aliases[normalized] ?: LEFT_TO_RIGHT
        }
    }
}

/** Resolved color and geometry palette for rendering a [BarStyle] track. */
internal data class BarPalette(
    val trackArgb: Int = HudCanvasRenderer.COLOR_GAUGE_TRACK,
    val accentArgb: Int = HudCanvasRenderer.COLOR_PRIMARY_ACCENT,
    val redlineArgb: Int = HudCanvasRenderer.COLOR_REDLINE,
    val tickMajorArgb: Int = HudCanvasRenderer.COLOR_LABEL,
    val redlineFraction: Float = DEFAULT_BAR_REDLINE_FRACTION,
    val segmentCount: Int = DEFAULT_SEGMENT_COUNT,
) {
    fun activeColor(fraction: Float): Int =
        if (fraction >= redlineFraction) redlineArgb else accentArgb

    companion object {
        const val DEFAULT_BAR_REDLINE_FRACTION = 0.85f
        const val DEFAULT_SEGMENT_COUNT = 16
    }
}

/**
 * Multi-style horizontal and vertical numeric bar renderer shared by interactive
 * Review preview and Media3 MP4 export.
 *
 * Supports all four cardinal fill directions ([BarDirection]) across [BarStyle.CONTINUOUS],
 * [BarStyle.SEGMENTED], and [BarStyle.TICKS], plus custom [HudElementTheme] typography,
 * palette overrides, and custom intra-element layout positioning.
 */
@Suppress("TooManyFunctions") // cohesive 4-direction x 3-style linear bar renderer
internal class HudBarRenderer {
    private val areaBounds = RectF()
    private val barRect = RectF()
    private val fillRect = RectF()
    private val clipPath = Path()

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudCanvasRenderer.COLOR_LABEL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudCanvasRenderer.COLOR_VALUE
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.RIGHT
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudCanvasRenderer.COLOR_LABEL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        textAlign = Paint.Align.RIGHT
    }

    @Suppress("LongParameterList") // passes canvas, bounds, reading, style, direction, colors, and optional pack theme
    fun draw(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        style: BarStyle = BarStyle.CONTINUOUS,
        direction: BarDirection = BarDirection.LEFT_TO_RIGHT,
        textStyle: HudTextStyle = HudTextStyle(),
        palette: BarPalette = BarPalette(),
        customTrackBounds: RectF? = null,
        drawBuiltInText: Boolean = true,
        typefaces: HudResolvedTypefaces? = null,
    ) {
        if (w < MIN_BAR_DRAW_PX || h < MIN_BAR_DRAW_PX) return
        applyBaseTextStyle(textStyle, typefaces)
        val fraction = reading.gaugeFraction?.takeIf(Float::isFinite)?.coerceIn(0f, 1f)

        if (customTrackBounds != null) {
            areaBounds.set(customTrackBounds)
        } else if (!drawBuiltInText) {
            val padX = w * BAR_PAD_X_FRACTION
            val padY = h * BAR_PAD_Y_FRACTION
            areaBounds.set(-w * HALF + padX, -h * HALF + padY, w * HALF - padX, h * HALF - padY)
        } else if (direction.isVertical) {
            layoutVerticalTextAndArea(canvas, w, h, reading, typefaces)
        } else {
            drawHorizontalHeader(canvas, w, h, reading, typefaces)
        }

        if (direction.isVertical) {
            drawVerticalTrack(canvas, w, style, direction.isReversed, fraction, palette)
        } else {
            drawHorizontalTrack(canvas, w, h, style, direction.isReversed, fraction, palette)
        }
    }

    private fun applyBaseTextStyle(textStyle: HudTextStyle, typefaces: HudResolvedTypefaces?) {
        resetTextPaint(labelPaint, textStyle.textArgb, Typeface.SANS_SERIF, Typeface.BOLD, typefaces?.label)
        resetTextPaint(valuePaint, textStyle.valueArgb, Typeface.MONOSPACE, Typeface.BOLD, typefaces?.value)
        resetTextPaint(unitPaint, textStyle.unitArgb, Typeface.SANS_SERIF, Typeface.NORMAL, typefaces?.unit)
    }

    private fun drawHorizontalHeader(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        typefaces: HudResolvedTypefaces?,
    ) {
        val padX = w * BAR_PAD_X_FRACTION
        val padY = h * BAR_PAD_Y_FRACTION
        val left = -w * HALF + padX
        val right = w * HALF - padX
        val innerW = max(1f, right - left)

        val labelText = formatSlotCase(reading.label, typefaces?.label)
        val valueText = formatSlotCase(reading.valueText, typefaces?.value)
        val unit = formatSlotCase(reading.unitText.orEmpty(), typefaces?.unit)
        labelPaint.textAlign = Paint.Align.LEFT
        valuePaint.textAlign = Paint.Align.RIGHT
        unitPaint.textAlign = Paint.Align.RIGHT
        labelPaint.textSize = max(MIN_BAR_TEXT_PX, h * (typefaces?.label?.sizeFraction ?: BAR_LABEL_HEIGHT_FRACTION))
        valuePaint.textSize = max(MIN_BAR_TEXT_PX, h * (typefaces?.value?.sizeFraction ?: BAR_VALUE_HEIGHT_FRACTION))
        unitPaint.textSize = max(
            MIN_BAR_TEXT_PX,
            typefaces?.unit?.sizeFraction?.let { h * it } ?: (valuePaint.textSize * BAR_UNIT_TO_VALUE_RATIO),
        )

        val minGap = innerW * BAR_HEADER_GAP_FRACTION
        val unitGap = if (unit.isNotEmpty()) valuePaint.textSize * BAR_UNIT_GAP_RATIO else 0f
        val labelW = labelPaint.measureText(labelText)
        val readoutW = valuePaint.measureText(valueText) + unitGap + unitPaint.measureText(unit)
        val availTextW = max(1f, innerW - minGap)
        if (labelW + readoutW > availTextW && labelW + readoutW > 0f) {
            val scale = availTextW / (labelW + readoutW)
            labelPaint.textSize = max(MIN_BAR_TEXT_PX, labelPaint.textSize * scale)
            valuePaint.textSize = max(MIN_BAR_TEXT_PX, valuePaint.textSize * scale)
            unitPaint.textSize = max(MIN_BAR_TEXT_PX, unitPaint.textSize * scale)
        }

        val top = -h * HALF + padY
        val headerAscent = max(-labelPaint.ascent(), -valuePaint.ascent())
        val headerDescent = max(labelPaint.descent(), valuePaint.descent())
        val baseline = top + headerAscent
        drawStyledBarText(canvas, labelText, left, baseline, labelPaint, typefaces?.label)

        if (unit.isNotEmpty()) {
            drawStyledBarText(canvas, unit, right, baseline, unitPaint, typefaces?.unit)
            val scaledUnitGap = valuePaint.textSize * BAR_UNIT_GAP_RATIO
            val valueRight = right - unitPaint.measureText(unit) - scaledUnitGap
            drawStyledBarText(canvas, valueText, valueRight, baseline, valuePaint, typefaces?.value)
        } else {
            drawStyledBarText(canvas, valueText, right, baseline, valuePaint, typefaces?.value)
        }

        val areaTop = baseline + headerDescent + h * BAR_SECTION_GAP_FRACTION
        val areaBottom = max(areaTop + MIN_BAR_STROKE_PX, h * HALF - padY)
        areaBounds.set(left, areaTop, right, areaBottom)
    }

    private fun layoutVerticalTextAndArea(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        typefaces: HudResolvedTypefaces?,
    ) {
        val labelText = formatSlotCase(reading.label, typefaces?.label)
        val valueText = formatSlotCase(reading.valueText, typefaces?.value)
        val unitText = formatSlotCase(reading.unitText.orEmpty(), typefaces?.unit)
        if (w > h * WIDE_VERTICAL_ASPECT_THRESHOLD) {
            drawWideVerticalSideText(canvas, w, h, labelText, valueText, unitText, typefaces)
        } else {
            drawTallVerticalTowerText(canvas, w, h, labelText, valueText, unitText, typefaces)
        }
    }

    @Suppress("LongParameterList") // side-by-side label/value readout + right-hand vertical bar column
    private fun drawWideVerticalSideText(
        canvas: Canvas,
        w: Float,
        h: Float,
        labelText: String,
        valueText: String,
        unitText: String,
        typefaces: HudResolvedTypefaces?,
    ) {
        val padX = w * BAR_PAD_X_FRACTION
        val padY = h * BAR_PAD_Y_FRACTION
        val left = -w * HALF + padX
        val right = w * HALF - padX
        val innerW = max(1f, right - left)
        val barColW = max(MIN_BAR_STROKE_PX * 2f, innerW * WIDE_VERT_BAR_COL_FRACTION)
        val textMaxW = max(1f, innerW - barColW - innerW * BAR_HEADER_GAP_FRACTION)

        labelPaint.textAlign = Paint.Align.LEFT
        labelPaint.textSize = fitBarText(
            labelPaint,
            labelText,
            textMaxW,
            h * (typefaces?.label?.sizeFraction ?: WIDE_VERT_LABEL_H_FRACTION),
        )
        drawStyledBarText(
            canvas,
            labelText,
            left,
            -h * HALF + padY - labelPaint.ascent(),
            labelPaint,
            typefaces?.label,
        )

        valuePaint.textAlign = Paint.Align.LEFT
        val baseValSize = h * (typefaces?.value?.sizeFraction ?: WIDE_VERT_VALUE_H_FRACTION)
        valuePaint.textSize = max(MIN_BAR_TEXT_PX, baseValSize)
        unitPaint.textAlign = Paint.Align.LEFT
        unitPaint.textSize = max(
            MIN_BAR_TEXT_PX,
            typefaces?.unit?.sizeFraction?.let { h * it } ?: (baseValSize * BAR_UNIT_TO_VALUE_RATIO),
        )
        val gap = if (unitText.isNotEmpty()) valuePaint.textSize * BAR_UNIT_GAP_RATIO else 0f
        val combined = valuePaint.measureText(valueText) + gap + unitPaint.measureText(unitText)
        if (combined > textMaxW && combined > 0f) {
            val scale = textMaxW / combined
            valuePaint.textSize = max(MIN_BAR_TEXT_PX, valuePaint.textSize * scale)
            unitPaint.textSize = max(MIN_BAR_TEXT_PX, unitPaint.textSize * scale)
        }
        val valBaseline = h * HALF - padY - valuePaint.descent()
        drawStyledBarText(canvas, valueText, left, valBaseline, valuePaint, typefaces?.value)
        if (unitText.isNotEmpty()) {
            val unitX = left + valuePaint.measureText(valueText) + valuePaint.textSize * BAR_UNIT_GAP_RATIO
            drawStyledBarText(canvas, unitText, unitX, valBaseline, unitPaint, typefaces?.unit)
        }
        areaBounds.set(right - barColW, -h * HALF + padY, right, h * HALF - padY)
    }

    @Suppress("LongParameterList") // top label, center vertical bar tower, bottom value/unit readout
    private fun drawTallVerticalTowerText(
        canvas: Canvas,
        w: Float,
        h: Float,
        labelText: String,
        valueText: String,
        unitText: String,
        typefaces: HudResolvedTypefaces?,
    ) {
        val padX = w * BAR_PAD_X_FRACTION
        val padY = h * TALL_VERT_PAD_Y_FRACTION
        val innerW = max(1f, w - padX * 2f)
        val top = -h * HALF + padY
        val bottom = h * HALF - padY

        labelPaint.textAlign = Paint.Align.CENTER
        labelPaint.textSize = fitBarText(
            labelPaint,
            labelText,
            innerW,
            min(h * TALL_VERT_LABEL_H_FRACTION, w * TALL_VERT_LABEL_W_FRACTION),
        )
        val labelBaseline = top - labelPaint.ascent()
        drawStyledBarText(canvas, labelText, 0f, labelBaseline, labelPaint, typefaces?.label)

        val readout = if (unitText.isNotEmpty()) "$valueText $unitText" else valueText
        valuePaint.textAlign = Paint.Align.CENTER
        valuePaint.textSize = fitBarText(
            valuePaint,
            readout,
            innerW,
            min(h * TALL_VERT_VALUE_H_FRACTION, w * TALL_VERT_VALUE_W_FRACTION),
        )
        val valBaseline = bottom - valuePaint.descent()
        drawStyledBarText(canvas, readout, 0f, valBaseline, valuePaint, typefaces?.value)

        val areaTop = labelBaseline + labelPaint.descent() + h * TALL_VERT_GAP_FRACTION
        val maxAreaBottom = valBaseline + valuePaint.ascent() - h * TALL_VERT_GAP_FRACTION
        val areaBottom = max(areaTop + MIN_BAR_STROKE_PX, maxAreaBottom)
        areaBounds.set(-w * HALF + padX, areaTop, w * HALF - padX, areaBottom)
    }

    @Suppress("LongParameterList") // dispatches horizontal bar style with forward or reversed fill
    private fun drawHorizontalTrack(
        canvas: Canvas,
        w: Float,
        h: Float,
        style: BarStyle,
        reversed: Boolean,
        fraction: Float?,
        palette: BarPalette,
    ) {
        when (style) {
            BarStyle.CONTINUOUS -> drawHorizontalContinuous(canvas, h, reversed, fraction, palette)
            BarStyle.SEGMENTED -> drawHorizontalSegmented(canvas, h, reversed, fraction, palette)
            BarStyle.TICKS -> drawHorizontalTicks(canvas, w, reversed, fraction, palette)
        }
    }

    @Suppress("LongParameterList") // dispatches vertical bar style with bottom-up or top-down fill
    private fun drawVerticalTrack(
        canvas: Canvas,
        w: Float,
        style: BarStyle,
        reversed: Boolean,
        fraction: Float?,
        palette: BarPalette,
    ) {
        when (style) {
            BarStyle.CONTINUOUS -> drawVerticalContinuous(canvas, w, reversed, fraction, palette)
            BarStyle.SEGMENTED -> drawVerticalSegmented(canvas, w, reversed, fraction, palette)
            BarStyle.TICKS -> drawVerticalTicks(canvas, reversed, fraction, palette)
        }
    }

    private fun drawHorizontalContinuous(
        canvas: Canvas,
        h: Float,
        reversed: Boolean,
        fraction: Float?,
        palette: BarPalette,
    ) {
        val areaH = areaBounds.height()
        val innerW = max(1f, areaBounds.width())
        val barH = max(MIN_BAR_STROKE_PX, min(areaH * CONTINUOUS_THICKNESS_RATIO, h * CONTINUOUS_MAX_THICK_FRACTION))
        val cy = areaBounds.centerY()
        val radius = barH * HALF
        barRect.set(areaBounds.left, cy - radius, areaBounds.right, cy + radius)

        fillPaint.color = palette.trackArgb
        canvas.drawRoundRect(barRect, radius, radius, fillPaint)

        if (fraction != null && fraction > 0f) {
            val saveCount = canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(barRect, radius, radius, Path.Direction.CW)
            canvas.clipPath(clipPath)
            val fillSpan = innerW * fraction
            val fillRadius = min(radius, fillSpan * HALF)
            if (reversed) {
                fillRect.set(areaBounds.right - fillSpan, barRect.top, areaBounds.right, barRect.bottom)
            } else {
                fillRect.set(areaBounds.left, barRect.top, areaBounds.left + fillSpan, barRect.bottom)
            }
            fillPaint.color = palette.activeColor(fraction)
            canvas.drawRoundRect(fillRect, fillRadius, fillRadius, fillPaint)
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawVerticalContinuous(
        canvas: Canvas,
        w: Float,
        reversed: Boolean,
        fraction: Float?,
        palette: BarPalette,
    ) {
        val areaW = areaBounds.width()
        val innerH = max(1f, areaBounds.height())
        val barW = max(MIN_BAR_STROKE_PX, min(areaW * CONTINUOUS_THICKNESS_RATIO, w * VERT_MAX_THICK_FRACTION))
        val cx = areaBounds.centerX()
        val radius = barW * HALF
        barRect.set(cx - radius, areaBounds.top, cx + radius, areaBounds.bottom)

        fillPaint.color = palette.trackArgb
        canvas.drawRoundRect(barRect, radius, radius, fillPaint)

        if (fraction != null && fraction > 0f) {
            val saveCount = canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(barRect, radius, radius, Path.Direction.CW)
            canvas.clipPath(clipPath)
            val fillSpan = innerH * fraction
            val fillRadius = min(radius, fillSpan * HALF)
            if (reversed) {
                // Top -> Bottom
                fillRect.set(barRect.left, areaBounds.top, barRect.right, areaBounds.top + fillSpan)
            } else {
                // Bottom -> Top
                fillRect.set(barRect.left, areaBounds.bottom - fillSpan, barRect.right, areaBounds.bottom)
            }
            fillPaint.color = palette.activeColor(fraction)
            canvas.drawRoundRect(fillRect, fillRadius, fillRadius, fillPaint)
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawHorizontalSegmented(
        canvas: Canvas,
        h: Float,
        reversed: Boolean,
        fraction: Float?,
        palette: BarPalette,
    ) {
        val segCount = palette.segmentCount.coerceIn(MIN_SEGMENTS, MAX_SEGMENTS)
        val segGaps = (segCount - 1).coerceAtLeast(1)
        val areaH = areaBounds.height()
        val innerW = max(1f, areaBounds.width())
        val segH = max(MIN_BAR_STROKE_PX, min(areaH * SEGMENT_THICKNESS_RATIO, h * SEGMENT_MAX_THICK_FRACTION))
        val cy = areaBounds.centerY()
        val segTop = cy - segH * HALF
        val segBottom = cy + segH * HALF

        val maxTotalGap = innerW * SEGMENT_MAX_TOTAL_GAP_FRACTION
        val gap = min(maxTotalGap / segGaps, max(MIN_SEGMENT_GAP_PX, innerW * SEGMENT_GAP_FRACTION))
        val segW = max(1f, (innerW - gap * segGaps) / segCount)
        val corner = min(segW, segH) * SEGMENT_CORNER_RATIO
        val litCount = resolveLitSegments(fraction, segCount)

        for (step in 0 until segCount) {
            val posIdx = if (reversed) (segCount - 1 - step) else step
            val segLeft = areaBounds.left + posIdx * (segW + gap)
            barRect.set(segLeft, segTop, segLeft + segW, segBottom)
            val segUpperFraction = (step + 1).toFloat() / segCount
            fillPaint.color = when {
                step >= litCount -> palette.trackArgb
                segUpperFraction >= palette.redlineFraction -> palette.redlineArgb
                else -> palette.accentArgb
            }
            canvas.drawRoundRect(barRect, corner, corner, fillPaint)
        }
    }

    private fun drawVerticalSegmented(
        canvas: Canvas,
        w: Float,
        reversed: Boolean,
        fraction: Float?,
        palette: BarPalette,
    ) {
        val segCount = palette.segmentCount.coerceIn(MIN_SEGMENTS, MAX_SEGMENTS)
        val segGaps = (segCount - 1).coerceAtLeast(1)
        val areaW = areaBounds.width()
        val innerH = max(1f, areaBounds.height())
        val segW = max(MIN_BAR_STROKE_PX, min(areaW * SEGMENT_THICKNESS_RATIO, w * VERT_SEGMENT_MAX_W_FRACTION))
        val cx = areaBounds.centerX()
        val segLeft = cx - segW * HALF
        val segRight = cx + segW * HALF

        val maxTotalGap = innerH * SEGMENT_MAX_TOTAL_GAP_FRACTION
        val gap = min(maxTotalGap / segGaps, max(MIN_SEGMENT_GAP_PX, innerH * SEGMENT_GAP_FRACTION))
        val segH = max(1f, (innerH - gap * segGaps) / segCount)
        val corner = min(segW, segH) * SEGMENT_CORNER_RATIO
        val litCount = resolveLitSegments(fraction, segCount)

        for (step in 0 until segCount) {
            // step 0 is the origin segment: bottom when !reversed (Bottom -> Top), top when reversed (Top -> Bottom).
            val fromTopIdx = if (reversed) step else (segCount - 1 - step)
            val segTop = areaBounds.top + fromTopIdx * (segH + gap)
            barRect.set(segLeft, segTop, segRight, segTop + segH)
            val segUpperFraction = (step + 1).toFloat() / segCount
            fillPaint.color = when {
                step >= litCount -> palette.trackArgb
                segUpperFraction >= palette.redlineFraction -> palette.redlineArgb
                else -> palette.accentArgb
            }
            canvas.drawRoundRect(barRect, corner, corner, fillPaint)
        }
    }

    private fun drawHorizontalTicks(
        canvas: Canvas,
        w: Float,
        reversed: Boolean,
        fraction: Float?,
        palette: BarPalette,
    ) {
        val areaH = areaBounds.height()
        val innerW = max(1f, areaBounds.width())
        val trackH = max(MIN_BAR_STROKE_PX, areaH * TICKS_TRACK_RATIO)
        val trackBottom = areaBounds.bottom - areaH * TICKS_INSET_RATIO
        val trackTop = max(areaBounds.top + MIN_BAR_STROKE_PX, trackBottom - trackH)
        val trackRadius = (trackBottom - trackTop) * HALF

        val majorTickLen = areaH * TICKS_MAJOR_RATIO
        val minorTickLen = areaH * TICKS_MINOR_RATIO
        val majorStroke = max(MIN_TICK_PX, w * TICKS_MAJOR_STROKE_FRACTION)
        val minorStroke = max(MIN_TICK_PX, w * TICKS_MINOR_STROKE_FRACTION)

        for (i in 0..TICKS_SUBDIVISIONS) {
            val tickFrac = i.toFloat() / TICKS_SUBDIVISIONS
            val x = if (reversed) areaBounds.right - innerW * tickFrac else areaBounds.left + innerW * tickFrac
            val isMajor = i % 2 == 0
            val tickTop = max(areaBounds.top, trackTop - if (isMajor) majorTickLen else minorTickLen)
            tickPaint.strokeWidth = if (isMajor) majorStroke else minorStroke
            tickPaint.color = if (isMajor) palette.tickMajorArgb else palette.trackArgb
            canvas.drawLine(x, tickTop, x, trackTop, tickPaint)
        }

        barRect.set(areaBounds.left, trackTop, areaBounds.right, trackBottom)
        fillPaint.color = palette.trackArgb
        canvas.drawRoundRect(barRect, trackRadius, trackRadius, fillPaint)

        if (fraction != null) {
            val activeColor = palette.activeColor(fraction)
            val span = innerW * fraction
            if (fraction > 0f) {
                val fillRadius = min(trackRadius, span * HALF)
                if (reversed) {
                    fillRect.set(areaBounds.right - span, trackTop, areaBounds.right, trackBottom)
                } else {
                    fillRect.set(areaBounds.left, trackTop, areaBounds.left + span, trackBottom)
                }
                fillPaint.color = activeColor
                canvas.drawRoundRect(fillRect, fillRadius, fillRadius, fillPaint)
            }
            val markerW = max(MIN_BAR_STROKE_PX, w * TICKS_MARKER_FRACTION)
            val halfMarker = min(markerW * HALF, innerW * HALF)
            val rawX = if (reversed) areaBounds.right - span else areaBounds.left + span
            val markerX = rawX.coerceIn(areaBounds.left + halfMarker, areaBounds.right - halfMarker)
            val markerTop = max(areaBounds.top, trackTop - majorTickLen - areaH * TICKS_MARKER_OVERHANG_RATIO)
            val markerBottom = min(areaBounds.bottom, trackBottom + areaH * TICKS_MARKER_OVERHANG_RATIO)
            fillRect.set(markerX - halfMarker, markerTop, markerX + halfMarker, markerBottom)
            fillPaint.color = activeColor
            canvas.drawRoundRect(fillRect, halfMarker, halfMarker, fillPaint)
        }
    }

    private fun drawVerticalTicks(
        canvas: Canvas,
        reversed: Boolean,
        fraction: Float?,
        palette: BarPalette,
    ) {
        val areaW = areaBounds.width()
        val innerH = max(1f, areaBounds.height())
        val trackW = max(MIN_BAR_STROKE_PX, areaW * TICKS_TRACK_RATIO)
        val trackRight = areaBounds.right - areaW * TICKS_INSET_RATIO
        val trackLeft = max(areaBounds.left + MIN_BAR_STROKE_PX, trackRight - trackW)
        val trackRadius = (trackRight - trackLeft) * HALF

        val majorTickLen = areaW * TICKS_MAJOR_RATIO
        val minorTickLen = areaW * TICKS_MINOR_RATIO
        val majorStroke = max(MIN_TICK_PX, innerH * TICKS_MAJOR_STROKE_FRACTION)
        val minorStroke = max(MIN_TICK_PX, innerH * TICKS_MINOR_STROKE_FRACTION)

        for (i in 0..TICKS_SUBDIVISIONS) {
            val tickFrac = i.toFloat() / TICKS_SUBDIVISIONS
            val y = if (reversed) areaBounds.top + innerH * tickFrac else areaBounds.bottom - innerH * tickFrac
            val isMajor = i % 2 == 0
            val tickLeft = max(areaBounds.left, trackLeft - if (isMajor) majorTickLen else minorTickLen)
            tickPaint.strokeWidth = if (isMajor) majorStroke else minorStroke
            tickPaint.color = if (isMajor) palette.tickMajorArgb else palette.trackArgb
            canvas.drawLine(tickLeft, y, trackLeft, y, tickPaint)
        }

        barRect.set(trackLeft, areaBounds.top, trackRight, areaBounds.bottom)
        fillPaint.color = palette.trackArgb
        canvas.drawRoundRect(barRect, trackRadius, trackRadius, fillPaint)

        if (fraction != null) {
            val activeColor = palette.activeColor(fraction)
            val span = innerH * fraction
            if (fraction > 0f) {
                val fillRadius = min(trackRadius, span * HALF)
                if (reversed) {
                    fillRect.set(trackLeft, areaBounds.top, trackRight, areaBounds.top + span)
                } else {
                    fillRect.set(trackLeft, areaBounds.bottom - span, trackRight, areaBounds.bottom)
                }
                fillPaint.color = activeColor
                canvas.drawRoundRect(fillRect, fillRadius, fillRadius, fillPaint)
            }
            val markerH = max(MIN_BAR_STROKE_PX, innerH * VERT_TICKS_MARKER_FRACTION)
            val halfMarker = min(markerH * HALF, innerH * HALF)
            val rawY = if (reversed) areaBounds.top + span else areaBounds.bottom - span
            val markerY = rawY.coerceIn(areaBounds.top + halfMarker, areaBounds.bottom - halfMarker)
            val markerLeft = max(areaBounds.left, trackLeft - majorTickLen - areaW * TICKS_MARKER_OVERHANG_RATIO)
            val markerRight = min(areaBounds.right, trackRight + areaW * TICKS_MARKER_OVERHANG_RATIO)
            fillRect.set(markerLeft, markerY - halfMarker, markerRight, markerY + halfMarker)
            fillPaint.color = activeColor
            canvas.drawRoundRect(fillRect, halfMarker, halfMarker, fillPaint)
        }
    }

    private fun resolveLitSegments(fraction: Float?, segCount: Int): Int =
        if (fraction != null && fraction > 0f) {
            (fraction * segCount).roundToInt().coerceIn(1, segCount)
        } else {
            0
        }

    companion object {
        private const val HALF = 0.5f
        private const val MIN_BAR_DRAW_PX = 4f
        private const val MIN_BAR_TEXT_PX = 6f
        private const val MIN_BAR_STROKE_PX = 2f
        private const val MIN_TICK_PX = 1.5f
        private const val MIN_SEGMENTS = 4
        private const val MAX_SEGMENTS = 40

        private const val BAR_PAD_X_FRACTION = 0.07f
        private const val BAR_PAD_Y_FRACTION = 0.12f
        private const val BAR_LABEL_HEIGHT_FRACTION = 0.21f
        private const val BAR_VALUE_HEIGHT_FRACTION = 0.26f
        private const val BAR_UNIT_TO_VALUE_RATIO = 0.68f
        private const val BAR_UNIT_GAP_RATIO = 0.16f
        private const val BAR_HEADER_GAP_FRACTION = 0.05f
        private const val BAR_SECTION_GAP_FRACTION = 0.08f

        private const val WIDE_VERTICAL_ASPECT_THRESHOLD = 1.15f
        private const val WIDE_VERT_BAR_COL_FRACTION = 0.28f
        private const val WIDE_VERT_LABEL_H_FRACTION = 0.19f
        private const val WIDE_VERT_VALUE_H_FRACTION = 0.34f

        private const val TALL_VERT_PAD_Y_FRACTION = 0.07f
        private const val TALL_VERT_LABEL_H_FRACTION = 0.11f
        private const val TALL_VERT_LABEL_W_FRACTION = 0.22f
        private const val TALL_VERT_VALUE_H_FRACTION = 0.13f
        private const val TALL_VERT_VALUE_W_FRACTION = 0.26f
        private const val TALL_VERT_GAP_FRACTION = 0.04f

        private const val CONTINUOUS_THICKNESS_RATIO = 0.60f
        private const val CONTINUOUS_MAX_THICK_FRACTION = 0.28f
        private const val VERT_MAX_THICK_FRACTION = 0.42f

        private const val SEGMENT_THICKNESS_RATIO = 0.72f
        private const val SEGMENT_MAX_THICK_FRACTION = 0.32f
        private const val VERT_SEGMENT_MAX_W_FRACTION = 0.52f
        private const val SEGMENT_GAP_FRACTION = 0.014f
        private const val SEGMENT_MAX_TOTAL_GAP_FRACTION = 0.45f
        private const val SEGMENT_CORNER_RATIO = 0.24f
        private const val MIN_SEGMENT_GAP_PX = 1.5f

        private const val TICKS_SUBDIVISIONS = 8
        private const val TICKS_TRACK_RATIO = 0.22f
        private const val TICKS_INSET_RATIO = 0.10f
        private const val TICKS_MAJOR_RATIO = 0.46f
        private const val TICKS_MINOR_RATIO = 0.26f
        private const val TICKS_MAJOR_STROKE_FRACTION = 0.008f
        private const val TICKS_MINOR_STROKE_FRACTION = 0.005f
        private const val TICKS_MARKER_FRACTION = 0.018f
        private const val VERT_TICKS_MARKER_FRACTION = 0.028f
        private const val TICKS_MARKER_OVERHANG_RATIO = 0.10f
    }
}

private const val BAR_ALPHA_SHIFT = 24
private const val BAR_MIN_TEXT_FIT_PX = 6f

private fun fitBarText(paint: Paint, text: String, maxWidth: Float, targetSize: Float): Float {
    val base = max(BAR_MIN_TEXT_FIT_PX, targetSize)
    paint.textSize = base
    val safeWidth = max(1f, maxWidth)
    val measured = if (text.isEmpty()) 0f else paint.measureText(text)
    return if (measured > safeWidth && measured > 0f) {
        max(BAR_MIN_TEXT_FIT_PX, base * (safeWidth / measured))
    } else {
        base
    }
}

internal fun resetTextPaint(
    paint: Paint,
    colorArgb: Int,
    defaultFamily: Typeface,
    defaultStyle: Int,
    slotStyle: HudResolvedSlotFont?,
) {
    paint.style = Paint.Style.FILL
    paint.color = colorArgb
    paint.clearShadowLayer()
    if (slotStyle == null) {
        paint.typeface = Typeface.create(defaultFamily, defaultStyle)
        paint.isFakeBoldText = false
        paint.textSkewX = 0f
        paint.isStrikeThruText = false
        paint.isUnderlineText = false
        paint.letterSpacing = 0f
    } else {
        slotStyle.applyTo(paint)
    }
}

internal fun formatSlotCase(raw: String, slotStyle: HudResolvedSlotFont?): String =
    if (slotStyle?.uppercase == true) raw.uppercase() else raw

@Suppress("LongParameterList") // shared Canvas text draw helper with optional stroke outline
internal fun drawStyledBarText(
    canvas: Canvas,
    text: String,
    x: Float,
    y: Float,
    paint: Paint,
    slotStyle: HudResolvedSlotFont?,
) {
    if (text.isEmpty() || (paint.color ushr BAR_ALPHA_SHIFT) == 0) return
    if (slotStyle != null && slotStyle.outlineWidthFraction > 0f && (slotStyle.outlineArgb ushr BAR_ALPHA_SHIFT) != 0) {
        val fillColor = paint.color
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = max(1f, paint.textSize * slotStyle.outlineWidthFraction)
        paint.color = slotStyle.outlineArgb
        canvas.drawText(text, x, y, paint)
        paint.style = Paint.Style.FILL
        paint.color = fillColor
    }
    canvas.drawText(text, x, y, paint)
}
