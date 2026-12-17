package dev.tvsopen.trip

import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import dev.tvsopen.protocol.Presentation
import java.util.Locale

/** Lightweight metadata for listing installed HUD Design Packs in editor drawers. */
data class HudDesignPackSummary(
    val id: String,
    val name: String,
    val author: String? = null,
    val version: String? = null,
)

/** Declared icon entry in a pack's `manifest.json -> icons` map. */
data class HudPackIconEntry(
    val alias: String,
    val relativePath: String,
    val tintMode: HudSvgTintMode = HudSvgTintMode.STATE,
)

/** Loaded SVG icon + tint policy ready for Canvas rendering. */
internal class HudResolvedPackIcon(
    val asset: HudSvgAsset,
    val tintMode: HudSvgTintMode,
)

/** Percentage padding (`0..100`) relative to widget width (left/right) and height (top/bottom). */
data class HudPaddingPct(
    val left: Float = DEFAULT_PAD_X_PCT,
    val top: Float = DEFAULT_PAD_Y_PCT,
    val right: Float = DEFAULT_PAD_X_PCT,
    val bottom: Float = DEFAULT_PAD_Y_PCT,
) {
    companion object {
        const val DEFAULT_PAD_X_PCT = 7f
        const val DEFAULT_PAD_Y_PCT = 10f
    }
}

/** Card background chrome overrides in a Design Pack cascade layer. */
data class HudCardThemePatch(
    val fillArgb: Int? = null,
    val borderArgb: Int? = null,
    val borderWidthPct: Float? = null,
    val cornerRadiusPct: Float? = null,
    val paddingPct: HudPaddingPct? = null,
) {
    fun merge(over: HudCardThemePatch?): HudCardThemePatch = if (over == null) {
        this
    } else {
        HudCardThemePatch(
            fillArgb = over.fillArgb ?: fillArgb,
            borderArgb = over.borderArgb ?: borderArgb,
            borderWidthPct = over.borderWidthPct ?: borderWidthPct,
            cornerRadiusPct = over.cornerRadiusPct ?: cornerRadiusPct,
            paddingPct = over.paddingPct ?: paddingPct,
        )
    }
}

/** Per-text-slot (`label`, `value`, `unit`) typography patch in a Design Pack cascade layer. */
data class HudTypographyPatch(
    val font: String? = null,
    val sizePct: Float? = null,
    val colorArgb: Int? = null,
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val scratched: Boolean? = null,
    val underline: Boolean? = null,
    val uppercase: Boolean? = null,
    val letterSpacingEm: Float? = null,
    val outlineArgb: Int? = null,
    val outlineWidthPct: Float? = null,
    val shadowArgb: Int? = null,
) {
    fun merge(over: HudTypographyPatch?): HudTypographyPatch = if (over == null) {
        this
    } else {
        HudTypographyPatch(
            font = over.font ?: font,
            sizePct = over.sizePct ?: sizePct,
            colorArgb = over.colorArgb ?: colorArgb,
            bold = over.bold ?: bold,
            italic = over.italic ?: italic,
            scratched = over.scratched ?: scratched,
            underline = over.underline ?: underline,
            uppercase = over.uppercase ?: uppercase,
            letterSpacingEm = over.letterSpacingEm ?: letterSpacingEm,
            outlineArgb = over.outlineArgb ?: outlineArgb,
            outlineWidthPct = over.outlineWidthPct ?: outlineWidthPct,
            shadowArgb = over.shadowArgb ?: shadowArgb,
        )
    }
}

/** Pre-resolved font face and Paint decorations for one text slot (`label`, `value`, or `unit`). */
@Suppress("LongParameterList") // pre-resolved per-slot typography attributes applied per draw call
internal class HudResolvedSlotFont(
    val typeface: Typeface,
    val syntheticBold: Boolean,
    val syntheticItalicSkew: Float,
    val scratched: Boolean,
    val underline: Boolean,
    val uppercase: Boolean,
    val letterSpacingEm: Float,
    /** Optional height fraction (`sizePct / 100f`). */
    val sizeFraction: Float?,
    val defaultColorArgb: Int?,
    val outlineArgb: Int,
    /** Stroke outline thickness as a fraction of `paint.textSize` (`outlineWidthPct / 100f`). */
    val outlineWidthFraction: Float,
    val shadowArgb: Int,
) {
    fun applyTo(paint: Paint) {
        paint.typeface = typeface
        paint.isFakeBoldText = syntheticBold
        paint.textSkewX = syntheticItalicSkew
        paint.isStrikeThruText = scratched
        paint.isUnderlineText = underline
        paint.letterSpacing = letterSpacingEm
        if ((shadowArgb ushr ALPHA_SHIFT) != 0) {
            paint.setShadowLayer(SHADOW_RADIUS_PX, 0f, SHADOW_DY_PX, shadowArgb)
        } else {
            paint.clearShadowLayer()
        }
    }

    private companion object {
        const val ALPHA_SHIFT = 24
        const val SHADOW_RADIUS_PX = 4f
        const val SHADOW_DY_PX = 1.5f
    }
}

