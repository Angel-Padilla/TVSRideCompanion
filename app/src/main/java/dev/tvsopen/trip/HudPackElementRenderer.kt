package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.max
import kotlin.math.min

/**
 * Zero-allocation [Canvas] renderer for [HudDesignPack]-styled HUD widgets, supporting
 * custom SVG icons, custom TTF/OTF fonts + typography decorations (`bold`, `italic`,
 * `scratched`, `underline`, `uppercase`, `letterSpacing`, `outline`, `shadow`), and all
 * four intra-element layout modes (`column`, `inline`, `two_column`, `percentage`).
 */
@Suppress("TooManyFunctions") // cohesive layout engine covering column, inline, two-column, and percentage slots
internal class HudPackElementRenderer {
    private val contentRect = RectF()
    private val leftColRect = RectF()
    private val rightColRect = RectF()
    private val iconBounds = RectF()
    private val svgScratchPath = Path()
    private val svgMatrix = Matrix()

    private val svgFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val svgStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** Draw a pack-styled [dev.tvsopen.protocol.Presentation.VALUE] card (or overlay slots for Gauge/Bar). */
    @Suppress("LongParameterList") // internal draw entry receiving bounds, reading, text palette, and pack style
    fun drawSlots(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        textStyle: HudTextStyle,
        style: HudResolvedElementStyle,
    ) {
        val pad = style.card.paddingPct ?: HudPaddingPct()
        contentRect.set(
            -w * HALF + w * (pad.left / PCT_SCALE),
            -h * HALF + h * (pad.top / PCT_SCALE),
            w * HALF - w * (pad.right / PCT_SCALE),
            h * HALF - h * (pad.bottom / PCT_SCALE),
        )
        if (contentRect.width() < MIN_BOX_PX || contentRect.height() < MIN_BOX_PX) return

        val tf = style.typefaces
        resetTextPaint(labelPaint, textStyle.textArgb, Typeface.SANS_SERIF, Typeface.BOLD, tf.label)
        resetTextPaint(valuePaint, textStyle.valueArgb, Typeface.MONOSPACE, Typeface.BOLD, tf.value)
        resetTextPaint(unitPaint, textStyle.unitArgb, Typeface.SANS_SERIF, Typeface.NORMAL, tf.unit)

        val spec = style.layout ?: HudInnerLayoutSpec()
        when (spec.mode) {
            HudInnerLayoutMode.COLUMN -> drawColumnMode(canvas, w, h, contentRect, reading, textStyle, style, spec)
            HudInnerLayoutMode.INLINE -> drawInlineMode(canvas, w, h, reading, textStyle, style, spec)
            HudInnerLayoutMode.TWO_COLUMN -> drawTwoColumnMode(canvas, w, h, reading, textStyle, style, spec)
            HudInnerLayoutMode.PERCENTAGE -> drawPercentageMode(canvas, w, h, reading, textStyle, style, spec)
        }
    }

    fun drawPackSvgIcon(
        canvas: Canvas,
        bounds: RectF,
        icon: HudResolvedPackIcon,
        stateColorArgb: Int,
        alphaFraction: Float = 1f,
    ) {
        icon.asset.draw(
            canvas = canvas,
            bounds = bounds,
            tintMode = icon.tintMode,
            stateColorArgb = stateColorArgb,
            alphaFraction = alphaFraction,
            fillPaint = svgFillPaint,
            strokePaint = svgStrokePaint,
            scratchPath = svgScratchPath,
            matrix = svgMatrix,
        )
    }

