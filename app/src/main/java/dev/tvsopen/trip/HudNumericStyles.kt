package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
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

/** Visual variants for horizontal linear numeric HUD bars. */
enum class BarStyle(val id: String, val label: String) {
    /** Smooth rounded capsule progress bar below a telemetry label/value header. */
    CONTINUOUS("continuous", "Solid"),

    /** Digital motorcycle LCD rev-bar with 16 discrete rounded LED segments. */
    SEGMENTED("segmented", "Segments"),

    /** Graduated linear telemetry scale with major/minor tick marks and a vertical cursor marker. */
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

/**
 * Multi-style radial numeric gauge renderer shared by interactive Review preview and Media3 MP4 export.
 *
 * Single-threaded per instance: pre-allocates [Paint], [RectF], and [Path] instances so [draw]
 * performs zero graphics object allocations per video frame. Expects [canvas] already translated
 * to the widget center `(0, 0)` with pixel dimensions `w x h`.
 */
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

    @Suppress("LongParameterList") // passes canvas, bounds, formatted reading, style, and resolved text colors
    fun draw(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        style: GaugeStyle = GaugeStyle.ARC,
        textStyle: HudTextStyle = HudTextStyle(),
    ) {
        if (w < MIN_DRAW_PX || h < MIN_DRAW_PX) return
        labelPaint.color = textStyle.textArgb
        unitPaint.color = textStyle.textArgb
        valuePaint.color = textStyle.valueArgb
        val fraction = sanitizeFraction(reading.gaugeFraction)
        when (style) {
            GaugeStyle.ARC -> drawArc(canvas, w, h, reading, fraction)
            GaugeStyle.DIAL -> drawDial(canvas, w, h, reading, fraction)
            GaugeStyle.RING -> drawRing(canvas, w, h, reading, fraction)
        }
    }

    private fun drawArc(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        fraction: Float?,
    ) {
        val shortSide = min(w, h)
        val stroke = max(MIN_STROKE_PX, shortSide * ARC_STROKE_FRACTION)
        val pad = stroke + shortSide * ARC_PAD_FRACTION
        val radius = max(MIN_STROKE_PX, (shortSide / 2f) - pad)
        val centerY = h * ARC_CENTER_Y_OFFSET
        arcRect.set(-radius, centerY - radius, radius, centerY + radius)

        trackPaint.strokeWidth = stroke
        canvas.drawArc(arcRect, ARC_START_DEG, ARC_SWEEP_DEG, false, trackPaint)

        if (fraction != null && fraction > 0f) {
            arcPaint.strokeWidth = stroke
            arcPaint.color = activeAccentColor(fraction)
            canvas.drawArc(arcRect, ARC_START_DEG, ARC_SWEEP_DEG * fraction, false, arcPaint)
        }

        val innerChord = radius * ARC_TEXT_WIDTH_RATIO
        valuePaint.textAlign = Paint.Align.CENTER
        valuePaint.textSize = fitHudTextSize(
            valuePaint,
            reading.valueText,
            innerChord,
            radius * ARC_VALUE_SIZE_RATIO,
        )
        drawVisibleText(canvas, reading.valueText, 0f, centerY + valuePaint.textSize * TEXT_CENTER_BIAS, valuePaint)

        val caption = reading.unitText?.takeIf { it.isNotEmpty() }
            ?.let { "${reading.label} · $it" } ?: reading.label
        labelPaint.textAlign = Paint.Align.CENTER
        labelPaint.textSize = fitHudTextSize(
            labelPaint,
            caption,
            w * ARC_CAPTION_WIDTH_FRACTION,
            h * ARC_LABEL_RATIO,
        )
        drawVisibleText(canvas, caption, 0f, h / 2f - h * PAD_Y_FRACTION - labelPaint.descent(), labelPaint)
    }