internal class HudResolvedTypefaces(
    val label: HudResolvedSlotFont,
    val value: HudResolvedSlotFont,
    val unit: HudResolvedSlotFont,
)

/** Inner slots that can be positioned inside a HUD element. */
enum class HudInnerSlot(val id: String) {
    ICON("icon"),
    LABEL("label"),
    VALUE("value"),
    UNIT("unit"),
    ;

    companion object {
        fun fromRaw(raw: String?): HudInnerSlot? {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull { it.id.equals(token, ignoreCase = true) }
        }
    }
}

/** Intra-element layout strategy for arranging `icon`, `label`, `value`, and `unit`. */
enum class HudInnerLayoutMode(val id: String) {
    COLUMN("column"),
    INLINE("inline"),
    TWO_COLUMN("two_column"),
    PERCENTAGE("percentage"),
    ;

    companion object {
        fun fromRaw(raw: String?): HudInnerLayoutMode {
            val token = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return when (token) {
                "inline", "row" -> INLINE
                "two_column", "two-column", "columns", "split" -> TWO_COLUMN
                "percentage", "percent", "freeform", "absolute" -> PERCENTAGE
                else -> COLUMN
            }
        }
    }
}

enum class HudHAlign {
    LEFT,
    CENTER,
    RIGHT,
    ;

    fun toPaintAlign(): Paint.Align = when (this) {
        LEFT -> Paint.Align.LEFT
        CENTER -> Paint.Align.CENTER
        RIGHT -> Paint.Align.RIGHT
    }

    companion object {
        fun fromRaw(raw: String?): HudHAlign = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "center", "middle" -> CENTER
            "right", "end" -> RIGHT
            else -> LEFT
        }
    }
}

enum class HudVAlign {
    TOP,
    CENTER,
    BOTTOM,
    BASELINE,
    ;

    companion object {
        fun fromRaw(raw: String?): HudVAlign = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "top" -> TOP
            "bottom" -> BOTTOM
            "baseline" -> BASELINE
            else -> CENTER
        }
    }
}

/** Anchor point inside a slot's bounding/text box for `"percentage"` layout mode. */
enum class HudSlotAnchor {
    TOP_LEFT,
    TOP_CENTER,
    TOP_RIGHT,
    CENTER_LEFT,
    CENTER,
    CENTER_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_CENTER,
    BOTTOM_RIGHT,
    BASELINE_LEFT,
    BASELINE_CENTER,
    BASELINE_RIGHT,
    ;

    companion object {
        fun fromRaw(raw: String?): HudSlotAnchor = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "top_left", "topleft" -> TOP_LEFT
            "top_center", "top" -> TOP_CENTER
            "top_right", "topright" -> TOP_RIGHT
            "center_left", "left" -> CENTER_LEFT
            "center_right", "right" -> CENTER_RIGHT
            "bottom_left", "bottomleft" -> BOTTOM_LEFT
            "bottom_center", "bottom" -> BOTTOM_CENTER
            "bottom_right", "bottomright" -> BOTTOM_RIGHT
            "baseline_left" -> BASELINE_LEFT
            "baseline_center", "baseline" -> BASELINE_CENTER
            "baseline_right" -> BASELINE_RIGHT
            else -> CENTER
        }
    }
}

/** Exact intra-element percentage coordinates (`0..100%` of widget width/height) for one [HudInnerSlot]. */
data class HudSlotPlacementPct(
    val xPct: Float,
    val yPct: Float,
    val wPct: Float = DEFAULT_ICON_W_PCT,
    val hPct: Float = DEFAULT_ICON_H_PCT,
    val maxWidthPct: Float = DEFAULT_MAX_TEXT_W_PCT,
    val sizePct: Float? = null,
    val align: HudHAlign = HudHAlign.LEFT,
    val anchor: HudSlotAnchor = HudSlotAnchor.CENTER_LEFT,
    val visible: Boolean = true,
) {
    companion object {
        const val DEFAULT_ICON_W_PCT = 22f
        const val DEFAULT_ICON_H_PCT = 40f
        const val DEFAULT_MAX_TEXT_W_PCT = 80f
    }
}

