package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import dev.tvsopen.nav.maps.OsmTileStore
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.SignalCatalog
import dev.tvsopen.protocol.SignalDef
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Snapshot of what the HUD renderer draws for one video timestamp. */
data class HudFrame(
    val catalog: SignalCatalog?,
    val layout: HudLayout,
    val timeline: TripTimeline?,
    val journalTimeUs: Long,
)

/** Effective ARGB colors (including per-element text/value opacity) for HUD label/unit text and value readouts. */
data class HudTextStyle(
    val textArgb: Int = HudCanvasRenderer.COLOR_LABEL,
    val valueArgb: Int = HudCanvasRenderer.COLOR_VALUE,
    val unitArgb: Int = textArgb,
)

/**
 * Shared Android [Canvas] renderer for trip HUD overlays.
 *
 * Used identically by the interactive Review preview and Media3's dynamic
 * `BitmapOverlay` during MP4 export. All strokes, corner radii, vector icons,
 * and text sizes scale from each widget's pixel rectangle, so a layout rendered
 * on a fitted phone viewport matches the full-resolution exported video 1:1.
 *
 * Single-threaded per instance (reuses [Paint], [RectF], [Path], and style
 * sub-renderers to avoid per-frame allocations during playback and encoding).
 */
@Suppress("TooManyFunctions") // top-level Canvas dispatcher across all HUD widget presentations and Design Packs
class HudCanvasRenderer(
    tileStore: OsmTileStore? = null,
    var designPackStore: HudDesignPackStore? = null,
    onTileLoaded: (() -> Unit)? = null,
) {
    private val cardRect = RectF()
    private val iconRect = RectF()
    private val customBarTrackRect = RectF()
    private val cardClipPath = Path()
    private val iconScratchPath = Path()
    private val gaugeRenderer = HudGaugeRenderer()
    private val barRenderer = HudBarRenderer()
    private val thresholdRenderer = HudThresholdRenderer()
    private val packRenderer = HudPackElementRenderer()
    private val miniMapRenderer = HudMiniMapRenderer(tileStore = tileStore, onTileLoaded = onTileLoaded)

    private val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = COLOR_CARD_FILL
    }
    private val cardStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = COLOR_CARD_BORDER
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
        if (viewport.width <= 0f || viewport.height <= 0f) return
        for (widget in frame.layout.orderedWidgets()) {
            renderOne(canvas, viewport, frame, widget)
        }
    }

    private fun renderOne(
        canvas: Canvas,
        viewport: VideoViewport,
        frame: HudFrame,
        widget: HudWidget,
    ) {
        val signal = PhoneGpsSignals.resolveSignal(frame.catalog, widget.signalId) ?: return
        val raw = frame.timeline?.rawAt(signal, frame.journalTimeUs)
        val alpha = resolveWidgetAlpha(widget, signal, raw, frame)
        if (alpha > 0) {
            val showLostMark = frame.layout.showLostFrameWarning &&
                isLostHoldForWidget(frame.timeline, signal, widget.presentation, frame.journalTimeUs)
            val reading = HudValueFormatter.format(signal, raw, invertBoolean = widget.invertBoolean)
            drawWidget(canvas, viewport, frame, widget, signal, raw, reading, alpha, showLostMark)
        }
    }

    private fun resolveWidgetAlpha(
        widget: HudWidget,
        signal: SignalDef,
        raw: Long?,
        frame: HudFrame,
    ): Int {
        val baseOpacity = widget.opacity.coerceIn(0f, 1f)
        val missingData = if (widget.presentation == Presentation.MINIMAP) {
            frame.timeline?.gpsTrack?.poseAt(frame.journalTimeUs) == null
        } else {
            raw == null
        }
        return when {
            widget.presentation == Presentation.EPHEMERAL -> {
                val ephemeral = frame.timeline
                    ?.ephemeralAlphaAt(signal, frame.journalTimeUs, invert = widget.invertBoolean)
                    ?: 0f
                (baseOpacity * ephemeral * FULL_ALPHA).roundToInt()
            }
            missingData && widget.whenMissing == MissingValueBehavior.HIDE -> 0
            else -> (baseOpacity * FULL_ALPHA).roundToInt()
        }
    }

    @Suppress("LongParameterList") // internal draw pipeline passing resolved widget, reading, alpha, and stale mark
    private fun drawWidget(
        canvas: Canvas,
        viewport: VideoViewport,
        frame: HudFrame,
        widget: HudWidget,
        signal: SignalDef,
        raw: Long?,
        reading: FormattedHudReading,
        alpha: Int,
        showLostFrameMark: Boolean,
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

        val activePack = designPackStore?.resolvePack(frame.layout.designPackId, widget.designPackId)
        val packStyle = activePack?.resolveStyle(signal, widget.presentation)

        cardRect.set(-halfW, -halfH, halfW, halfH)
        val cornerRadius = drawCardBackground(canvas, w, h, widget.backgroundOpacity, packStyle?.card)
        if (cornerRadius > 0f && packStyle != null) {
            cardClipPath.reset()
            cardClipPath.addRoundRect(cardRect, cornerRadius, cornerRadius, Path.Direction.CW)
            canvas.clipPath(cardClipPath)
        } else {
            canvas.clipRect(cardRect)
        }

        val textStyle = resolveTextStyle(widget, packStyle)
        dispatchWidgetPresentation(canvas, w, h, frame, widget, signal, raw, reading, textStyle, packStyle)
        if (showLostFrameMark) {
            drawLostFrameCornerMark(canvas, w, h)
        }

        canvas.restoreToCount(saveCount)
    }

    @Suppress("LongParameterList") // dispatches active widget presentation after clipping and alpha layer setup
    private fun dispatchWidgetPresentation(
        canvas: Canvas,
        w: Float,
        h: Float,
        frame: HudFrame,
        widget: HudWidget,
        signal: SignalDef,
        raw: Long?,
        reading: FormattedHudReading,
        textStyle: HudTextStyle,
        packStyle: HudResolvedElementStyle?,
    ) {
        when (widget.presentation) {
            Presentation.VALUE -> if (packStyle != null) {
                packRenderer.drawSlots(canvas, w, h, reading, textStyle, packStyle)
            } else {
                drawValueCard(canvas, w, h, reading, textStyle)
            }
            Presentation.GAUGE -> drawGaugePresentation(canvas, w, h, reading, widget, textStyle, packStyle)
            Presentation.BAR -> drawBarPresentation(canvas, w, h, reading, widget, textStyle, packStyle)
            Presentation.THRESHOLD ->
                thresholdRenderer.draw(canvas, w, h, signal, raw, widget, packStyle, packRenderer)
            Presentation.MINIMAP -> miniMapRenderer.draw(
                canvas = canvas,
                w = w,
                h = h,
                track = frame.timeline?.gpsTrack,
                journalTimeUs = frame.journalTimeUs,
                widget = widget,
                textStyle = textStyle,
                highlights = frame.timeline?.mapHighlights.orEmpty(),
            )
            Presentation.ICON -> drawBooleanIconCard(
                canvas = canvas,
                w = w,
                h = h,
                signal = signal,
                widget = widget,
                active = reading.indicatorActive == true,
                applyStateOpacity = true,
                packStyle = packStyle,
            )
            Presentation.EPHEMERAL -> drawBooleanIconCard(
                canvas = canvas,
                w = w,
                h = h,
                signal = signal,
                widget = widget,
                active = true,
                applyStateOpacity = false,
                packStyle = packStyle,
            )
        }
    }

    private fun drawLostFrameCornerMark(canvas: Canvas, w: Float, h: Float) {
        val shortSide = min(w, h)
        val size = max(MIN_LOST_MARK_PX, shortSide * LOST_MARK_SIZE_FRACTION)
        val inset = max(1f, shortSide * LOST_MARK_INSET_FRACTION)
        val right = w / 2f - inset
        val top = -h / 2f + inset
        iconRect.set(right - size, top, right, top + size)
        HudBooleanIcons.drawIcon(
            canvas = canvas,
            icon = HudBooleanIcon.WARNING,
            bounds = iconRect,
            colorArgb = HudBooleanIcons.COLOR_ON_AMBER,
            paint = iconPaint,
            scratchPath = iconScratchPath,
        )
    }

    @Suppress("LongParameterList") // dispatches radial Gauge rendering with optional Design Pack palette & slot layout
    private fun drawGaugePresentation(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        widget: HudWidget,
        textStyle: HudTextStyle,
        packStyle: HudResolvedElementStyle?,
    ) {
        if (packStyle == null) {
            gaugeRenderer.draw(canvas, w, h, reading, widget.gaugeStyle, textStyle)
            return
        }
        val palette = buildGaugePalette(packStyle.gauge)
        val usePackSlots = packStyle.explicitElementLayout &&
            packStyle.layout?.mode == HudInnerLayoutMode.PERCENTAGE
        gaugeRenderer.draw(
            canvas = canvas,
            w = w,
            h = h,
            reading = reading,
            style = widget.gaugeStyle,
            textStyle = textStyle,
            palette = palette,
            drawBuiltInText = !usePackSlots,
            typefaces = packStyle.typefaces,
        )
        if (usePackSlots) {
            packRenderer.drawSlots(canvas, w, h, reading, textStyle, packStyle)
        }
    }

    private fun buildGaugePalette(gp: HudGaugeThemePatch): GaugePalette = GaugePalette(
        trackArgb = gp.trackArgb ?: COLOR_GAUGE_TRACK,
        accentArgb = gp.accentArgb ?: COLOR_PRIMARY_ACCENT,
        redlineArgb = gp.redlineArgb ?: COLOR_REDLINE,
        needleArgb = gp.needleArgb,
        tickMajorArgb = gp.tickMajorArgb ?: COLOR_VALUE,
        tickMinorArgb = gp.tickMinorArgb ?: COLOR_LABEL,
        redlineFraction = gp.redlineFraction ?: GaugePalette.DEFAULT_GAUGE_REDLINE_FRACTION,
        strokeFractionOverride = gp.strokePct?.let { (it / PCT_SCALE).coerceIn(MIN_STROKE_FRAC, MAX_STROKE_FRAC) },
        centerXOffsetFraction = gp.centerXPct?.let { (it - HALF_PCT) / PCT_SCALE } ?: 0f,
        centerYOffsetOverride = gp.centerYPct?.let { (it - HALF_PCT) / PCT_SCALE },
        radiusScale = gp.radiusScale ?: 1f,
    )

    @Suppress("LongParameterList") // dispatches directional Bar rendering with optional Design Pack palette & track box
    private fun drawBarPresentation(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        widget: HudWidget,
        textStyle: HudTextStyle,
        packStyle: HudResolvedElementStyle?,
    ) {
        if (packStyle == null) {
            barRenderer.draw(
                canvas = canvas,
                w = w,
                h = h,
                reading = reading,
                style = widget.barStyle,
                direction = widget.barDirection,
                textStyle = textStyle,
            )
            return
        }
        val bp = packStyle.bar
        val palette = BarPalette(
            trackArgb = bp.trackArgb ?: COLOR_GAUGE_TRACK,
            accentArgb = bp.accentArgb ?: COLOR_PRIMARY_ACCENT,
            redlineArgb = bp.redlineArgb ?: COLOR_REDLINE,
            tickMajorArgb = bp.tickMajorArgb ?: COLOR_LABEL,
            redlineFraction = bp.redlineFraction ?: BarPalette.DEFAULT_BAR_REDLINE_FRACTION,
            segmentCount = bp.segmentCount ?: BarPalette.DEFAULT_SEGMENT_COUNT,
        )
        val customBox = bp.trackBoxPct?.toWidgetLocalRect(w, h, customBarTrackRect)
        val usePackSlots = customBox != null ||
            (packStyle.explicitElementLayout && packStyle.layout?.mode == HudInnerLayoutMode.PERCENTAGE)
        barRenderer.draw(
            canvas = canvas,
            w = w,
            h = h,
            reading = reading,
            style = widget.barStyle,
            direction = widget.barDirection,
            textStyle = textStyle,
            palette = palette,
            customTrackBounds = customBox,
            drawBuiltInText = !usePackSlots,
            typefaces = packStyle.typefaces,
        )
        if (usePackSlots) {
            packRenderer.drawSlots(canvas, w, h, reading, textStyle, packStyle)
        }
    }

    private fun drawCardBackground(
        canvas: Canvas,
        w: Float,
        h: Float,
        backgroundOpacity: Float,
        cardPatch: HudCardThemePatch? = null,
    ): Float {
        val shortSide = min(w, h)
        val cornerFrac = cardPatch?.cornerRadiusPct?.let { (it / PCT_SCALE).coerceIn(0f, HALF_FRAC) } ?: CORNER_FRACTION
        val radius = shortSide * cornerFrac
        val bgFraction = backgroundOpacity.coerceIn(0f, 1f)
        if (bgFraction <= 0f) return radius

        val fillBase = cardPatch?.fillArgb ?: COLOR_CARD_FILL
        val borderBase = cardPatch?.borderArgb ?: COLOR_CARD_BORDER
        val fillColor = scaleColorAlpha(fillBase, bgFraction)
        val borderColor = scaleColorAlpha(borderBase, bgFraction)
        if ((fillColor ushr ALPHA_SHIFT) != 0) {
            cardFillPaint.color = fillColor
            canvas.drawRoundRect(cardRect, radius, radius, cardFillPaint)
        }
        val borderFrac = cardPatch?.borderWidthPct?.let { (it / PCT_SCALE).coerceAtLeast(0f) } ?: BORDER_FRACTION
        if (borderFrac > 0f && (borderColor ushr ALPHA_SHIFT) != 0) {
            cardStrokePaint.strokeWidth = max(1f, shortSide * borderFrac)
            cardStrokePaint.color = borderColor
            canvas.drawRoundRect(cardRect, radius, radius, cardStrokePaint)
        }
        return radius
    }

    @Suppress("LongParameterList") // internal helper drawing one boolean telltale icon inside widget space
    private fun drawBooleanIconCard(
        canvas: Canvas,
        w: Float,
        h: Float,
        signal: SignalDef,
        widget: HudWidget,
        active: Boolean,
        applyStateOpacity: Boolean,
        packStyle: HudResolvedElementStyle? = null,
    ) {
        val baseColor = if (active) {
            widget.onColorArgb ?: packStyle?.onColorArgb
                ?: HudBooleanIcons.defaultOnColorFor(signal.id, signal.label)
        } else {
            widget.offColorArgb ?: packStyle?.offColorArgb
                ?: HudBooleanIcons.defaultOffColorFor(signal.id)
        }
        val stateOpacity = when {
            !applyStateOpacity -> 1f
            active -> widget.iconOnOpacity
            else -> widget.iconOffOpacity
        }
        val padX = w * ICON_PAD_FRACTION
        val padY = h * ICON_PAD_FRACTION
        iconRect.set(-w / 2f + padX, -h / 2f + padY, w / 2f - padX, h / 2f - padY)

        val customSvg = if (active) packStyle?.iconOn else (packStyle?.iconOff ?: packStyle?.iconOn)
        if (customSvg != null) {
            packRenderer.drawPackSvgIcon(canvas, iconRect, customSvg, scaleColorAlpha(baseColor, 1f), stateOpacity)
            return
        }
        val colorArgb = scaleColorAlpha(baseColor, stateOpacity)
        if ((colorArgb ushr ALPHA_SHIFT) == 0) return
        val icon = HudBooleanIcons.iconFor(signal.id, signal.label)
        HudBooleanIcons.drawIcon(canvas, icon, iconRect, colorArgb, iconPaint, iconScratchPath)
    }

    private fun drawValueCard(
        canvas: Canvas,
        w: Float,
        h: Float,
        reading: FormattedHudReading,
        textStyle: HudTextStyle,
    ) {
        val padX = w * PAD_X_FRACTION
        val padY = h * PAD_Y_FRACTION
        val innerW = max(1f, w - padX * 2f)
        val left = -w / 2f + padX

        labelPaint.color = textStyle.textArgb
        unitPaint.color = textStyle.textArgb
        valuePaint.color = textStyle.valueArgb

        labelPaint.textAlign = Paint.Align.LEFT
        labelPaint.textSize = fitTextSize(labelPaint, reading.label, innerW, h * LABEL_HEIGHT_FRACTION)
        val labelY = -h / 2f + padY - labelPaint.ascent()
        if ((labelPaint.color ushr ALPHA_SHIFT) != 0) {
            canvas.drawText(reading.label, left, labelY, labelPaint)
        }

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
        if ((valuePaint.color ushr ALPHA_SHIFT) != 0) {
            canvas.drawText(reading.valueText, left, baseline, valuePaint)
        }
        if (unit.isNotEmpty() && (unitPaint.color ushr ALPHA_SHIFT) != 0) {
            val unitX = left + valuePaint.measureText(reading.valueText) + gap * (valuePaint.textSize / maxValSize)
            canvas.drawText(unit, unitX, baseline, unitPaint)
        }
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

        private const val RGB_MASK = 0x00FFFFFF
        private const val ALPHA_SHIFT = 24
        private const val FULL_ALPHA = 255
        private const val MIN_DRAW_PX = 4f
        private const val MIN_TEXT_PX = 6f
        private const val CORNER_FRACTION = 0.16f
        private const val BORDER_FRACTION = 0.018f
        private const val PAD_X_FRACTION = 0.08f
        private const val PAD_Y_FRACTION = 0.10f
        private const val ICON_PAD_FRACTION = 0.12f
        private const val LOST_MARK_SIZE_FRACTION = 0.17f
        private const val LOST_MARK_INSET_FRACTION = 0.055f
        private const val MIN_LOST_MARK_PX = 6f
        private const val LABEL_HEIGHT_FRACTION = 0.20f
        private const val VALUE_HEIGHT_FRACTION = 0.44f
        private const val UNIT_TO_VALUE_RATIO = 0.42f
        private const val UNIT_GAP_RATIO = 0.14f
        private const val PCT_SCALE = 100f
        private const val HALF_PCT = 50f
        private const val HALF_FRAC = 0.5f
        private const val MIN_STROKE_FRAC = 0.015f
        private const val MAX_STROKE_FRAC = 0.25f

        val textColorPalette: List<HudColorSwatch> = listOf(
            HudColorSwatch("steel", "Steel", COLOR_LABEL),
            HudColorSwatch("white", "White", COLOR_VALUE),
            HudColorSwatch("slate", "Slate", HudBooleanIcons.DEFAULT_OFF_ARGB),
            HudColorSwatch("cyan", "Cyan", HudBooleanIcons.COLOR_ON_CYAN),
            HudColorSwatch("blue", "Blue", HudBooleanIcons.COLOR_ON_BLUE),
            HudColorSwatch("green", "Green", HudBooleanIcons.COLOR_ON_GREEN),
            HudColorSwatch("amber", "Amber", HudBooleanIcons.COLOR_ON_AMBER),
            HudColorSwatch("orange", "Orange", HudBooleanIcons.COLOR_ON_ORANGE),
            HudColorSwatch("red", "Red", HudBooleanIcons.COLOR_ON_RED),
            HudColorSwatch("violet", "Violet", HudBooleanIcons.COLOR_ON_VIOLET),
        )

        val valueColorPalette: List<HudColorSwatch> = listOf(
            HudColorSwatch("white", "White", COLOR_VALUE),
            HudColorSwatch("steel", "Steel", COLOR_LABEL),
            HudColorSwatch("cyan", "Cyan", HudBooleanIcons.COLOR_ON_CYAN),
            HudColorSwatch("blue", "Blue", HudBooleanIcons.COLOR_ON_BLUE),
            HudColorSwatch("green", "Green", HudBooleanIcons.COLOR_ON_GREEN),
            HudColorSwatch("amber", "Amber", HudBooleanIcons.COLOR_ON_AMBER),
            HudColorSwatch("orange", "Orange", HudBooleanIcons.COLOR_ON_ORANGE),
            HudColorSwatch("red", "Red", HudBooleanIcons.COLOR_ON_RED),
            HudColorSwatch("violet", "Violet", HudBooleanIcons.COLOR_ON_VIOLET),
        )

        internal fun resolveTextStyle(
            widget: HudWidget,
            packStyle: HudResolvedElementStyle? = null,
        ): HudTextStyle {
            val baseLabel = widget.textColorArgb ?: packStyle?.typefaces?.label?.defaultColorArgb ?: COLOR_LABEL
            val baseValue = widget.valueColorArgb ?: packStyle?.typefaces?.value?.defaultColorArgb ?: COLOR_VALUE
            val baseUnit = widget.textColorArgb ?: packStyle?.typefaces?.unit?.defaultColorArgb ?: baseLabel
            return HudTextStyle(
                textArgb = scaleColorAlpha(baseLabel, widget.textOpacity),
                valueArgb = scaleColorAlpha(baseValue, widget.valueOpacity),
                unitArgb = scaleColorAlpha(baseUnit, widget.textOpacity),
            )
        }

        internal fun scaleColorAlpha(argb: Int, opacity: Float): Int {
            val baseAlpha = (argb ushr ALPHA_SHIFT) and FULL_ALPHA
            val scaled = (baseAlpha * opacity.coerceIn(0f, 1f)).roundToInt()
            return withAlpha(argb, scaled)
        }

        private fun withAlpha(argb: Int, alpha: Int): Int =
            (alpha.coerceIn(0, FULL_ALPHA) shl ALPHA_SHIFT) or (argb and RGB_MASK)

        private fun isLostHoldForWidget(
            timeline: TripTimeline?,
            signal: SignalDef,
            presentation: Presentation,
            journalTimeUs: Long,
        ): Boolean = if (presentation == Presentation.MINIMAP) {
            timeline?.isHeldAcrossLossAt(PhoneGpsSignals.gpsSpeed, journalTimeUs) == true
        } else {
            timeline?.isHeldAcrossLossAt(signal, journalTimeUs) == true
        }
    }
}