    private fun drawDial(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        fraction: Float?,
    ) {
        val shortSide = min(w, h)
        val trackStroke = max(MIN_STROKE_PX, shortSide * DIAL_TRACK_STROKE_FRACTION)
        val pad = trackStroke + shortSide * DIAL_PAD_FRACTION
        val radius = max(MIN_STROKE_PX, (shortSide / 2f) - pad)
        val centerY = h * DIAL_CENTER_Y_OFFSET
        arcRect.set(-radius, centerY - radius, radius, centerY + radius)

        trackPaint.strokeWidth = trackStroke
        canvas.drawArc(arcRect, ARC_START_DEG, ARC_SWEEP_DEG, false, trackPaint)
        drawDialTicks(canvas, shortSide, radius, trackStroke, centerY)

        if (fraction != null) {
            drawDialNeedle(canvas, shortSide, radius, centerY, fraction)
        }

        val hubRadius = max(MIN_STROKE_PX, shortSide * DIAL_HUB_RADIUS_FRACTION)
        fillPaint.color = HudCanvasRenderer.COLOR_CARD_BORDER
        canvas.drawCircle(0f, centerY, hubRadius, fillPaint)
        fillPaint.color = when {
            fraction == null -> HudCanvasRenderer.COLOR_GAUGE_TRACK
            fraction >= REDLINE_FRACTION -> HudCanvasRenderer.COLOR_REDLINE
            else -> HudCanvasRenderer.COLOR_VALUE
        }
        canvas.drawCircle(0f, centerY, hubRadius * DIAL_HUB_INNER_RATIO, fillPaint)

        drawDialReadout(canvas, w, h, centerY + hubRadius, reading)
    }