data class HudColumnSpec(
    val slots: List<HudInnerSlot>,
    val align: HudHAlign,
)

/** Complete intra-element layout configuration for one widget. */
data class HudInnerLayoutSpec(
    val mode: HudInnerLayoutMode = HudInnerLayoutMode.COLUMN,
    val order: List<HudInnerSlot> = DEFAULT_SLOT_ORDER,
    val gapPct: Float = DEFAULT_GAP_PCT,
    val align: HudHAlign = HudHAlign.LEFT,
    val verticalAlign: HudVAlign = HudVAlign.BASELINE,
    val splitPct: Float = DEFAULT_SPLIT_PCT,
    val leftColumn: HudColumnSpec = HudColumnSpec(listOf(HudInnerSlot.ICON, HudInnerSlot.LABEL), HudHAlign.LEFT),
    val rightColumn: HudColumnSpec = HudColumnSpec(listOf(HudInnerSlot.VALUE, HudInnerSlot.UNIT), HudHAlign.RIGHT),
    val slots: Map<HudInnerSlot, HudSlotPlacementPct> = emptyMap(),
) {
    companion object {
        const val DEFAULT_GAP_PCT = 4f
        const val DEFAULT_SPLIT_PCT = 45f
        val DEFAULT_SLOT_ORDER = listOf(
            HudInnerSlot.ICON,
            HudInnerSlot.LABEL,
            HudInnerSlot.VALUE,
            HudInnerSlot.UNIT,
        )
    }
}

/** Radial Gauge palette & geometry overrides in a Design Pack cascade layer. */
data class HudGaugeThemePatch(
    val trackArgb: Int? = null,
    val accentArgb: Int? = null,
    val redlineArgb: Int? = null,
    val needleArgb: Int? = null,
    val tickMajorArgb: Int? = null,
    val tickMinorArgb: Int? = null,
    val redlineFraction: Float? = null,
    val strokePct: Float? = null,
    val centerXPct: Float? = null,
    val centerYPct: Float? = null,
    val radiusScale: Float? = null,
) {
    fun merge(over: HudGaugeThemePatch?): HudGaugeThemePatch = if (over == null) {
        this
    } else {
        HudGaugeThemePatch(
            trackArgb = over.trackArgb ?: trackArgb,
            accentArgb = over.accentArgb ?: accentArgb,
            redlineArgb = over.redlineArgb ?: redlineArgb,
            needleArgb = over.needleArgb ?: needleArgb,
            tickMajorArgb = over.tickMajorArgb ?: tickMajorArgb,
            tickMinorArgb = over.tickMinorArgb ?: tickMinorArgb,
            redlineFraction = over.redlineFraction ?: redlineFraction,
            strokePct = over.strokePct ?: strokePct,
            centerXPct = over.centerXPct ?: centerXPct,
            centerYPct = over.centerYPct ?: centerYPct,
            radiusScale = over.radiusScale ?: radiusScale,
        )
    }
}

/** Percentage box (`0..100` of widget width/height) for placing a custom Bar track. */
data class HudRectPct(
    val leftPct: Float,
    val topPct: Float,
    val widthPct: Float,
    val heightPct: Float,
) {
    fun toWidgetLocalRect(w: Float, h: Float, out: RectF): RectF {
        val left = -w * HALF + w * (leftPct / PCT_SCALE)
        val top = -h * HALF + h * (topPct / PCT_SCALE)
        val rw = (w * (widthPct / PCT_SCALE)).coerceAtLeast(1f)
        val rh = (h * (heightPct / PCT_SCALE)).coerceAtLeast(1f)
        out.set(left, top, left + rw, top + rh)
        return out
    }

    private companion object {
        const val HALF = 0.5f
        const val PCT_SCALE = 100f
    }
}

