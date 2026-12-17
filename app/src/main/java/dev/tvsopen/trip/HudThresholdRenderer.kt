package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.PathParser
import dev.tvsopen.protocol.SignalDef
import java.util.EnumMap
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Whether a [dev.tvsopen.protocol.Presentation.THRESHOLD] widget acts as a 3-state or 2-state indicator. */
enum class ThresholdMode(val id: String, val label: String) {
    /** Value > neutral -> Green / Chevron Up, < neutral -> Red / Chevron Down, == neutral -> OFF. */
    TERNARY("ternary", "Ternary"),

    /** Single active state evaluated by [ThresholdComparator] against [HudWidget.thresholdValue]. */
    BINARY("binary", "Binary"),
    ;

    companion object {
        fun fromIdOrName(raw: String?): ThresholdMode {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: TERNARY
        }
    }
}

/** Relational operator used when [ThresholdMode.BINARY] is active. */
enum class ThresholdComparator(val id: String, val symbol: String) {
    GREATER("gt", ">"),
    GREATER_OR_EQUAL("gte", ">="),
    LESS("lt", "<"),
    LESS_OR_EQUAL("lte", "<="),
    EQUAL("eq", "="),
    ;

    val isDownward: Boolean get() = this == LESS || this == LESS_OR_EQUAL

    fun matches(value: Double, threshold: Double): Boolean = when (this) {
        GREATER -> value > threshold + THRESHOLD_EPSILON
        GREATER_OR_EQUAL -> value >= threshold - THRESHOLD_EPSILON
        LESS -> value < threshold - THRESHOLD_EPSILON
        LESS_OR_EQUAL -> value <= threshold + THRESHOLD_EPSILON
        EQUAL -> abs(value - threshold) <= THRESHOLD_EPSILON
    }

    fun defaultOnColorArgb(): Int =
        if (isDownward) HudBooleanIcons.COLOR_ON_RED else HudBooleanIcons.COLOR_ON_GREEN

    companion object {
        fun fromIdOrName(raw: String?): ThresholdComparator {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) ||
                    it.name.equals(token, ignoreCase = true) ||
                    it.symbol == token
            } ?: GREATER
        }
    }
}

/** Concrete visual representation drawn for a threshold indicator. */
enum class ResolvedThresholdVisual(val label: String) {
    LIGHT("Light"),
    CHEVRONS("Chevrons"),
}

/** User-selectable or signal-automatic visual representation for [dev.tvsopen.protocol.Presentation.THRESHOLD]. */
enum class ThresholdVisualStyle(val id: String, val label: String) {
    AUTO("auto", "Auto"),
    LIGHT("light", "Light"),
    CHEVRONS("chevrons", "Chevrons"),
    ;

    fun resolve(signalId: String, signalLabel: String = ""): ResolvedThresholdVisual = when (this) {
        LIGHT -> ResolvedThresholdVisual.LIGHT
        CHEVRONS -> ResolvedThresholdVisual.CHEVRONS
        AUTO -> defaultVisualFor(signalId, signalLabel)
    }

    companion object {
        private val chevronSignalIds: Set<String> = setOf("u368.11.shift_indication")

        fun defaultVisualFor(signalId: String, signalLabel: String = ""): ResolvedThresholdVisual {
            val haystack = "$signalId $signalLabel".lowercase(Locale.ROOT)
            return if (signalId in chevronSignalIds || "shift" in haystack) {
                ResolvedThresholdVisual.CHEVRONS
            } else {
                ResolvedThresholdVisual.LIGHT
            }
        }

        fun fromIdOrName(raw: String?): ThresholdVisualStyle {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: AUTO
        }
    }
}

