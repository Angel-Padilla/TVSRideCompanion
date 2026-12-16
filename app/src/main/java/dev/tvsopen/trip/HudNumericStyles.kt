package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Visual variants for circular/radial numeric HUD gauges ([dev.tvsopen.protocol.Presentation.GAUGE]). */
enum class GaugeStyle(val id: String, val label: String) {
    /** Classic 240-degree sweep arc gauge with center numeric value and bottom caption. */
    ARC("arc", "Arc"),

    /** Analog-digital instrument dial with radial ticks, tapered needle, hub, and lower digital readout. */
    DIAL("dial", "Dial"),

    /** Modern 360-degree circular progress ring starting at 12 o'clock with interior stacked text. */
    RING("ring", "Ring"),
    ;

    companion object {
        fun fromIdOrName(raw: String?): GaugeStyle {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: ARC
        }
    }
}

/** Resolved palette and geometry overrides for a radial [GaugeStyle] HUD widget. */
internal data class GaugePalette(
    val trackArgb: Int = HudCanvasRenderer.COLOR_GAUGE_TRACK,
    val accentArgb: Int = HudCanvasRenderer.COLOR_PRIMARY_ACCENT,
    val redlineArgb: Int = HudCanvasRenderer.COLOR_REDLINE,
    val needleArgb: Int? = null,
    val tickMajorArgb: Int = HudCanvasRenderer.COLOR_VALUE,
    val tickMinorArgb: Int = HudCanvasRenderer.COLOR_LABEL,
    val redlineFraction: Float = DEFAULT_GAUGE_REDLINE_FRACTION,
    val strokeFractionOverride: Float? = null,
    val centerXOffsetFraction: Float = 0f,
    val centerYOffsetOverride: Float? = null,
    val radiusScale: Float = 1f,
) {
    fun activeColor(fraction: Float): Int =
        if (fraction >= redlineFraction) redlineArgb else accentArgb

    fun needleColor(fraction: Float): Int =
        if (fraction >= redlineFraction) redlineArgb else (needleArgb ?: accentArgb)

    companion object {
        const val DEFAULT_GAUGE_REDLINE_FRACTION = 0.85f
    }
}

/**
 * Multi-style radial numeric gauge renderer shared by interactive Review preview and Media3 MP4 export.
 *
 * Single-threaded per instance: pre-allocates [Paint], [RectF], and [Path] instances so [draw]
 * performs zero graphics object allocations per video frame. Expects [canvas] already translated
 * to the widget center `(0, 0)` with pixel dimensions `w x h`.
 */