/** Linear Bar palette, direction, & track-box overrides in a Design Pack cascade layer. */
data class HudBarThemePatch(
    val direction: BarDirection? = null,
    val trackArgb: Int? = null,
    val accentArgb: Int? = null,
    val redlineArgb: Int? = null,
    val tickMajorArgb: Int? = null,
    val redlineFraction: Float? = null,
    val segmentCount: Int? = null,
    val trackBoxPct: HudRectPct? = null,
) {
    fun merge(over: HudBarThemePatch?): HudBarThemePatch = if (over == null) {
        this
    } else {
        HudBarThemePatch(
            direction = over.direction ?: direction,
            trackArgb = over.trackArgb ?: trackArgb,
            accentArgb = over.accentArgb ?: accentArgb,
            redlineArgb = over.redlineArgb ?: redlineArgb,
            tickMajorArgb = over.tickMajorArgb ?: tickMajorArgb,
            redlineFraction = over.redlineFraction ?: redlineFraction,
            segmentCount = over.segmentCount ?: segmentCount,
            trackBoxPct = over.trackBoxPct ?: trackBoxPct,
        )
    }
}

/**
 * One cascade rule block (`defaults`, `categories[cat]`, `presentations[pres]`, or `elements[key]`).
 */
data class HudStylePatch(
    val card: HudCardThemePatch? = null,
    val labelTypography: HudTypographyPatch? = null,
    val valueTypography: HudTypographyPatch? = null,
    val unitTypography: HudTypographyPatch? = null,
    val layout: HudInnerLayoutSpec? = null,
    val icon: String? = null,
    val iconOn: String? = null,
    val iconOff: String? = null,
    val iconLow: String? = null,
    val onColorArgb: Int? = null,
    val offColorArgb: Int? = null,
    val lowColorArgb: Int? = null,
    val gauge: HudGaugeThemePatch? = null,
    val bar: HudBarThemePatch? = null,
) {
    fun merge(over: HudStylePatch?): HudStylePatch = if (over == null) {
        this
    } else {
        mergeWithNonNull(over)
    }

    private fun mergeWithNonNull(over: HudStylePatch): HudStylePatch {
        val mergedTypo = mergeTypography(over)
        return HudStylePatch(
            card = (card ?: HudCardThemePatch()).merge(over.card),
            labelTypography = mergedTypo.first,
            valueTypography = mergedTypo.second,
            unitTypography = mergedTypo.third,
            layout = over.layout ?: layout,
            icon = over.icon ?: icon,
            iconOn = over.iconOn ?: iconOn,
            iconOff = over.iconOff ?: iconOff,
            iconLow = over.iconLow ?: iconLow,
            onColorArgb = over.onColorArgb ?: onColorArgb,
            offColorArgb = over.offColorArgb ?: offColorArgb,
            lowColorArgb = over.lowColorArgb ?: lowColorArgb,
            gauge = (gauge ?: HudGaugeThemePatch()).merge(over.gauge),
            bar = (bar ?: HudBarThemePatch()).merge(over.bar),
        )
    }

    private fun mergeTypography(
        over: HudStylePatch,
    ): Triple<HudTypographyPatch, HudTypographyPatch, HudTypographyPatch> = Triple(
        (labelTypography ?: HudTypographyPatch()).merge(over.labelTypography),
        (valueTypography ?: HudTypographyPatch()).merge(over.valueTypography),
        (unitTypography ?: HudTypographyPatch()).merge(over.unitTypography),
    )
}

/** Parsed `manifest.json` structure of a `.hudpack` archive. */
data class HudDesignPackManifest(
    val summary: HudDesignPackSummary,
    val fonts: Map<String, String>,
    val icons: Map<String, HudPackIconEntry>,
    val defaults: HudStylePatch,
    val categories: Map<String, HudStylePatch>,
    val presentations: Map<Presentation, HudStylePatch>,
    val elements: List<Pair<String, HudStylePatch>>,
    val layouts: List<HudPackLayoutEntry> = emptyList(),
)

/** Fully cascaded and asset-linked style for rendering a single HUD widget at 60 fps. */
@Suppress("LongParameterList") // immutable resolved theme snapshot cached per (signal, presentation)
internal class HudResolvedElementStyle(
    val card: HudCardThemePatch,
    val typefaces: HudResolvedTypefaces,
    val layout: HudInnerLayoutSpec?,
    val explicitElementLayout: Boolean,
    val icon: HudResolvedPackIcon?,
    val iconOn: HudResolvedPackIcon?,
    val iconOff: HudResolvedPackIcon?,
    val iconLow: HudResolvedPackIcon?,
    val onColorArgb: Int?,
    val offColorArgb: Int?,
    val lowColorArgb: Int?,
    val gauge: HudGaugeThemePatch,
    val bar: HudBarThemePatch,
)