/** Vector glyphs for directional shift chevrons (`assets/hud_indicators/<assetFile>`). */
internal enum class HudThresholdGlyph(
    val assetFile: String?,
    val pathData: String,
) {
    CHEVRON_UP(
        assetFile = "chevron_up.svg",
        pathData =
            "M 12 3.2 L 20.2 10.6 L 18 12.8 L 12 7.4 L 6 12.8 L 3.8 10.6 Z M 12 11.2 L 20.2 18.6 L 18 20.8 L 12 " +
            "15.4 L 6 20.8 L 3.8 18.6 Z",
    ),
    CHEVRON_DOWN(
        assetFile = "chevron_down.svg",
        pathData =
            "M 12 12.8 L 20.2 5.4 L 18 3.2 L 12 8.6 L 6 3.2 L 3.8 5.4 Z M 12 20.8 L 20.2 13.4 L 18 11.2 L 12 " +
            "16.6 L 6 11.2 L 3.8 13.4 Z",
    ),
    CHEVRON_PAIR_IDLE(
        assetFile = null,
        pathData =
            "M 12 3.8 L 18.5 9.6 L 16.6 11.5 L 12 7.4 L 7.4 11.5 L 5.5 9.6 Z M 12 20.2 L 18.5 14.4 L 16.6 12.5 " +
            "L 12 16.6 L 7.4 12.5 L 5.5 14.4 Z",
    ),
}

internal enum class ThresholdState {
    OFF,
    HIGH,
    LOW,
}

internal object HudThresholdEvaluator {
    fun evaluate(signal: SignalDef, raw: Long?, widget: HudWidget): ThresholdState {
        if (raw == null) return ThresholdState.OFF
        val value = signal.value(raw)
        val ref = widget.thresholdValue
        return when (widget.thresholdMode) {
            ThresholdMode.TERNARY -> when {
                value > ref + THRESHOLD_EPSILON -> ThresholdState.HIGH
                value < ref - THRESHOLD_EPSILON -> ThresholdState.LOW
                else -> ThresholdState.OFF
            }
            ThresholdMode.BINARY -> when {
                !widget.thresholdComparator.matches(value, ref) -> ThresholdState.OFF
                widget.thresholdComparator.isDownward -> ThresholdState.LOW
                else -> ThresholdState.HIGH
            }
        }
    }

    fun activeColorArgb(
        widget: HudWidget,
        state: ThresholdState,
        packStyle: HudResolvedElementStyle? = null,
    ): Int = when (widget.thresholdMode) {
        ThresholdMode.TERNARY -> when (state) {
            ThresholdState.HIGH -> widget.onColorArgb ?: packStyle?.onColorArgb ?: HudBooleanIcons.COLOR_ON_GREEN
            ThresholdState.LOW -> widget.lowColorArgb ?: packStyle?.lowColorArgb ?: HudBooleanIcons.COLOR_ON_RED
            ThresholdState.OFF -> packStyle?.offColorArgb ?: HudBooleanIcons.DEFAULT_OFF_ARGB
        }
        ThresholdMode.BINARY ->
            widget.onColorArgb ?: packStyle?.onColorArgb ?: widget.thresholdComparator.defaultOnColorArgb()
    }
}

/**
 * Zero-allocation [Canvas] renderer for ternary and binary threshold HUD indicators,
 * supporting circular dashboard pilot lamps and directional up/down shift chevrons.
 */