    @Suppress("LongParameterList") // renders stacked rows inside a full or half-column box
    private fun drawColumnMode(
        canvas: Canvas,
        w: Float,
        h: Float,
        box: RectF,
        reading: FormattedHudReading,
        textStyle: HudTextStyle,
        style: HudResolvedElementStyle,
        spec: HudInnerLayoutSpec,
        activeSlots: List<HudInnerSlot> = spec.order,
        alignOverride: HudHAlign = spec.align,
    ) {
        val boxW = max(1f, box.width())
        val boxH = max(1f, box.height())
        val activeIcon = style.icon.takeIf { HudInnerSlot.ICON in activeSlots }
        val labelText = slotTextIfActive(HudInnerSlot.LABEL, activeSlots, reading.label, style.typefaces.label)
        val valueText = slotTextIfActive(HudInnerSlot.VALUE, activeSlots, reading.valueText, style.typefaces.value)
        val unitText = slotTextIfActive(
            HudInnerSlot.UNIT,
            activeSlots,
            reading.unitText.orEmpty(),
            style.typefaces.unit,
        )

        val hasHeader = activeIcon != null || labelText.isNotEmpty()
        if (hasHeader) {
            val iconSide = if (activeIcon != null) min(boxW * COL_ICON_MAX_W_RATIO, h * COL_ICON_H_RATIO) else 0f
            val iconGap = if (activeIcon != null && labelText.isNotEmpty()) w * (spec.gapPct / PCT_SCALE) else 0f
            drawColumnHeaderBand(
                canvas = canvas,
                h = h,
                box = box,
                align = alignOverride,
                icon = activeIcon,
                iconSide = iconSide,
                iconGap = iconGap,
                iconTintArgb = textStyle.textArgb,
                labelText = labelText,
                labelFont = style.typefaces.label,
            )
        }

        if (valueText.isNotEmpty() || unitText.isNotEmpty()) {
            drawColumnReadoutBand(
                canvas = canvas,
                h = h,
                box = box,
                boxH = boxH,
                align = alignOverride,
                centerVertically = !hasHeader,
                valueText = valueText,
                unitText = unitText,
                typefaces = style.typefaces,
            )
        }
    }

    private fun slotTextIfActive(
        slot: HudInnerSlot,
        activeSlots: List<HudInnerSlot>,
        raw: String,
        font: HudResolvedSlotFont,
    ): String = if (slot in activeSlots) formatSlotCase(raw, font) else ""

    @Suppress("LongParameterList") // draws icon + label in the upper band of a column box
    private fun drawColumnHeaderBand(
        canvas: Canvas,
        h: Float,
        box: RectF,
        align: HudHAlign,
        icon: HudResolvedPackIcon?,
        iconSide: Float,
        iconGap: Float,
        iconTintArgb: Int,
        labelText: String,
        labelFont: HudResolvedSlotFont,
    ) {
        val availLabelW = max(1f, box.width() - iconSide - iconGap)
        labelPaint.textAlign = Paint.Align.LEFT
        val targetSize = h * (labelFont.sizeFraction ?: DEFAULT_LABEL_H_FRAC)
        labelPaint.textSize = fitTextWidth(labelPaint, labelText, availLabelW, targetSize)
        val labelW = measureOrZero(labelPaint, labelText)
        val totalW = iconSide + iconGap + labelW
        val startX = alignedStartX(box, totalW, align)
        val bandH = max(iconSide, -labelPaint.ascent() + labelPaint.descent())
        val topY = box.top

        var cursorX = startX
        if (icon != null && iconSide > 0f) {
            val iy = topY + (bandH - iconSide) * HALF
            iconBounds.set(cursorX, iy, cursorX + iconSide, iy + iconSide)
            drawPackSvgIcon(canvas, iconBounds, icon, iconTintArgb)
            cursorX += iconSide + iconGap
        }
        if (labelText.isNotEmpty()) {
            val textH = -labelPaint.ascent() + labelPaint.descent()
            val baseline = topY + (bandH - textH) * HALF - labelPaint.ascent()
            drawStyledBarText(canvas, labelText, cursorX, baseline, labelPaint, labelFont)
        }
    }

