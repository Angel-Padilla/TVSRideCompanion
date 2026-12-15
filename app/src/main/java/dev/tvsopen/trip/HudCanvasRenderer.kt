package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.SignalCatalog
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared Android [Canvas] renderer for trip HUD overlays.
 *
 * Used identically by the interactive Review preview and Media3's dynamic
 * `BitmapOverlay` during MP4 export. All strokes, corner radii, and text sizes
 * scale from each widget's pixel rectangle, so a layout rendered on a fitted
 * phone viewport matches the full-resolution exported video 1:1.
 *
 * Single-threaded per instance (reuses [Paint] and [RectF] objects to avoid
 * per-frame allocations during playback and encoding).
 */
/** Snapshot of what the HUD renderer draws for one video timestamp. */
data class HudFrame(
    val catalog: SignalCatalog?,
    val layout: HudLayout,
    val timeline: TripTimeline?,
    val journalTimeUs: Long,
)

class HudCanvasRenderer {
    private val cardRect = RectF()
    private val arcRect = RectF()

    private val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_CARD_FILL
    }
    private val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = COLOR_CARD_BORDER
    }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = COLOR_GAUGE_TRACK
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = COLOR_PRIMARY_ACCENT
    }
    private val lampPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_LABEL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_VALUE
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.LEFT
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_LABEL
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        textAlign = Paint.Align.LEFT
    }

    /** Render onto a full bitmap canvas of `(width, height)` with origin at `(0, 0)`. */
    fun render(canvas: Canvas, width: Int, height: Int, frame: HudFrame) =
        renderInViewport(
            canvas = canvas,
            viewport = VideoViewport(0f, 0f, width.toFloat(), height.toFloat()),
            frame = frame,
        )

    /** Render onto [viewport] (the oriented video rectangle inside a player view). */
    fun renderInViewport(canvas: Canvas, viewport: VideoViewport, frame: HudFrame) {
        val catalog = frame.catalog ?: return
        if (viewport.width <= 0f || viewport.height <= 0f) return
        for (widget in frame.layout.orderedWidgets()) {
            renderOne(canvas, viewport, catalog, frame, widget)
        }
    }

    private fun renderOne(
        canvas: Canvas,
        viewport: VideoViewport,
        catalog: SignalCatalog,
        frame: HudFrame,
        widget: HudWidget,
    ) {
        val signal = catalog.signal(widget.signalId) ?: return
        val raw = frame.timeline?.rawAt(signal, frame.journalTimeUs)
        val visible = !(raw == null && widget.whenMissing == MissingValueBehavior.HIDE)
        val alpha = (widget.opacity.coerceIn(0f, 1f) * FULL_ALPHA).roundToInt()
        if (visible && alpha > 0) {
            drawWidget(canvas, viewport, widget, HudValueFormatter.format(signal, raw), alpha)
        }
    }

    private fun drawWidget(
        canvas: Canvas,
        viewport: VideoViewport,
        widget: HudWidget,
        reading: FormattedHudReading,
        alpha: Int,
    ) {
        val w = widget.width * viewport.width
        val h = widget.height * viewport.height
        if (w < MIN_DRAW_PX || h < MIN_DRAW_PX) return
        val halfW = w / 2f
        val halfH = h / 2f
        val cx = viewport.toPixelX(widget.centerX)
        val cy = viewport.toPixelY(widget.centerY)

        val saveCount = canvas.save()
        canvas.translate(cx, cy)
        if (widget.rotationDegrees != 0f) {
            canvas.rotate(widget.rotationDegrees)
        }
        if (alpha < FULL_ALPHA) {
            canvas.saveLayerAlpha(-halfW, -halfH, halfW, halfH, alpha)
        }

        val shortSide = min(w, h)
        val radius = shortSide * CORNER_FRACTION
        val stroke = max(1f, shortSide * BORDER_FRACTION)
        cardRect.set(-halfW, -halfH, halfW, halfH)
        cardStrokePaint.strokeWidth = stroke
        canvas.drawRoundRect(cardRect, radius, radius, cardFillPaint)
        canvas.drawRoundRect(cardRect, radius, radius, cardStrokePaint)
        canvas.clipRect(cardRect)

        when (widget.presentation) {
            Presentation.VALUE -> drawValueCard(canvas, w, h, reading)
            Presentation.GAUGE -> drawGaugeCard(canvas, w, h, reading)
            Presentation.INDICATOR -> drawIndicatorCard(canvas, w, h, reading)
        }

        canvas.restoreToCount(saveCount)
    }

    private fun drawValueCard(canvas: Canvas, w: Float, h: Float, reading: FormattedHudReading) {
        val padX = w * PAD_X_FRACTION
        val padY = h * PAD_Y_FRACTION
        val innerW = max(1f, w - padX * 2f)
        val left = -w / 2f + padX

        labelPaint.textAlign = Paint.Align.LEFT
        labelPaint.textSize = fitTextSize(labelPaint, reading.label, innerW, h * LABEL_HEIGHT_FRACTION)
        val labelY = -h / 2f + padY - labelPaint.ascent()
        canvas.drawText(reading.label, left, labelY, labelPaint)

        valuePaint.textAlign = Paint.Align.LEFT
        val unit = reading.unitText.orEmpty()
        val maxValSize = h * VALUE_HEIGHT_FRACTION
        valuePaint.textSize = maxValSize
        unitPaint.textSize = maxValSize * UNIT_TO_VALUE_RATIO
        val gap = if (unit.isNotEmpty()) maxValSize * UNIT_GAP_RATIO else 0f
        val combined = valuePaint.measureText(reading.valueText) + gap + unitPaint.measureText(unit)
        if (combined > innerW && combined > 0f) {
            val scale = innerW / combined
            valuePaint.textSize *= scale
            unitPaint.textSize *= scale
        }
        val baseline = h / 2f - padY - valuePaint.descent()
        canvas.drawText(reading.valueText, left, baseline, valuePaint)
        if (unit.isNotEmpty()) {
            val unitX = left + valuePaint.measureText(reading.valueText) + gap * (valuePaint.textSize / maxValSize)
            canvas.drawText(unit, unitX, baseline, unitPaint)
        }
    }

    private fun drawGaugeCard(canvas: Canvas, w: Float, h: Float, reading: FormattedHudReading) {
        val shortSide = min(w, h)
        val stroke = max(MIN_STROKE_PX, shortSide * GAUGE_STROKE_FRACTION)
        val pad = stroke + shortSide * GAUGE_PAD_FRACTION
        val radius = max(MIN_STROKE_PX, (shortSide / 2f) - pad)
        val centerY = h * GAUGE_CENTER_Y_OFFSET
        arcRect.set(-radius, centerY - radius, radius, centerY + radius)

        trackPaint.strokeWidth = stroke
        canvas.drawArc(arcRect, GAUGE_START_DEG, GAUGE_SWEEP_DEG, false, trackPaint)

        val fraction = reading.gaugeFraction
        if (fraction != null && fraction > 0f) {
            arcPaint.strokeWidth = stroke
            arcPaint.color = if (fraction >= REDLINE_FRACTION) COLOR_REDLINE else COLOR_PRIMARY_ACCENT
            canvas.drawArc(arcRect, GAUGE_START_DEG, GAUGE_SWEEP_DEG * fraction, false, arcPaint)
        }

        val innerChord = radius * GAUGE_TEXT_WIDTH_RATIO
        valuePaint.textAlign = Paint.Align.CENTER
        valuePaint.textSize = fitTextSize(valuePaint, reading.valueText, innerChord, radius * GAUGE_VALUE_SIZE_RATIO)
        canvas.drawText(reading.valueText, 0f, centerY + valuePaint.textSize * TEXT_CENTER_BIAS, valuePaint)

        val caption = reading.unitText?.let { "${reading.label} · $it" } ?: reading.label
        labelPaint.textAlign = Paint.Align.CENTER
        labelPaint.textSize = fitTextSize(labelPaint, caption, w * GAUGE_CAPTION_WIDTH_FRACTION, h * GAUGE_LABEL_RATIO)
        canvas.drawText(caption, 0f, h / 2f - h * PAD_Y_FRACTION - labelPaint.descent(), labelPaint)
    }

    private fun drawIndicatorCard(canvas: Canvas, w: Float, h: Float, reading: FormattedHudReading) {
        val padX = w * PAD_X_FRACTION
        val dotRadius = min(h * INDICATOR_DOT_FRACTION, w * INDICATOR_MAX_W_FRACTION)
        val dotX = -w / 2f + padX + dotRadius
        lampPaint.color = when (reading.indicatorActive) {
            true -> COLOR_LAMP_ON
            false -> COLOR_LAMP_OFF
            null -> COLOR_GAUGE_TRACK
        }
        canvas.drawCircle(dotX, 0f, dotRadius, lampPaint)

        val textLeft = dotX + dotRadius + padX * INDICATOR_GAP_FACTOR
        val availW = max(1f, (w / 2f - padX) - textLeft)
        labelPaint.textAlign = Paint.Align.LEFT
        labelPaint.textSize = fitTextSize(labelPaint, reading.label, availW, h * INDICATOR_LABEL_RATIO)
        valuePaint.textAlign = Paint.Align.LEFT
        valuePaint.textSize = fitTextSize(valuePaint, reading.valueText, availW, h * INDICATOR_STATE_RATIO)

        val totalTextH = labelPaint.textSize + valuePaint.textSize + h * INDICATOR_LINE_GAP
        val topBaseline = -totalTextH / 2f + labelPaint.textSize
        val stateBaseline = topBaseline + h * INDICATOR_LINE_GAP + valuePaint.textSize
        canvas.drawText(reading.label, textLeft, topBaseline, labelPaint)
        canvas.drawText(reading.valueText, textLeft, stateBaseline, valuePaint)
    }

    private fun fitTextSize(paint: Paint, text: String, maxWidth: Float, targetSize: Float): Float {
        val base = max(MIN_TEXT_PX, targetSize)
        paint.textSize = base
        if (text.isEmpty()) return base
        val measured = paint.measureText(text)
        return if (measured > maxWidth && measured > 0f) max(MIN_TEXT_PX, base * (maxWidth / measured)) else base
    }

    companion object {
        // DESIGN.md dark surface & semantic tokens for high-contrast video readability
        internal const val COLOR_CARD_FILL = 0xD916181C.toInt()
        internal const val COLOR_CARD_BORDER = 0x66DEE1E6
        internal const val COLOR_VALUE = 0xFFFFFFFF.toInt()
        internal const val COLOR_LABEL = 0xFFA8B8CC.toInt()
        internal const val COLOR_PRIMARY_ACCENT = 0xFF4D88FF.toInt()
        internal const val COLOR_GAUGE_TRACK = 0x44DEE1E6
        internal const val COLOR_REDLINE = 0xFFCF202F.toInt()
        internal const val COLOR_LAMP_ON = 0xFF05B169.toInt()
        internal const val COLOR_LAMP_OFF = 0xFF475569.toInt()

        private const val FULL_ALPHA = 255
        private const val MIN_DRAW_PX = 4f
        private const val MIN_TEXT_PX = 6f
        private const val MIN_STROKE_PX = 2f
        private const val CORNER_FRACTION = 0.16f
        private const val BORDER_FRACTION = 0.018f
        private const val PAD_X_FRACTION = 0.08f
        private const val PAD_Y_FRACTION = 0.10f
        private const val LABEL_HEIGHT_FRACTION = 0.20f
        private const val VALUE_HEIGHT_FRACTION = 0.44f
        private const val UNIT_TO_VALUE_RATIO = 0.42f
        private const val UNIT_GAP_RATIO = 0.14f
        private const val GAUGE_START_DEG = 150f
        private const val GAUGE_SWEEP_DEG = 240f
        private const val GAUGE_STROKE_FRACTION = 0.085f
        private const val GAUGE_PAD_FRACTION = 0.08f
        private const val GAUGE_CENTER_Y_OFFSET = -0.04f
        private const val GAUGE_TEXT_WIDTH_RATIO = 1.35f
        private const val GAUGE_VALUE_SIZE_RATIO = 0.52f
        private const val GAUGE_CAPTION_WIDTH_FRACTION = 0.86f
        private const val GAUGE_LABEL_RATIO = 0.13f
        private const val TEXT_CENTER_BIAS = 0.34f
        private const val REDLINE_FRACTION = 0.85f
        private const val INDICATOR_DOT_FRACTION = 0.18f
        private const val INDICATOR_MAX_W_FRACTION = 0.10f
        private const val INDICATOR_GAP_FACTOR = 0.7f
        private const val INDICATOR_LABEL_RATIO = 0.24f
        private const val INDICATOR_STATE_RATIO = 0.30f
        private const val INDICATOR_LINE_GAP = 0.06f
    }
}