internal class HudThresholdRenderer {
    private val glyphBounds = RectF()
    private val scratchPath = Path()
    private val matrix = Matrix()
    private val glyphCache = EnumMap<HudThresholdGlyph, Path>(HudThresholdGlyph::class.java)

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }

    @Suppress("LongParameterList") // passes canvas, bounds, signal definition, raw reading, widget, and optional pack
    fun draw(
        canvas: Canvas,
        w: Float,
        h: Float,
        signal: SignalDef,
        raw: Long?,
        widget: HudWidget,
        packStyle: HudResolvedElementStyle? = null,
        packRenderer: HudPackElementRenderer? = null,
    ) {
        if (w < MIN_DRAW_PX || h < MIN_DRAW_PX) return
        val state = HudThresholdEvaluator.evaluate(signal, raw, widget)
        val customPackIcon = resolveCustomThresholdIcon(state, widget, packStyle)
        if (customPackIcon != null && packRenderer != null) {
            drawCustomPackThresholdIcon(canvas, w, h, signal, widget, state, customPackIcon, packStyle, packRenderer)
            return
        }
        val visual = widget.thresholdVisual.resolve(signal.id, signal.label)
        when (visual) {
            ResolvedThresholdVisual.LIGHT -> drawPilotLamp(canvas, w, h, signal, widget, state, packStyle)
            ResolvedThresholdVisual.CHEVRONS -> drawChevrons(canvas, w, h, signal, widget, state, packStyle)
        }
    }

    private fun resolveCustomThresholdIcon(
        state: ThresholdState,
        widget: HudWidget,
        packStyle: HudResolvedElementStyle?,
    ): HudResolvedPackIcon? {
        if (packStyle == null) return null
        return when (state) {
            ThresholdState.HIGH -> packStyle.iconOn
            ThresholdState.LOW -> packStyle.iconLow ?: packStyle.iconOn
            ThresholdState.OFF -> packStyle.iconOff ?: if (widget.thresholdComparator.isDownward) {
                packStyle.iconLow
            } else {
                packStyle.iconOn
            }
        }
    }

    @Suppress("LongParameterList") // draws pack-supplied custom SVG icon for ternary/binary threshold state
    private fun drawCustomPackThresholdIcon(
        canvas: Canvas,
        w: Float,
        h: Float,
        signal: SignalDef,
        widget: HudWidget,
        state: ThresholdState,
        packIcon: HudResolvedPackIcon,
        packStyle: HudResolvedElementStyle?,
        packRenderer: HudPackElementRenderer,
    ) {
        val baseColor = if (state == ThresholdState.OFF) {
            widget.offColorArgb ?: packStyle?.offColorArgb ?: HudBooleanIcons.defaultOffColorFor(signal.id)
        } else {
            HudThresholdEvaluator.activeColorArgb(widget, state, packStyle)
        }
        val opacity = if (state == ThresholdState.OFF) widget.iconOffOpacity else widget.iconOnOpacity
        val colorArgb = HudCanvasRenderer.scaleColorAlpha(baseColor, 1f)
        val padX = w * CHEVRON_PAD_FRACTION
        val padY = h * CHEVRON_PAD_FRACTION
        glyphBounds.set(-w * HALF + padX, -h * HALF + padY, w * HALF - padX, h * HALF - padY)
        packRenderer.drawPackSvgIcon(canvas, glyphBounds, packIcon, colorArgb, opacity)
    }

    @Suppress("LongParameterList") // internal draw helper for centered circular dashboard indicator lamp
    private fun drawPilotLamp(
        canvas: Canvas,
        w: Float,
        h: Float,
        signal: SignalDef,
        widget: HudWidget,
        state: ThresholdState,
        packStyle: HudResolvedElementStyle?,
    ) {
        val shortSide = min(w, h)
        val lensRadius = shortSide * LAMP_RADIUS_FRACTION
        val rimStroke = max(MIN_RIM_STROKE_PX, shortSide * LAMP_RIM_STROKE_FRACTION)
        if (state == ThresholdState.OFF) {
            val baseOff = widget.offColorArgb ?: packStyle?.offColorArgb
                ?: HudBooleanIcons.defaultOffColorFor(signal.id)
            val offArgb = HudCanvasRenderer.scaleColorAlpha(baseOff, widget.iconOffOpacity)
            val rimArgb = HudCanvasRenderer.scaleColorAlpha(HudCanvasRenderer.COLOR_CARD_BORDER, widget.iconOffOpacity)
            if ((offArgb ushr ALPHA_SHIFT) == 0 && (rimArgb ushr ALPHA_SHIFT) == 0) return
            fillPaint.color = offArgb
            canvas.drawCircle(0f, 0f, lensRadius, fillPaint)
            rimPaint.strokeWidth = rimStroke
            rimPaint.color = rimArgb
            canvas.drawCircle(0f, 0f, lensRadius + rimStroke * HALF, rimPaint)
        } else {
            val baseOn = HudThresholdEvaluator.activeColorArgb(widget, state, packStyle)
            val onArgb = HudCanvasRenderer.scaleColorAlpha(baseOn, widget.iconOnOpacity)
            if ((onArgb ushr ALPHA_SHIFT) == 0) return
            val haloArgb = HudCanvasRenderer.scaleColorAlpha(baseOn, widget.iconOnOpacity * LAMP_HALO_ALPHA_RATIO)
            fillPaint.color = haloArgb
            canvas.drawCircle(0f, 0f, lensRadius * LAMP_HALO_RADIUS_RATIO, fillPaint)
            fillPaint.color = onArgb
            canvas.drawCircle(0f, 0f, lensRadius, fillPaint)
            rimPaint.strokeWidth = rimStroke
            rimPaint.color = HudCanvasRenderer.scaleColorAlpha(
                HudCanvasRenderer.COLOR_CARD_BORDER,
                widget.iconOnOpacity,
            )
            canvas.drawCircle(0f, 0f, lensRadius + rimStroke * HALF, rimPaint)
        }
    }

    @Suppress("LongParameterList") // internal draw helper for directional shift-up / shift-down chevrons
    private fun drawChevrons(
        canvas: Canvas,
        w: Float,
        h: Float,
        signal: SignalDef,
        widget: HudWidget,
        state: ThresholdState,
        packStyle: HudResolvedElementStyle?,
    ) {
        val colorArgb: Int
        val glyph: HudThresholdGlyph
        when (state) {
            ThresholdState.HIGH -> {
                val baseOn = HudThresholdEvaluator.activeColorArgb(widget, state, packStyle)
                colorArgb = HudCanvasRenderer.scaleColorAlpha(baseOn, widget.iconOnOpacity)
                glyph = HudThresholdGlyph.CHEVRON_UP
            }
            ThresholdState.LOW -> {
                val baseOn = HudThresholdEvaluator.activeColorArgb(widget, state, packStyle)
                colorArgb = HudCanvasRenderer.scaleColorAlpha(baseOn, widget.iconOnOpacity)
                glyph = HudThresholdGlyph.CHEVRON_DOWN
            }
            ThresholdState.OFF -> {
                val baseOff = widget.offColorArgb ?: packStyle?.offColorArgb
                    ?: HudBooleanIcons.defaultOffColorFor(signal.id)
                colorArgb = HudCanvasRenderer.scaleColorAlpha(baseOff, widget.iconOffOpacity)
                glyph = when {
                    widget.thresholdMode == ThresholdMode.TERNARY -> HudThresholdGlyph.CHEVRON_PAIR_IDLE
                    widget.thresholdComparator.isDownward -> HudThresholdGlyph.CHEVRON_DOWN
                    else -> HudThresholdGlyph.CHEVRON_UP
                }
            }
        }
        if ((colorArgb ushr ALPHA_SHIFT) == 0) return
        val padX = w * CHEVRON_PAD_FRACTION
        val padY = h * CHEVRON_PAD_FRACTION
        glyphBounds.set(-w * HALF + padX, -h * HALF + padY, w * HALF - padX, h * HALF - padY)
        drawGlyph(canvas, glyph, glyphBounds, colorArgb)
    }

    private fun drawGlyph(canvas: Canvas, glyph: HudThresholdGlyph, bounds: RectF, colorArgb: Int) {
        if (bounds.width() <= 0f || bounds.height() <= 0f) return
        val scale = min(bounds.width(), bounds.height()) / VIEWBOX_SIZE
        val rendered = VIEWBOX_SIZE * scale
        val dx = bounds.left + (bounds.width() - rendered) * HALF
        val dy = bounds.top + (bounds.height() - rendered) * HALF
        matrix.setScale(scale, scale)
        matrix.postTranslate(dx, dy)
        scratchPath.reset()
        scratchPath.fillType = Path.FillType.EVEN_ODD
        scratchPath.addPath(templateFor(glyph), matrix)
        scratchPath.fillType = Path.FillType.EVEN_ODD
        fillPaint.color = colorArgb
        canvas.drawPath(scratchPath, fillPaint)
    }

    private fun templateFor(glyph: HudThresholdGlyph): Path =
        glyphCache.getOrPut(glyph) {
            PathParser.createPathFromPathData(glyph.pathData).apply {
                fillType = Path.FillType.EVEN_ODD
            }
        }

    companion object {
        const val ASSET_DIR = "hud_indicators"
        private const val VIEWBOX_SIZE = 24f
        private const val MIN_DRAW_PX = 4f
        private const val MIN_RIM_STROKE_PX = 1.5f
        private const val HALF = 0.5f
        private const val ALPHA_SHIFT = 24
        private const val LAMP_RADIUS_FRACTION = 0.31f
        private const val LAMP_HALO_RADIUS_RATIO = 1.24f
        private const val LAMP_HALO_ALPHA_RATIO = 0.30f
        private const val LAMP_RIM_STROKE_FRACTION = 0.025f
        private const val CHEVRON_PAD_FRACTION = 0.11f
    }
}

private const val THRESHOLD_EPSILON = 1e-6