    @Suppress("LongParameterList") // draws value + unit in the lower (or centered) band of a column box
    private fun drawColumnReadoutBand(
        canvas: Canvas,
        h: Float,
        box: RectF,
        boxH: Float,
        align: HudHAlign,
        centerVertically: Boolean,
        valueText: String,
        unitText: String,
        typefaces: HudResolvedTypefaces,
    ) {
        valuePaint.textAlign = Paint.Align.LEFT
        unitPaint.textAlign = Paint.Align.LEFT
        val baseValSize = max(MIN_TEXT_PX, h * (typefaces.value.sizeFraction ?: DEFAULT_VALUE_H_FRAC))
        val baseUnitSize = max(
            MIN_TEXT_PX,
            typefaces.unit.sizeFraction?.let { h * it } ?: (baseValSize * DEFAULT_UNIT_TO_VAL_RATIO),
        )
        valuePaint.textSize = min(baseValSize, boxH * MAX_COL_VAL_BOX_RATIO)
        unitPaint.textSize = min(baseUnitSize, boxH * MAX_COL_VAL_BOX_RATIO)

        val bothNonEmpty = valueText.isNotEmpty() && unitText.isNotEmpty()
        val unitGap0 = if (bothNonEmpty) valuePaint.textSize * UNIT_GAP_RATIO else 0f
        val combined0 = measureOrZero(valuePaint, valueText) + unitGap0 + measureOrZero(unitPaint, unitText)
        if (combined0 > box.width() && combined0 > 0f) {
            val scale = box.width() / combined0
            valuePaint.textSize = max(MIN_TEXT_PX, valuePaint.textSize * scale)
            unitPaint.textSize = max(MIN_TEXT_PX, unitPaint.textSize * scale)
        }

        val gap = if (bothNonEmpty) valuePaint.textSize * UNIT_GAP_RATIO else 0f
        val valW = measureOrZero(valuePaint, valueText)
        val totalW = valW + gap + measureOrZero(unitPaint, unitText)
        val startX = alignedStartX(box, totalW, align)
        val activePaint = if (valueText.isNotEmpty()) valuePaint else unitPaint
        val baseline = if (centerVertically) {
            box.centerY() + (-activePaint.ascent() - activePaint.descent()) * HALF
        } else {
            box.bottom - activePaint.descent()
        }

        drawStyledBarText(canvas, valueText, startX, baseline, valuePaint, typefaces.value)
        drawStyledBarText(canvas, unitText, startX + valW + gap, baseline, unitPaint, typefaces.unit)
    }

    @Suppress("LongParameterList") // renders active slots along a single horizontal baseline or centerline
    private fun drawInlineMode(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        textStyle: HudTextStyle,
        style: HudResolvedElementStyle,
        spec: HudInnerLayoutSpec,
    ) {
        val availW = max(1f, contentRect.width())
        val availH = max(1f, contentRect.height())
        val labelText = formatSlotCase(reading.label, style.typefaces.label)
        val valueText = formatSlotCase(reading.valueText, style.typefaces.value)
        val unitText = formatSlotCase(reading.unitText.orEmpty(), style.typefaces.unit)

        configureInlinePaints(h, availH, style.typefaces)
        var iconSide = min(availH * INLINE_ICON_H_RATIO, w * INLINE_ICON_W_RATIO)
        var gap = w * (spec.gapPct / PCT_SCALE)

        val present = filterPresentInlineSlots(spec.order, style.icon != null, labelText, valueText, unitText)
        if (present.isEmpty()) return

        val rawWidths = FloatArray(present.size) { idx ->
            measureInlineSlot(present[idx], iconSide, labelText, valueText, unitText)
        }
        val rawTotal = rawWidths.sum() + gap * (present.size - 1)
        if (rawTotal > availW && rawTotal > 0f) {
            val scale = availW / rawTotal
            labelPaint.textSize = max(MIN_TEXT_PX, labelPaint.textSize * scale)
            valuePaint.textSize = max(MIN_TEXT_PX, valuePaint.textSize * scale)
            unitPaint.textSize = max(MIN_TEXT_PX, unitPaint.textSize * scale)
            iconSide *= scale
            gap *= scale
        }

        val finalWidths = FloatArray(present.size) { idx ->
            measureInlineSlot(present[idx], iconSide, labelText, valueText, unitText)
        }
        val totalW = finalWidths.sum() + gap * (present.size - 1)
        var cursorX = alignedStartX(contentRect, totalW, spec.align)
        val centerY = contentRect.centerY()
        val sharedBaseline = centerY + (-valuePaint.ascent() - valuePaint.descent()) * HALF

        for (i in present.indices) {
            drawSingleInlineSlot(
                canvas = canvas,
                slot = present[i],
                cursorX = cursorX,
                centerY = centerY,
                sharedBaseline = sharedBaseline,
                iconSide = iconSide,
                vAlign = spec.verticalAlign,
                labelText = labelText,
                valueText = valueText,
                unitText = unitText,
                textStyle = textStyle,
                style = style,
            )
            cursorX += finalWidths[i] + gap
        }
    }