@Suppress("TooManyFunctions") // cohesive 3-style radial gauge renderer with Design Pack theme support
internal class HudGaugeRenderer {
    private val arcRect = RectF()
    private val needlePath = Path()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = HudCanvasRenderer.COLOR_GAUGE_TRACK
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = HudCanvasRenderer.COLOR_PRIMARY_ACCENT
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudCanvasRenderer.COLOR_LABEL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudCanvasRenderer.COLOR_VALUE
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = HudCanvasRenderer.COLOR_LABEL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }

    @Suppress("LongParameterList") // passes canvas, bounds, reading, style, text colors, and optional pack theme
    fun draw(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        style: GaugeStyle = GaugeStyle.ARC,
        textStyle: HudTextStyle = HudTextStyle(),
        palette: GaugePalette = GaugePalette(),
        drawBuiltInText: Boolean = true,
        typefaces: HudResolvedTypefaces? = null,
    ) {
        if (w < MIN_DRAW_PX || h < MIN_DRAW_PX) return
        resetTextPaint(labelPaint, textStyle.textArgb, Typeface.SANS_SERIF, Typeface.BOLD, typefaces?.label)
        resetTextPaint(valuePaint, textStyle.valueArgb, Typeface.MONOSPACE, Typeface.BOLD, typefaces?.value)
        resetTextPaint(unitPaint, textStyle.unitArgb, Typeface.SANS_SERIF, Typeface.NORMAL, typefaces?.unit)
        trackPaint.color = palette.trackArgb
        val fraction = sanitizeFraction(reading.gaugeFraction)
        when (style) {
            GaugeStyle.ARC -> drawArc(canvas, w, h, reading, fraction, palette, drawBuiltInText, typefaces)
            GaugeStyle.DIAL -> drawDial(canvas, w, h, reading, fraction, palette, drawBuiltInText, typefaces)
            GaugeStyle.RING -> drawRing(canvas, w, h, reading, fraction, palette, drawBuiltInText, typefaces)
        }
    }

    @Suppress("LongParameterList") // internal Arc gauge draw pass
    private fun drawArc(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        fraction: Float?,
        palette: GaugePalette,
        drawBuiltInText: Boolean,
        typefaces: HudResolvedTypefaces?,
    ) {
        val shortSide = min(w, h)
        val strokeFrac = palette.strokeFractionOverride ?: ARC_STROKE_FRACTION
        val stroke = max(MIN_STROKE_PX, shortSide * strokeFrac)
        val pad = stroke + shortSide * ARC_PAD_FRACTION
        val radius = max(MIN_STROKE_PX, ((shortSide / 2f) - pad) * palette.radiusScale)
        val centerX = w * palette.centerXOffsetFraction
        val centerY = h * (palette.centerYOffsetOverride ?: ARC_CENTER_Y_OFFSET)
        arcRect.set(centerX - radius, centerY - radius, centerX + radius, centerY + radius)

        trackPaint.strokeWidth = stroke
        canvas.drawArc(arcRect, ARC_START_DEG, ARC_SWEEP_DEG, false, trackPaint)

        if (fraction != null && fraction > 0f) {
            arcPaint.strokeWidth = stroke
            arcPaint.color = palette.activeColor(fraction)
            canvas.drawArc(arcRect, ARC_START_DEG, ARC_SWEEP_DEG * fraction, false, arcPaint)
        }
        if (!drawBuiltInText) return

        val valueText = formatSlotCase(reading.valueText, typefaces?.value)
        val innerChord = radius * ARC_TEXT_WIDTH_RATIO
        val targetValSize = typefaces?.value?.sizeFraction?.let { h * it } ?: (radius * ARC_VALUE_SIZE_RATIO)
        valuePaint.textAlign = Paint.Align.CENTER
        valuePaint.textSize = fitHudTextSize(valuePaint, valueText, innerChord, targetValSize)
        drawStyledBarText(
            canvas,
            valueText,
            centerX,
            centerY + valuePaint.textSize * TEXT_CENTER_BIAS,
            valuePaint,
            typefaces?.value,
        )

        val rawCaption = reading.unitText?.takeIf { it.isNotEmpty() }
            ?.let { "${reading.label} · $it" } ?: reading.label
        val caption = formatSlotCase(rawCaption, typefaces?.label)
        val targetLabelSize = typefaces?.label?.sizeFraction?.let { h * it } ?: (h * ARC_LABEL_RATIO)
        labelPaint.textAlign = Paint.Align.CENTER
        labelPaint.textSize = fitHudTextSize(labelPaint, caption, w * ARC_CAPTION_WIDTH_FRACTION, targetLabelSize)
        drawStyledBarText(
            canvas,
            caption,
            centerX,
            h / 2f - h * PAD_Y_FRACTION - labelPaint.descent(),
            labelPaint,
            typefaces?.label,
        )
    }

    @Suppress("LongParameterList") // internal Dial gauge draw pass
    private fun drawDial(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        fraction: Float?,
        palette: GaugePalette,
        drawBuiltInText: Boolean,
        typefaces: HudResolvedTypefaces?,
    ) {
        val shortSide = min(w, h)
        val trackStroke = max(MIN_STROKE_PX, shortSide * (palette.strokeFractionOverride ?: DIAL_TRACK_STROKE_FRACTION))
        val pad = trackStroke + shortSide * DIAL_PAD_FRACTION
        val radius = max(MIN_STROKE_PX, ((shortSide / 2f) - pad) * palette.radiusScale)
        val centerX = w * palette.centerXOffsetFraction
        val centerY = h * (palette.centerYOffsetOverride ?: DIAL_CENTER_Y_OFFSET)
        arcRect.set(centerX - radius, centerY - radius, centerX + radius, centerY + radius)

        trackPaint.strokeWidth = trackStroke
        canvas.drawArc(arcRect, ARC_START_DEG, ARC_SWEEP_DEG, false, trackPaint)
        drawDialTicks(canvas, shortSide, radius, trackStroke, centerX, centerY, palette)

        if (fraction != null) {
            drawDialNeedle(canvas, shortSide, radius, centerX, centerY, fraction, palette)
        }

        val hubRadius = max(MIN_STROKE_PX, shortSide * DIAL_HUB_RADIUS_FRACTION)
        fillPaint.color = HudCanvasRenderer.COLOR_CARD_BORDER
        canvas.drawCircle(centerX, centerY, hubRadius, fillPaint)
        fillPaint.color = when {
            fraction == null -> palette.trackArgb
            fraction >= palette.redlineFraction -> palette.redlineArgb
            else -> HudCanvasRenderer.COLOR_VALUE
        }
        canvas.drawCircle(centerX, centerY, hubRadius * DIAL_HUB_INNER_RATIO, fillPaint)

        if (drawBuiltInText) {
            drawDialReadout(canvas, w, h, centerX, centerY + hubRadius, reading, typefaces)
        }
    }

    @Suppress("LongParameterList") // draws graduated dial tick ring
    private fun drawDialTicks(
        canvas: Canvas,
        shortSide: Float,
        radius: Float,
        trackStroke: Float,
        centerX: Float,
        centerY: Float,
        palette: GaugePalette,
    ) {
        val outerR = max(MIN_STROKE_PX, radius - trackStroke * DIAL_TICK_INSET_RATIO)
        val majorLen = radius * DIAL_MAJOR_TICK_LEN_RATIO
        val minorLen = radius * DIAL_MINOR_TICK_LEN_RATIO
        val majorStroke = max(MIN_TICK_STROKE_PX, shortSide * DIAL_MAJOR_TICK_STROKE_FRACTION)
        val minorStroke = max(MIN_TICK_STROKE_PX, shortSide * DIAL_MINOR_TICK_STROKE_FRACTION)

        for (i in 0 until DIAL_TICK_COUNT) {
            val tickFraction = i.toFloat() / DIAL_TICK_STEPS
            val isMajor = i % 2 == 0
            val innerR = max(0f, outerR - if (isMajor) majorLen else minorLen)
            val rad = Math.toRadians((ARC_START_DEG + ARC_SWEEP_DEG * tickFraction).toDouble())
            val cosA = cos(rad).toFloat()
            val sinA = sin(rad).toFloat()
            tickPaint.strokeWidth = if (isMajor) majorStroke else minorStroke
            tickPaint.color = when {
                tickFraction >= palette.redlineFraction -> palette.redlineArgb
                isMajor -> palette.tickMajorArgb
                else -> palette.tickMinorArgb
            }
            canvas.drawLine(
                centerX + cosA * innerR,
                centerY + sinA * innerR,
                centerX + cosA * outerR,
                centerY + sinA * outerR,
                tickPaint,
            )
        }
    }

    @Suppress("LongParameterList") // draws tapered analog instrument needle
    private fun drawDialNeedle(
        canvas: Canvas,
        shortSide: Float,
        radius: Float,
        centerX: Float,
        centerY: Float,
        fraction: Float,
        palette: GaugePalette,
    ) {
        val rad = Math.toRadians((ARC_START_DEG + ARC_SWEEP_DEG * fraction).toDouble())
        val ux = cos(rad).toFloat()
        val uy = sin(rad).toFloat()
        val px = -uy
        val py = ux
        val tipLen = radius * DIAL_NEEDLE_TIP_RATIO
        val tailLen = radius * DIAL_NEEDLE_TAIL_RATIO
        val baseHalfW = max(MIN_NEEDLE_HALF_W_PX, shortSide * DIAL_NEEDLE_HALF_W_FRACTION)
        val tipHalfW = max(MIN_NEEDLE_TIP_PX, baseHalfW * DIAL_NEEDLE_TAPER_RATIO)

        needlePath.reset()
        needlePath.moveTo(centerX - ux * tailLen + px * baseHalfW, centerY - uy * tailLen + py * baseHalfW)
        needlePath.lineTo(centerX + ux * tipLen + px * tipHalfW, centerY + uy * tipLen + py * tipHalfW)
        needlePath.lineTo(centerX + ux * tipLen - px * tipHalfW, centerY + uy * tipLen - py * tipHalfW)
        needlePath.lineTo(centerX - ux * tailLen - px * baseHalfW, centerY - uy * tailLen - py * baseHalfW)
        needlePath.close()

        fillPaint.color = palette.needleColor(fraction)
        canvas.drawPath(needlePath, fillPaint)
    }

    @Suppress("LongParameterList") // draws lower digital value/unit + caption inside Dial opening
    private fun drawDialReadout(
        canvas: Canvas,
        w: Float,
        h: Float,
        centerX: Float,
        hubBottomY: Float,
        reading: FormattedHudReading,
        typefaces: HudResolvedTypefaces?,
    ) {
        val labelText = formatSlotCase(reading.label, typefaces?.label)
        val valueText = formatSlotCase(reading.valueText, typefaces?.value)
        val unit = formatSlotCase(reading.unitText.orEmpty(), typefaces?.unit)
        val targetLabelSize = typefaces?.label?.sizeFraction?.let { h * it } ?: (h * DIAL_LABEL_RATIO)

        labelPaint.textAlign = Paint.Align.CENTER
        labelPaint.textSize = fitHudTextSize(labelPaint, labelText, w * DIAL_CAPTION_WIDTH_FRACTION, targetLabelSize)
        val labelBaseline = h / 2f - h * DIAL_BOTTOM_PAD_FRACTION - labelPaint.descent()
        drawStyledBarText(canvas, labelText, centerX, labelBaseline, labelPaint, typefaces?.label)

        val shortSide = min(w, h)
        val labelTop = labelBaseline + labelPaint.ascent()
        val bandTop = hubBottomY + h * DIAL_READOUT_GAP_FRACTION
        val bandBottom = max(bandTop + MIN_TEXT_PX, labelTop - h * DIAL_READOUT_GAP_FRACTION)
        val bandHeight = bandBottom - bandTop
        val maxWidth = max(1f, min(w * DIAL_READOUT_MAX_W_FRACTION, shortSide * DIAL_OPENING_WIDTH_RATIO))

        val defaultValSize = min(shortSide * DIAL_VALUE_SIZE_FRACTION, bandHeight * DIAL_BAND_FILL_RATIO)
        val baseValueSize = max(MIN_TEXT_PX, typefaces?.value?.sizeFraction?.let { h * it } ?: defaultValSize)
        valuePaint.textSize = baseValueSize
        unitPaint.textSize = max(
            MIN_TEXT_PX,
            typefaces?.unit?.sizeFraction?.let { h * it } ?: (baseValueSize * DIAL_UNIT_TO_VALUE_RATIO),
        )
        val initialGap = if (unit.isNotEmpty()) baseValueSize * DIAL_UNIT_GAP_RATIO else 0f
        val combined = valuePaint.measureText(valueText) + initialGap + unitPaint.measureText(unit)
        if (combined > maxWidth && combined > 0f) {
            val scale = maxWidth / combined
            valuePaint.textSize = max(MIN_TEXT_PX, valuePaint.textSize * scale)
            unitPaint.textSize = max(MIN_TEXT_PX, unitPaint.textSize * scale)
        }

        val gap = if (unit.isNotEmpty()) valuePaint.textSize * DIAL_UNIT_GAP_RATIO else 0f
        val valWidth = valuePaint.measureText(valueText)
        val totalWidth = valWidth + gap + unitPaint.measureText(unit)
        val startX = centerX - totalWidth / 2f
        val readoutBaseline = (bandTop + bandBottom) / 2f + (-valuePaint.ascent() - valuePaint.descent()) / 2f

        valuePaint.textAlign = Paint.Align.LEFT
        drawStyledBarText(canvas, valueText, startX, readoutBaseline, valuePaint, typefaces?.value)
        if (unit.isNotEmpty()) {
            unitPaint.textAlign = Paint.Align.LEFT
            drawStyledBarText(canvas, unit, startX + valWidth + gap, readoutBaseline, unitPaint, typefaces?.unit)
        }
    }

    @Suppress("LongParameterList") // internal 360-degree Ring gauge draw pass
    private fun drawRing(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        fraction: Float?,
        palette: GaugePalette,
        drawBuiltInText: Boolean,
        typefaces: HudResolvedTypefaces?,
    ) {
        val shortSide = min(w, h)
        val stroke = max(MIN_STROKE_PX, shortSide * (palette.strokeFractionOverride ?: RING_STROKE_FRACTION))
        val pad = (stroke / 2f) + shortSide * RING_PAD_FRACTION
        val radius = max(MIN_STROKE_PX, ((shortSide / 2f) - pad) * palette.radiusScale)
        val centerX = w * palette.centerXOffsetFraction
        val centerY = h * (palette.centerYOffsetOverride ?: 0f)
        arcRect.set(centerX - radius, centerY - radius, centerX + radius, centerY + radius)

        trackPaint.strokeWidth = stroke
        canvas.drawArc(arcRect, RING_START_DEG, RING_SWEEP_DEG, false, trackPaint)

        if (fraction != null && fraction > 0f) {
            arcPaint.strokeWidth = stroke
            arcPaint.color = palette.activeColor(fraction)
            canvas.drawArc(arcRect, RING_START_DEG, RING_SWEEP_DEG * fraction, false, arcPaint)
        }
        if (!drawBuiltInText) return

        val innerRadius = max(MIN_TEXT_PX, radius - (stroke / 2f) - shortSide * RING_INNER_GAP_FRACTION)
        val labelText = formatSlotCase(reading.label, typefaces?.label)
        val targetLabelSize = typefaces?.label?.sizeFraction?.let { h * it } ?: (innerRadius * RING_LABEL_SIZE_RATIO)
        labelPaint.textAlign = Paint.Align.CENTER
        labelPaint.textSize = fitHudTextSize(
            labelPaint,
            labelText,
            innerRadius * RING_SUBTEXT_WIDTH_RATIO,
            targetLabelSize,
        )
        val labelCenterY = centerY - innerRadius * RING_SUBTEXT_OFFSET_RATIO
        val labelBaseline = labelCenterY + (-labelPaint.ascent() - labelPaint.descent()) / 2f
        drawStyledBarText(canvas, labelText, centerX, labelBaseline, labelPaint, typefaces?.label)

        val valueText = formatSlotCase(reading.valueText, typefaces?.value)
        val targetValSize = typefaces?.value?.sizeFraction?.let { h * it } ?: (innerRadius * RING_VALUE_SIZE_RATIO)
        valuePaint.textAlign = Paint.Align.CENTER
        valuePaint.textSize = fitHudTextSize(
            valuePaint,
            valueText,
            innerRadius * RING_VALUE_WIDTH_RATIO,
            targetValSize,
        )
        val valueBaseline = centerY + (-valuePaint.ascent() - valuePaint.descent()) / 2f
        drawStyledBarText(canvas, valueText, centerX, valueBaseline, valuePaint, typefaces?.value)

        val unit = formatSlotCase(reading.unitText.orEmpty(), typefaces?.unit)
        if (unit.isNotEmpty()) {
            val targetUnitSize = typefaces?.unit?.sizeFraction?.let { h * it } ?: (innerRadius * RING_UNIT_SIZE_RATIO)
            unitPaint.textAlign = Paint.Align.CENTER
            unitPaint.textSize = fitHudTextSize(
                unitPaint,
                unit,
                innerRadius * RING_SUBTEXT_WIDTH_RATIO,
                targetUnitSize,
            )
            val unitCenterY = centerY + innerRadius * RING_SUBTEXT_OFFSET_RATIO
            val unitBaseline = unitCenterY + (-unitPaint.ascent() - unitPaint.descent()) / 2f
            drawStyledBarText(canvas, unit, centerX, unitBaseline, unitPaint, typefaces?.unit)
        }
    }

    companion object {
        private const val PAD_Y_FRACTION = 0.10f
        private const val TEXT_CENTER_BIAS = 0.34f

        private const val ARC_START_DEG = 150f
        private const val ARC_SWEEP_DEG = 240f
        private const val ARC_STROKE_FRACTION = 0.085f
        private const val ARC_PAD_FRACTION = 0.08f
        private const val ARC_CENTER_Y_OFFSET = -0.04f
        private const val ARC_TEXT_WIDTH_RATIO = 1.35f
        private const val ARC_VALUE_SIZE_RATIO = 0.52f
        private const val ARC_CAPTION_WIDTH_FRACTION = 0.86f
        private const val ARC_LABEL_RATIO = 0.13f

        private const val DIAL_TRACK_STROKE_FRACTION = 0.045f
        private const val DIAL_PAD_FRACTION = 0.075f
        private const val DIAL_CENTER_Y_OFFSET = -0.06f
        private const val DIAL_TICK_COUNT = 9
        private const val DIAL_TICK_STEPS = 8
        private const val DIAL_TICK_INSET_RATIO = 0.70f
        private const val DIAL_MAJOR_TICK_LEN_RATIO = 0.20f
        private const val DIAL_MINOR_TICK_LEN_RATIO = 0.12f
        private const val DIAL_MAJOR_TICK_STROKE_FRACTION = 0.022f
        private const val DIAL_MINOR_TICK_STROKE_FRACTION = 0.014f
        private const val DIAL_NEEDLE_TIP_RATIO = 0.78f
        private const val DIAL_NEEDLE_TAIL_RATIO = 0.16f
        private const val DIAL_NEEDLE_HALF_W_FRACTION = 0.026f
        private const val DIAL_NEEDLE_TAPER_RATIO = 0.22f
        private const val DIAL_HUB_RADIUS_FRACTION = 0.062f
        private const val DIAL_HUB_INNER_RATIO = 0.52f
        private const val DIAL_BOTTOM_PAD_FRACTION = 0.065f
        private const val DIAL_CAPTION_WIDTH_FRACTION = 0.84f
        private const val DIAL_LABEL_RATIO = 0.11f
        private const val DIAL_READOUT_GAP_FRACTION = 0.025f
        private const val DIAL_READOUT_MAX_W_FRACTION = 0.76f
        private const val DIAL_OPENING_WIDTH_RATIO = 0.72f
        private const val DIAL_VALUE_SIZE_FRACTION = 0.19f
        private const val DIAL_BAND_FILL_RATIO = 0.78f
        private const val DIAL_UNIT_TO_VALUE_RATIO = 0.52f
        private const val DIAL_UNIT_GAP_RATIO = 0.14f

        private const val RING_START_DEG = -90f
        private const val RING_SWEEP_DEG = 360f
        private const val RING_STROKE_FRACTION = 0.085f
        private const val RING_PAD_FRACTION = 0.065f
        private const val RING_INNER_GAP_FRACTION = 0.03f
        private const val RING_VALUE_WIDTH_RATIO = 1.65f
        private const val RING_VALUE_SIZE_RATIO = 0.52f
        private const val RING_SUBTEXT_WIDTH_RATIO = 1.25f
        private const val RING_LABEL_SIZE_RATIO = 0.21f
        private const val RING_UNIT_SIZE_RATIO = 0.21f
        private const val RING_SUBTEXT_OFFSET_RATIO = 0.50f
    }
}

private const val MIN_DRAW_PX = 4f
private const val MIN_TEXT_PX = 6f
private const val MIN_STROKE_PX = 2f
private const val MIN_TICK_STROKE_PX = 1.5f
private const val MIN_NEEDLE_HALF_W_PX = 1.5f
private const val MIN_NEEDLE_TIP_PX = 0.75f

private fun sanitizeFraction(raw: Float?): Float? = raw?.takeIf(Float::isFinite)?.coerceIn(0f, 1f)

private fun fitHudTextSize(paint: Paint, text: String, maxWidth: Float, targetSize: Float): Float {
    val base = max(MIN_TEXT_PX, targetSize)
    paint.textSize = base
    val safeWidth = max(1f, maxWidth)
    val measured = if (text.isEmpty()) 0f else paint.measureText(text)
    return if (measured > safeWidth && measured > 0f) {
        max(MIN_TEXT_PX, base * (safeWidth / measured))
    } else {
        base
    }
}