    private fun drawDialTicks(
        canvas: Canvas,
        shortSide: Float,
        radius: Float,
        trackStroke: Float,
        centerY: Float,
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
                tickFraction >= REDLINE_FRACTION -> HudCanvasRenderer.COLOR_REDLINE
                isMajor -> HudCanvasRenderer.COLOR_VALUE
                else -> HudCanvasRenderer.COLOR_LABEL
            }
            canvas.drawLine(
                cosA * innerR,
                centerY + sinA * innerR,
                cosA * outerR,
                centerY + sinA * outerR,
                tickPaint,
            )
        }
    }

    private fun drawDialNeedle(
        canvas: Canvas,
        shortSide: Float,
        radius: Float,
        centerY: Float,
        fraction: Float,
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
        needlePath.moveTo(-ux * tailLen + px * baseHalfW, centerY - uy * tailLen + py * baseHalfW)
        needlePath.lineTo(ux * tipLen + px * tipHalfW, centerY + uy * tipLen + py * tipHalfW)
        needlePath.lineTo(ux * tipLen - px * tipHalfW, centerY + uy * tipLen - py * tipHalfW)
        needlePath.lineTo(-ux * tailLen - px * baseHalfW, centerY - uy * tailLen - py * baseHalfW)
        needlePath.close()

        fillPaint.color = activeAccentColor(fraction)
        canvas.drawPath(needlePath, fillPaint)
    }

    private fun drawDialReadout(
        canvas: Canvas,
        w: Float,
        h: Float,
        hubBottomY: Float,
        reading: FormattedHudReading,
    ) {
        labelPaint.textAlign = Paint.Align.CENTER
        labelPaint.textSize = fitHudTextSize(
            labelPaint,
            reading.label,
            w * DIAL_CAPTION_WIDTH_FRACTION,
            h * DIAL_LABEL_RATIO,
        )
        val labelBaseline = h / 2f - h * DIAL_BOTTOM_PAD_FRACTION - labelPaint.descent()
        drawVisibleText(canvas, reading.label, 0f, labelBaseline, labelPaint)

        val shortSide = min(w, h)
        val labelTop = labelBaseline + labelPaint.ascent()
        val bandTop = hubBottomY + h * DIAL_READOUT_GAP_FRACTION
        val bandBottom = max(bandTop + MIN_TEXT_PX, labelTop - h * DIAL_READOUT_GAP_FRACTION)
        val bandHeight = bandBottom - bandTop
        val maxWidth = max(1f, min(w * DIAL_READOUT_MAX_W_FRACTION, shortSide * DIAL_OPENING_WIDTH_RATIO))

        val unit = reading.unitText.orEmpty()
        val baseValueSize = max(
            MIN_TEXT_PX,
            min(shortSide * DIAL_VALUE_SIZE_FRACTION, bandHeight * DIAL_BAND_FILL_RATIO),
        )
        valuePaint.textSize = baseValueSize
        unitPaint.textSize = max(MIN_TEXT_PX, baseValueSize * DIAL_UNIT_TO_VALUE_RATIO)
        val initialGap = if (unit.isNotEmpty()) baseValueSize * DIAL_UNIT_GAP_RATIO else 0f
        val combined = valuePaint.measureText(reading.valueText) + initialGap + unitPaint.measureText(unit)
        if (combined > maxWidth && combined > 0f) {
            val scale = maxWidth / combined
            valuePaint.textSize = max(MIN_TEXT_PX, valuePaint.textSize * scale)
            unitPaint.textSize = max(MIN_TEXT_PX, unitPaint.textSize * scale)
        }

        val gap = if (unit.isNotEmpty()) valuePaint.textSize * DIAL_UNIT_GAP_RATIO else 0f
        val valWidth = valuePaint.measureText(reading.valueText)
        val totalWidth = valWidth + gap + unitPaint.measureText(unit)
        val startX = -totalWidth / 2f
        val readoutBaseline = (bandTop + bandBottom) / 2f + (-valuePaint.ascent() - valuePaint.descent()) / 2f

        valuePaint.textAlign = Paint.Align.LEFT
        drawVisibleText(canvas, reading.valueText, startX, readoutBaseline, valuePaint)
        if (unit.isNotEmpty()) {
            unitPaint.textAlign = Paint.Align.LEFT
            drawVisibleText(canvas, unit, startX + valWidth + gap, readoutBaseline, unitPaint)
        }
    }

    private fun drawRing(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        fraction: Float?,
    ) {
        val shortSide = min(w, h)
        val stroke = max(MIN_STROKE_PX, shortSide * RING_STROKE_FRACTION)
        val pad = (stroke / 2f) + shortSide * RING_PAD_FRACTION
        val radius = max(MIN_STROKE_PX, (shortSide / 2f) - pad)
        arcRect.set(-radius, -radius, radius, radius)

        trackPaint.strokeWidth = stroke
        canvas.drawArc(arcRect, RING_START_DEG, RING_SWEEP_DEG, false, trackPaint)

        if (fraction != null && fraction > 0f) {
            arcPaint.strokeWidth = stroke
            arcPaint.color = activeAccentColor(fraction)
            canvas.drawArc(arcRect, RING_START_DEG, RING_SWEEP_DEG * fraction, false, arcPaint)
        }

        val innerRadius = max(MIN_TEXT_PX, radius - (stroke / 2f) - shortSide * RING_INNER_GAP_FRACTION)
        labelPaint.textAlign = Paint.Align.CENTER
        labelPaint.textSize = fitHudTextSize(
            labelPaint,
            reading.label,
            innerRadius * RING_SUBTEXT_WIDTH_RATIO,
            innerRadius * RING_LABEL_SIZE_RATIO,
        )
        val labelCenterY = -innerRadius * RING_SUBTEXT_OFFSET_RATIO
        val labelBaseline = labelCenterY + (-labelPaint.ascent() - labelPaint.descent()) / 2f
        drawVisibleText(canvas, reading.label, 0f, labelBaseline, labelPaint)

        valuePaint.textAlign = Paint.Align.CENTER
        valuePaint.textSize = fitHudTextSize(
            valuePaint,
            reading.valueText,
            innerRadius * RING_VALUE_WIDTH_RATIO,
            innerRadius * RING_VALUE_SIZE_RATIO,
        )
        val valueBaseline = (-valuePaint.ascent() - valuePaint.descent()) / 2f
        drawVisibleText(canvas, reading.valueText, 0f, valueBaseline, valuePaint)

        val unit = reading.unitText.orEmpty()
        if (unit.isNotEmpty()) {
            unitPaint.textAlign = Paint.Align.CENTER
            unitPaint.textSize = fitHudTextSize(
                unitPaint,
                unit,
                innerRadius * RING_SUBTEXT_WIDTH_RATIO,
                innerRadius * RING_UNIT_SIZE_RATIO,
            )
            val unitCenterY = innerRadius * RING_SUBTEXT_OFFSET_RATIO
            val unitBaseline = unitCenterY + (-unitPaint.ascent() - unitPaint.descent()) / 2f
            drawVisibleText(canvas, unit, 0f, unitBaseline, unitPaint)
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

/**
 * Multi-style horizontal numeric bar renderer shared by interactive Review preview and Media3 MP4 export.
 *
 * Single-threaded per instance: pre-allocates [Paint], [RectF], and [Path] instances so [draw]
 * performs zero graphics object allocations per video frame. Expects [canvas] already translated
 * to the widget center `(0, 0)` with pixel dimensions `w x h`.
 */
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

    @Suppress("LongParameterList") // passes canvas, bounds, formatted reading, style, and resolved text colors
    fun draw(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        style: BarStyle = BarStyle.CONTINUOUS,
        textStyle: HudTextStyle = HudTextStyle(),
    ) {
        if (w < MIN_DRAW_PX || h < MIN_DRAW_PX) return
        labelPaint.color = textStyle.textArgb
        unitPaint.color = textStyle.textArgb
        valuePaint.color = textStyle.valueArgb
        val fraction = sanitizeFraction(reading.gaugeFraction)
        drawHeader(canvas, w, h, reading)
        when (style) {
            BarStyle.CONTINUOUS -> drawContinuous(canvas, h, fraction)
            BarStyle.SEGMENTED -> drawSegmented(canvas, h, fraction)
            BarStyle.TICKS -> drawTicks(canvas, w, fraction)
        }
    }

    private fun drawHeader(canvas: Canvas, w: Float, h: Float, reading: FormattedHudReading) {
        val padX = w * BAR_PAD_X_FRACTION
        val padY = h * BAR_PAD_Y_FRACTION
        val left = -w / 2f + padX
        val right = w / 2f - padX
        val innerW = max(1f, right - left)

        val unit = reading.unitText.orEmpty()
        labelPaint.textSize = max(MIN_TEXT_PX, h * BAR_LABEL_HEIGHT_FRACTION)
        valuePaint.textSize = max(MIN_TEXT_PX, h * BAR_VALUE_HEIGHT_FRACTION)
        unitPaint.textSize = max(MIN_TEXT_PX, valuePaint.textSize * BAR_UNIT_TO_VALUE_RATIO)

        val minGap = innerW * BAR_HEADER_GAP_FRACTION
        val unitGap = if (unit.isNotEmpty()) valuePaint.textSize * BAR_UNIT_GAP_RATIO else 0f
        val labelW = labelPaint.measureText(reading.label)
        val readoutW = valuePaint.measureText(reading.valueText) + unitGap + unitPaint.measureText(unit)
        val availTextW = max(1f, innerW - minGap)
        if (labelW + readoutW > availTextW && labelW + readoutW > 0f) {
            val scale = availTextW / (labelW + readoutW)
            labelPaint.textSize = max(MIN_TEXT_PX, labelPaint.textSize * scale)
            valuePaint.textSize = max(MIN_TEXT_PX, valuePaint.textSize * scale)
            unitPaint.textSize = max(MIN_TEXT_PX, unitPaint.textSize * scale)
        }

        val top = -h / 2f + padY
        val headerAscent = max(-labelPaint.ascent(), -valuePaint.ascent())
        val headerDescent = max(labelPaint.descent(), valuePaint.descent())
        val baseline = top + headerAscent
        drawVisibleText(canvas, reading.label, left, baseline, labelPaint)

        if (unit.isNotEmpty()) {
            drawVisibleText(canvas, unit, right, baseline, unitPaint)
            val scaledUnitGap = valuePaint.textSize * BAR_UNIT_GAP_RATIO
            val valueRight = right - unitPaint.measureText(unit) - scaledUnitGap
            drawVisibleText(canvas, reading.valueText, valueRight, baseline, valuePaint)
        } else {
            drawVisibleText(canvas, reading.valueText, right, baseline, valuePaint)
        }

        val areaTop = baseline + headerDescent + h * BAR_SECTION_GAP_FRACTION
        val areaBottom = max(areaTop + MIN_STROKE_PX, h / 2f - padY)
        areaBounds.set(left, areaTop, right, areaBottom)
    }

    private fun drawContinuous(canvas: Canvas, h: Float, fraction: Float?) {
        val areaH = areaBounds.height()
        val innerW = max(1f, areaBounds.width())
        val barH = max(
            MIN_STROKE_PX,
            min(areaH * CONTINUOUS_HEIGHT_RATIO, h * CONTINUOUS_MAX_H_FRACTION),
        )
        val cy = areaBounds.centerY()
        val radius = barH / 2f
        barRect.set(areaBounds.left, cy - radius, areaBounds.right, cy + radius)

        fillPaint.color = HudCanvasRenderer.COLOR_GAUGE_TRACK
        canvas.drawRoundRect(barRect, radius, radius, fillPaint)

        if (fraction != null && fraction > 0f) {
            val saveCount = canvas.save()
            clipPath.reset()
            clipPath.addRoundRect(barRect, radius, radius, Path.Direction.CW)
            canvas.clipPath(clipPath)
            val fillRight = areaBounds.left + innerW * fraction
            val fillRadius = min(radius, (fillRight - areaBounds.left) / 2f)
            fillRect.set(areaBounds.left, barRect.top, fillRight, barRect.bottom)
            fillPaint.color = activeAccentColor(fraction)
            canvas.drawRoundRect(fillRect, fillRadius, fillRadius, fillPaint)
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawSegmented(canvas: Canvas, h: Float, fraction: Float?) {
        val areaH = areaBounds.height()
        val innerW = max(1f, areaBounds.width())
        val segH = max(
            MIN_STROKE_PX,
            min(areaH * SEGMENT_HEIGHT_RATIO, h * SEGMENT_MAX_H_FRACTION),
        )
        val cy = areaBounds.centerY()
        val segTop = cy - segH / 2f
        val segBottom = cy + segH / 2f

        val maxTotalGap = innerW * SEGMENT_MAX_TOTAL_GAP_FRACTION
        val gap = min(maxTotalGap / SEGMENT_GAPS, max(MIN_SEGMENT_GAP_PX, innerW * SEGMENT_GAP_FRACTION))
        val segW = max(1f, (innerW - gap * SEGMENT_GAPS) / SEGMENT_COUNT)
        val corner = min(segW, segH) * SEGMENT_CORNER_RATIO

        val litCount = if (fraction != null && fraction > 0f) {
            (fraction * SEGMENT_COUNT).roundToInt().coerceIn(1, SEGMENT_COUNT)
        } else {
            0
        }

        for (i in 0 until SEGMENT_COUNT) {
            val segLeft = areaBounds.left + i * (segW + gap)
            barRect.set(segLeft, segTop, segLeft + segW, segBottom)
            val segUpperFraction = (i + 1).toFloat() / SEGMENT_COUNT
            fillPaint.color = when {
                i >= litCount -> HudCanvasRenderer.COLOR_GAUGE_TRACK
                segUpperFraction >= REDLINE_FRACTION -> HudCanvasRenderer.COLOR_REDLINE
                else -> HudCanvasRenderer.COLOR_PRIMARY_ACCENT
            }
            canvas.drawRoundRect(barRect, corner, corner, fillPaint)
        }
    }

    private fun drawTicks(canvas: Canvas, w: Float, fraction: Float?) {
        val areaH = areaBounds.height()
        val innerW = max(1f, areaBounds.width())
        val trackH = max(MIN_STROKE_PX, areaH * TICKS_TRACK_HEIGHT_RATIO)
        val trackBottom = areaBounds.bottom - areaH * TICKS_BOTTOM_INSET_RATIO
        val trackTop = max(areaBounds.top + MIN_STROKE_PX, trackBottom - trackH)
        val trackRadius = (trackBottom - trackTop) / 2f

        val majorTickH = areaH * TICKS_MAJOR_HEIGHT_RATIO
        val minorTickH = areaH * TICKS_MINOR_HEIGHT_RATIO
        val majorStroke = max(MIN_TICK_STROKE_PX, w * TICKS_MAJOR_STROKE_FRACTION)
        val minorStroke = max(MIN_TICK_STROKE_PX, w * TICKS_MINOR_STROKE_FRACTION)

        for (i in 0..TICKS_SUBDIVISIONS) {
            val tickFrac = i.toFloat() / TICKS_SUBDIVISIONS
            val x = areaBounds.left + innerW * tickFrac
            val isMajor = i % 2 == 0
            val tickLen = if (isMajor) majorTickH else minorTickH
            val tickTop = max(areaBounds.top, trackTop - tickLen)
            tickPaint.strokeWidth = if (isMajor) majorStroke else minorStroke
            tickPaint.color = if (isMajor) {
                HudCanvasRenderer.COLOR_LABEL
            } else {
                HudCanvasRenderer.COLOR_GAUGE_TRACK
            }
            canvas.drawLine(x, tickTop, x, trackTop, tickPaint)
        }

        barRect.set(areaBounds.left, trackTop, areaBounds.right, trackBottom)
        fillPaint.color = HudCanvasRenderer.COLOR_GAUGE_TRACK
        canvas.drawRoundRect(barRect, trackRadius, trackRadius, fillPaint)

        if (fraction != null) {
            val activeColor = activeAccentColor(fraction)
            if (fraction > 0f) {
                val fillRight = areaBounds.left + innerW * fraction
                val fillRadius = min(trackRadius, (fillRight - areaBounds.left) / 2f)
                fillRect.set(areaBounds.left, trackTop, fillRight, trackBottom)
                fillPaint.color = activeColor
                canvas.drawRoundRect(fillRect, fillRadius, fillRadius, fillPaint)
            }
            val markerW = max(MIN_STROKE_PX, w * TICKS_MARKER_WIDTH_FRACTION)
            val halfMarker = min(markerW / 2f, innerW / 2f)
            val markerX = (areaBounds.left + innerW * fraction)
                .coerceIn(areaBounds.left + halfMarker, areaBounds.right - halfMarker)
            val markerTop = max(areaBounds.top, trackTop - majorTickH - areaH * TICKS_MARKER_OVERHANG_RATIO)
            val markerBottom = min(areaBounds.bottom, trackBottom + areaH * TICKS_MARKER_OVERHANG_RATIO)
            fillRect.set(markerX - halfMarker, markerTop, markerX + halfMarker, markerBottom)
            fillPaint.color = activeColor
            canvas.drawRoundRect(fillRect, halfMarker, halfMarker, fillPaint)
        }
    }

    companion object {
        private const val BAR_PAD_X_FRACTION = 0.07f
        private const val BAR_PAD_Y_FRACTION = 0.12f
        private const val BAR_LABEL_HEIGHT_FRACTION = 0.21f
        private const val BAR_VALUE_HEIGHT_FRACTION = 0.26f
        private const val BAR_UNIT_TO_VALUE_RATIO = 0.68f
        private const val BAR_UNIT_GAP_RATIO = 0.16f
        private const val BAR_HEADER_GAP_FRACTION = 0.05f
        private const val BAR_SECTION_GAP_FRACTION = 0.08f

        private const val CONTINUOUS_HEIGHT_RATIO = 0.60f
        private const val CONTINUOUS_MAX_H_FRACTION = 0.28f

        private const val SEGMENT_COUNT = 16
        private const val SEGMENT_GAPS = 15
        private const val SEGMENT_HEIGHT_RATIO = 0.72f
        private const val SEGMENT_MAX_H_FRACTION = 0.32f
        private const val SEGMENT_GAP_FRACTION = 0.014f
        private const val SEGMENT_MAX_TOTAL_GAP_FRACTION = 0.45f
        private const val SEGMENT_CORNER_RATIO = 0.24f
        private const val MIN_SEGMENT_GAP_PX = 1.5f

        private const val TICKS_SUBDIVISIONS = 8
        private const val TICKS_TRACK_HEIGHT_RATIO = 0.22f
        private const val TICKS_BOTTOM_INSET_RATIO = 0.10f
        private const val TICKS_MAJOR_HEIGHT_RATIO = 0.46f
        private const val TICKS_MINOR_HEIGHT_RATIO = 0.26f
        private const val TICKS_MAJOR_STROKE_FRACTION = 0.008f
        private const val TICKS_MINOR_STROKE_FRACTION = 0.005f
        private const val TICKS_MARKER_WIDTH_FRACTION = 0.018f
        private const val TICKS_MARKER_OVERHANG_RATIO = 0.10f
    }
}

private const val REDLINE_FRACTION = 0.85f
private const val ALPHA_SHIFT = 24
private const val MIN_DRAW_PX = 4f

private fun drawVisibleText(canvas: Canvas, text: String, x: Float, y: Float, paint: Paint) {
    if ((paint.color ushr ALPHA_SHIFT) != 0) {
        canvas.drawText(text, x, y, paint)
    }
}
private const val MIN_TEXT_PX = 6f
private const val MIN_STROKE_PX = 2f
private const val MIN_TICK_STROKE_PX = 1.5f
private const val MIN_NEEDLE_HALF_W_PX = 1.5f
private const val MIN_NEEDLE_TIP_PX = 0.75f

private fun sanitizeFraction(raw: Float?): Float? = raw?.takeIf(Float::isFinite)?.coerceIn(0f, 1f)

private fun activeAccentColor(fraction: Float): Int =
    if (fraction >= REDLINE_FRACTION) HudCanvasRenderer.COLOR_REDLINE else HudCanvasRenderer.COLOR_PRIMARY_ACCENT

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