    private fun configureInlinePaints(h: Float, availH: Float, typefaces: HudResolvedTypefaces) {
        val maxInlinePx = availH * INLINE_MAX_H_RATIO
        labelPaint.textAlign = Paint.Align.LEFT
        valuePaint.textAlign = Paint.Align.LEFT
        unitPaint.textAlign = Paint.Align.LEFT
        labelPaint.textSize = min(maxInlinePx, h * (typefaces.label.sizeFraction ?: INLINE_LABEL_FRAC))
        valuePaint.textSize = min(maxInlinePx, h * (typefaces.value.sizeFraction ?: INLINE_VALUE_FRAC))
        val targetUnitPx = typefaces.unit.sizeFraction?.let { h * it }
            ?: (valuePaint.textSize * DEFAULT_UNIT_TO_VAL_RATIO)
        unitPaint.textSize = min(maxInlinePx, targetUnitPx)
    }

    private fun filterPresentInlineSlots(
        order: List<HudInnerSlot>,
        hasIcon: Boolean,
        labelText: String,
        valueText: String,
        unitText: String,
    ): List<HudInnerSlot> = order.filter { slot ->
        when (slot) {
            HudInnerSlot.ICON -> hasIcon
            HudInnerSlot.LABEL -> labelText.isNotEmpty()
            HudInnerSlot.VALUE -> valueText.isNotEmpty()
            HudInnerSlot.UNIT -> unitText.isNotEmpty()
        }
    }

    @Suppress("LongParameterList") // draws one slot at cursorX along the inline row
    private fun drawSingleInlineSlot(
        canvas: Canvas,
        slot: HudInnerSlot,
        cursorX: Float,
        centerY: Float,
        sharedBaseline: Float,
        iconSide: Float,
        vAlign: HudVAlign,
        labelText: String,
        valueText: String,
        unitText: String,
        textStyle: HudTextStyle,
        style: HudResolvedElementStyle,
    ) {
        when (slot) {
            HudInnerSlot.ICON -> style.icon?.let { ic ->
                iconBounds.set(cursorX, centerY - iconSide * HALF, cursorX + iconSide, centerY + iconSide * HALF)
                drawPackSvgIcon(canvas, iconBounds, ic, textStyle.textArgb)
            }
            HudInnerSlot.LABEL -> drawStyledBarText(
                canvas,
                labelText,
                cursorX,
                resolveInlineTextY(labelPaint, centerY, sharedBaseline, vAlign),
                labelPaint,
                style.typefaces.label,
            )
            HudInnerSlot.VALUE -> drawStyledBarText(
                canvas,
                valueText,
                cursorX,
                resolveInlineTextY(valuePaint, centerY, sharedBaseline, vAlign),
                valuePaint,
                style.typefaces.value,
            )
            HudInnerSlot.UNIT -> drawStyledBarText(
                canvas,
                unitText,
                cursorX,
                resolveInlineTextY(unitPaint, centerY, sharedBaseline, vAlign),
                unitPaint,
                style.typefaces.unit,
            )
        }
    }

    private fun measureInlineSlot(
        slot: HudInnerSlot,
        iconSide: Float,
        labelText: String,
        valueText: String,
        unitText: String,
    ): Float = when (slot) {
        HudInnerSlot.ICON -> iconSide
        HudInnerSlot.LABEL -> labelPaint.measureText(labelText)
        HudInnerSlot.VALUE -> valuePaint.measureText(valueText)
        HudInnerSlot.UNIT -> unitPaint.measureText(unitText)
    }

    private fun resolveInlineTextY(paint: Paint, centerY: Float, sharedBaseline: Float, vAlign: HudVAlign): Float =
        if (vAlign == HudVAlign.BASELINE) {
            sharedBaseline
        } else {
            centerY + (-paint.ascent() - paint.descent()) * HALF
        }

    @Suppress("LongParameterList") // splits contentRect into left and right percentage columns
    private fun drawTwoColumnMode(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        textStyle: HudTextStyle,
        style: HudResolvedElementStyle,
        spec: HudInnerLayoutSpec,
    ) {
        val colGap = w * (spec.gapPct / PCT_SCALE)
        val splitX = contentRect.left + contentRect.width() * (spec.splitPct / PCT_SCALE)
        val leftRight = max(contentRect.left + 1f, splitX - colGap * HALF)
        val rightLeft = min(contentRect.right - 1f, splitX + colGap * HALF)
        leftColRect.set(contentRect.left, contentRect.top, leftRight, contentRect.bottom)
        rightColRect.set(rightLeft, contentRect.top, contentRect.right, contentRect.bottom)

        drawColumnMode(
            canvas = canvas,
            w = w,
            h = h,
            box = leftColRect,
            reading = reading,
            textStyle = textStyle,
            style = style,
            spec = spec,
            activeSlots = spec.leftColumn.slots,
            alignOverride = spec.leftColumn.align,
        )
        drawColumnMode(
            canvas = canvas,
            w = w,
            h = h,
            box = rightColRect,
            reading = reading,
            textStyle = textStyle,
            style = style,
            spec = spec,
            activeSlots = spec.rightColumn.slots,
            alignOverride = spec.rightColumn.align,
        )
    }

    @Suppress("LongParameterList") // places each slot at exact 0..100% coordinates inside widget bounds
    private fun drawPercentageMode(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        textStyle: HudTextStyle,
        style: HudResolvedElementStyle,
        spec: HudInnerLayoutSpec,
    ) {
        for ((slot, placement) in spec.slots) {
            if (!placement.visible) continue
            val px = -w * HALF + w * (placement.xPct / PCT_SCALE)
            val py = -h * HALF + h * (placement.yPct / PCT_SCALE)
            when (slot) {
                HudInnerSlot.ICON -> style.icon?.let { ic ->
                    val iw = max(MIN_BOX_PX, w * (placement.wPct / PCT_SCALE))
                    val ih = max(MIN_BOX_PX, h * (placement.hPct / PCT_SCALE))
                    positionAnchoredBox(px, py, iw, ih, placement.anchor, iconBounds)
                    drawPackSvgIcon(canvas, iconBounds, ic, textStyle.textArgb)
                }
                HudInnerSlot.LABEL -> drawPercentageTextSlot(
                    canvas = canvas,
                    w = w,
                    h = h,
                    rawText = reading.label,
                    px = px,
                    py = py,
                    placement = placement,
                    paint = labelPaint,
                    font = style.typefaces.label,
                    fallbackFrac = DEFAULT_LABEL_H_FRAC,
                )
                HudInnerSlot.VALUE -> drawPercentageTextSlot(
                    canvas = canvas,
                    w = w,
                    h = h,
                    rawText = reading.valueText,
                    px = px,
                    py = py,
                    placement = placement,
                    paint = valuePaint,
                    font = style.typefaces.value,
                    fallbackFrac = DEFAULT_VALUE_H_FRAC,
                )
                HudInnerSlot.UNIT -> drawPercentageTextSlot(
                    canvas = canvas,
                    w = w,
                    h = h,
                    rawText = reading.unitText.orEmpty(),
                    px = px,
                    py = py,
                    placement = placement,
                    paint = unitPaint,
                    font = style.typefaces.unit,
                    fallbackFrac = DEFAULT_UNIT_H_FRAC,
                )
            }
        }
    }

    @Suppress("LongParameterList") // renders one percentage-anchored text slot with auto-fit maxWidthPct
    private fun drawPercentageTextSlot(
        canvas: Canvas,
        w: Float,
        h: Float,
        rawText: String,
        px: Float,
        py: Float,
        placement: HudSlotPlacementPct,
        paint: Paint,
        font: HudResolvedSlotFont,
        fallbackFrac: Float,
    ) {
        val text = formatSlotCase(rawText, font)
        if (text.isEmpty()) return
        val sizeFrac = placement.sizePct?.let { it / PCT_SCALE } ?: font.sizeFraction ?: fallbackFrac
        val maxW = max(1f, w * (placement.maxWidthPct / PCT_SCALE))
        paint.textAlign = Paint.Align.LEFT
        paint.textSize = fitTextWidth(paint, text, maxW, h * sizeFrac)
        val measuredW = paint.measureText(text)
        val drawX = resolveAnchoredTextLeft(px, measuredW, placement.anchor, placement.align)
        val baseline = resolveAnchoredBaseline(py, paint, placement.anchor)
        drawStyledBarText(canvas, text, drawX, baseline, paint, font)
    }

    @Suppress("LongParameterList") // populates out RectF around anchor point (px, py)
    private fun positionAnchoredBox(px: Float, py: Float, bw: Float, bh: Float, anchor: HudSlotAnchor, out: RectF) {
        val left = when (anchor) {
            HudSlotAnchor.TOP_LEFT, HudSlotAnchor.CENTER_LEFT,
            HudSlotAnchor.BOTTOM_LEFT, HudSlotAnchor.BASELINE_LEFT -> px
            HudSlotAnchor.TOP_RIGHT, HudSlotAnchor.CENTER_RIGHT,
            HudSlotAnchor.BOTTOM_RIGHT, HudSlotAnchor.BASELINE_RIGHT -> px - bw
            else -> px - bw * HALF
        }
        val top = when (anchor) {
            HudSlotAnchor.TOP_LEFT, HudSlotAnchor.TOP_CENTER, HudSlotAnchor.TOP_RIGHT -> py
            HudSlotAnchor.BOTTOM_LEFT, HudSlotAnchor.BOTTOM_CENTER, HudSlotAnchor.BOTTOM_RIGHT,
            HudSlotAnchor.BASELINE_LEFT, HudSlotAnchor.BASELINE_CENTER, HudSlotAnchor.BASELINE_RIGHT -> py - bh
            else -> py - bh * HALF
        }
        out.set(left, top, left + bw, top + bh)
    }

    private fun resolveAnchoredTextLeft(px: Float, textW: Float, anchor: HudSlotAnchor, align: HudHAlign): Float =
        when (anchor) {
            HudSlotAnchor.TOP_LEFT, HudSlotAnchor.CENTER_LEFT,
            HudSlotAnchor.BOTTOM_LEFT, HudSlotAnchor.BASELINE_LEFT -> px
            HudSlotAnchor.TOP_RIGHT, HudSlotAnchor.CENTER_RIGHT,
            HudSlotAnchor.BOTTOM_RIGHT, HudSlotAnchor.BASELINE_RIGHT -> px - textW
            else -> when (align) {
                HudHAlign.LEFT -> px - textW * HALF
                HudHAlign.RIGHT -> px - textW
                HudHAlign.CENTER -> px - textW * HALF
            }
        }

    private fun resolveAnchoredBaseline(py: Float, paint: Paint, anchor: HudSlotAnchor): Float = when (anchor) {
        HudSlotAnchor.TOP_LEFT, HudSlotAnchor.TOP_CENTER, HudSlotAnchor.TOP_RIGHT -> py - paint.ascent()
        HudSlotAnchor.BOTTOM_LEFT, HudSlotAnchor.BOTTOM_CENTER, HudSlotAnchor.BOTTOM_RIGHT -> py - paint.descent()
        HudSlotAnchor.BASELINE_LEFT, HudSlotAnchor.BASELINE_CENTER, HudSlotAnchor.BASELINE_RIGHT -> py
        else -> py + (-paint.ascent() - paint.descent()) * HALF
    }

    private fun alignedStartX(box: RectF, contentW: Float, align: HudHAlign): Float = when (align) {
        HudHAlign.LEFT -> box.left
        HudHAlign.CENTER -> box.left + (box.width() - contentW) * HALF
        HudHAlign.RIGHT -> box.right - contentW
    }

    private fun measureOrZero(paint: Paint, text: String): Float =
        if (text.isNotEmpty()) paint.measureText(text) else 0f

    private fun fitTextWidth(paint: Paint, text: String, maxWidth: Float, targetSize: Float): Float {
        val base = max(MIN_TEXT_PX, targetSize)
        paint.textSize = base
        if (text.isEmpty()) return base
        val measured = paint.measureText(text)
        return if (measured > maxWidth && measured > 0f) max(MIN_TEXT_PX, base * (maxWidth / measured)) else base
    }

    companion object {
        private const val HALF = 0.5f
        private const val PCT_SCALE = 100f
        private const val MIN_BOX_PX = 2f
        private const val MIN_TEXT_PX = 6f
        private const val DEFAULT_LABEL_H_FRAC = 0.21f
        private const val DEFAULT_VALUE_H_FRAC = 0.48f
        private const val DEFAULT_UNIT_H_FRAC = 0.20f
        private const val DEFAULT_UNIT_TO_VAL_RATIO = 0.44f
        private const val UNIT_GAP_RATIO = 0.14f
        private const val COL_ICON_MAX_W_RATIO = 0.28f
        private const val COL_ICON_H_RATIO = 0.26f
        private const val MAX_COL_VAL_BOX_RATIO = 0.72f
        private const val INLINE_MAX_H_RATIO = 0.78f
        private const val INLINE_LABEL_FRAC = 0.28f
        private const val INLINE_VALUE_FRAC = 0.46f
        private const val INLINE_ICON_H_RATIO = 0.62f
        private const val INLINE_ICON_W_RATIO = 0.18f
    }
}
