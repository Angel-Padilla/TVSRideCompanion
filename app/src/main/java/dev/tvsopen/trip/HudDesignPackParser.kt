package dev.tvsopen.trip

import android.graphics.Typeface
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.SignalDef
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * Loaded, ready-to-render HUD Design Pack containing pre-parsed [HudSvgAsset] icons,
 * [Typeface] instances, and cached per-(signal, presentation) cascaded styles.
 */
class HudDesignPack internal constructor(
    val manifest: HudDesignPackManifest,
    internal val loadedFonts: Map<String, Typeface>,
    internal val loadedIcons: Map<String, HudResolvedPackIcon>,
    internal val loadedLayouts: List<HudPackLayout> = emptyList(),
) {
    val id: String get() = manifest.summary.id
    val summary: HudDesignPackSummary get() = manifest.summary

    private val resolvedCache = ConcurrentHashMap<String, HudResolvedElementStyle>()

    internal fun resolveStyle(signal: SignalDef, presentation: Presentation): HudResolvedElementStyle {
        val cacheKey = "${signal.id}|${presentation.name}"
        return resolvedCache.getOrPut(cacheKey) { computeStyle(signal, presentation) }
    }

    private fun computeStyle(signal: SignalDef, presentation: Presentation): HudResolvedElementStyle {
        val (merged, explicitLayout) = cascadePatches(signal, presentation)
        val typefaces = HudResolvedTypefaces(
            label = resolveSlotFont(merged.labelTypography, Typeface.SANS_SERIF, defaultBold = true),
            value = resolveSlotFont(merged.valueTypography, Typeface.MONOSPACE, defaultBold = true),
            unit = resolveSlotFont(merged.unitTypography, Typeface.SANS_SERIF, defaultBold = false),
        )
        val fallbackOnIcon = merged.iconOn ?: merged.icon
        return HudResolvedElementStyle(
            card = merged.card ?: HudCardThemePatch(),
            typefaces = typefaces,
            layout = merged.layout,
            explicitElementLayout = explicitLayout,
            icon = merged.icon?.let(loadedIcons::get),
            iconOn = fallbackOnIcon?.let(loadedIcons::get),
            iconOff = (merged.iconOff ?: merged.icon)?.let(loadedIcons::get),
            iconLow = (merged.iconLow ?: fallbackOnIcon)?.let(loadedIcons::get),
            onColorArgb = merged.onColorArgb,
            offColorArgb = merged.offColorArgb,
            lowColorArgb = merged.lowColorArgb,
            gauge = merged.gauge ?: HudGaugeThemePatch(),
            bar = merged.bar ?: HudBarThemePatch(),
        )
    }

    private fun cascadePatches(signal: SignalDef, presentation: Presentation): Pair<HudStylePatch, Boolean> {
        val catKey = classifyPackCategoryKey(signal)
        var merged = manifest.defaults
        manifest.categories[catKey]?.let { merged = merged.merge(it) }
        manifest.presentations[presentation]?.let { merged = merged.merge(it) }

        var explicitLayout = manifest.presentations[presentation]?.layout != null
        for ((pattern, patch) in manifest.elements) {
            val isWildcardMatch = !pattern.equals(signal.id, ignoreCase = true) && matchesGlob(pattern, signal.id)
            if (isWildcardMatch) {
                merged = merged.merge(patch)
                if (patch.layout != null) explicitLayout = true
            }
        }
        for ((pattern, patch) in manifest.elements) {
            if (pattern.equals(signal.id, ignoreCase = true)) {
                merged = merged.merge(patch)
                if (patch.layout != null) explicitLayout = true
            }
        }
        return merged to explicitLayout
    }

    private fun resolveSlotFont(
        patch: HudTypographyPatch?,
        fallbackFamily: Typeface,
        defaultBold: Boolean,
    ): HudResolvedSlotFont {
        val wantBold = patch?.bold ?: defaultBold
        val wantItalic = patch?.italic == true
        val fontKey = patch?.font?.trim()
        val customLoaded = fontKey?.let(loadedFonts::get)
        val baseFamily = customLoaded ?: fontKey?.let(::builtInFamily) ?: fallbackFamily
        val hasNativeBold = customLoaded?.isBold ?: (baseFamily !== Typeface.MONOSPACE)
        val hasNativeItalic = customLoaded?.isItalic ?: (baseFamily !== Typeface.MONOSPACE)
        val styleFlags = nativeTypefaceStyleFlags(wantBold && hasNativeBold, wantItalic && hasNativeItalic)
        val created = Typeface.create(baseFamily, styleFlags)
        val syntheticBold = wantBold && !hasNativeBold
        val syntheticSkew = if (wantItalic && !hasNativeItalic) SYNTHETIC_ITALIC_SKEW else 0f
        return buildResolvedFont(patch, created, syntheticBold, syntheticSkew)
    }

    private fun nativeTypefaceStyleFlags(useNativeBold: Boolean, useNativeItalic: Boolean): Int = when {
        useNativeBold && useNativeItalic -> Typeface.BOLD_ITALIC
        useNativeBold -> Typeface.BOLD
        useNativeItalic -> Typeface.ITALIC
        else -> Typeface.NORMAL
    }

    private fun buildResolvedFont(
        patch: HudTypographyPatch?,
        created: Typeface,
        syntheticBold: Boolean,
        syntheticSkew: Float,
    ): HudResolvedSlotFont = HudResolvedSlotFont(
        typeface = created,
        syntheticBold = syntheticBold,
        syntheticItalicSkew = syntheticSkew,
        scratched = patch?.scratched == true,
        underline = patch?.underline == true,
        uppercase = patch?.uppercase == true,
        letterSpacingEm = (patch?.letterSpacingEm ?: 0f).coerceIn(MIN_LETTER_SPACING, MAX_LETTER_SPACING),
        sizeFraction = patch?.sizePct?.let { (it / PCT_SCALE).coerceIn(MIN_SIZE_FRAC, MAX_SIZE_FRAC) },
        defaultColorArgb = patch?.colorArgb,
        outlineArgb = patch?.outlineArgb ?: 0,
        outlineWidthFraction = ((patch?.outlineWidthPct ?: 0f) / PCT_SCALE).coerceIn(0f, MAX_OUTLINE_FRAC),
        shadowArgb = patch?.shadowArgb ?: 0,
    )

    companion object {
        private const val PCT_SCALE = 100f
        private const val SYNTHETIC_ITALIC_SKEW = -0.22f
        private const val MIN_LETTER_SPACING = -0.15f
        private const val MAX_LETTER_SPACING = 0.60f
        private const val MIN_SIZE_FRAC = 0.05f
        private const val MAX_SIZE_FRAC = 0.95f
        private const val MAX_OUTLINE_FRAC = 0.25f

        private val LOG_SUFFIXES = listOf("_error", "_sensor", "_blink_code")
        private val TRIP_TOKENS = listOf("odometer", "trip_", "lap_", "range", "distance_to_empty")

        private fun builtInFamily(name: String): Typeface? = when (name.lowercase(Locale.ROOT)) {
            "sans", "sans-serif", "sans_serif" -> Typeface.SANS_SERIF
            "mono", "monospace" -> Typeface.MONOSPACE
            "serif" -> Typeface.SERIF
            else -> null
        }

        internal fun matchesGlob(pattern: String, signalId: String): Boolean {
            if ('*' !in pattern) return pattern.equals(signalId, ignoreCase = true)
            val parts = pattern.lowercase(Locale.ROOT).split('*')
            val target = signalId.lowercase(Locale.ROOT)
            var matched = target.startsWith(parts.first()) && target.endsWith(parts.last())
            var cursor = parts.first().length
            val endLimit = target.length - parts.last().length
            for (i in 1 until parts.lastIndex) {
                if (!matched) break
                val token = parts[i]
                if (token.isNotEmpty()) {
                    val found = target.indexOf(token, cursor)
                    if (found < 0 || found + token.length > endLimit) {
                        matched = false
                    } else {
                        cursor = found + token.length
                    }
                }
            }
            return matched && cursor <= endLimit
        }

        private fun classifyPackCategoryKey(signal: SignalDef): String {
            val id = signal.id
            val label = signal.label
            val isLog = label.contains("(raw)", ignoreCase = true) ||
                label.contains("(5A ", ignoreCase = true) ||
                LOG_SUFFIXES.any(id::endsWith)
            return when {
                isLog -> "logs"
                PhoneGpsSignals.isGpsSignal(id) || id.endsWith(".location_tag") -> "gps"
                label.contains("telltale", ignoreCase = true) ||
                    id.endsWith(".mil") || id.endsWith(".illumination") -> "lights"
                TRIP_TOKENS.any(id::contains) -> "trips"
                else -> "motor"
            }
        }
    }
}

/** Parses and validates `manifest.json` inside a `.hudpack` archive. */
@Suppress("TooManyFunctions") // cohesive JSON decoder for cascading pack manifest blocks
internal object HudDesignPackManifestParser {
    private const val ID_MAX_LEN = 48
    private const val MIN_SPLIT_PCT = 15f
    private const val MAX_SPLIT_PCT = 85f
    private const val MIN_REDLINE_FRAC = 0.1f
    private const val MIN_RADIUS_SCALE = 0.3f
    private const val MAX_RADIUS_SCALE = 1.4f
    private const val DEFAULT_TRACK_LEFT_PCT = 8f
    private const val DEFAULT_TRACK_TOP_PCT = 52f
    private const val DEFAULT_TRACK_W_PCT = 84f
    private const val DEFAULT_TRACK_H_PCT = 36f
    private val SAFE_ID_CHARS = Regex("[^a-z0-9_-]")

    fun sanitizePackId(raw: String): String {
        val cleaned = raw.trim().lowercase(Locale.ROOT)
            .replace(' ', '-')
            .replace(SAFE_ID_CHARS, "")
            .take(ID_MAX_LEN)
            .trim('-', '_')
        return if (cleaned.isEmpty() || cleaned == HudLayout.DEFAULT_PACK_ID) "custom-pack" else cleaned
    }

    fun parse(jsonText: String): HudDesignPackManifest {
        val root = JSONObject(jsonText)
        val rawName = root.optString("name", "").trim().ifEmpty {
            throw IllegalArgumentException("manifest.json is missing 'name'")
        }
        val rawId = root.optString("id", rawName)
        val summary = HudDesignPackSummary(
            id = sanitizePackId(rawId),
            name = rawName,
            author = root.optString("author", "").trim().ifEmpty { null },
            version = root.optString("version", "").trim().ifEmpty { null },
        )
        val fonts = parseFonts(root.optJSONObject("fonts"))
        val icons = parseIcons(root.optJSONObject("icons"))
        val defaults = root.optJSONObject("defaults")?.let(::parseStylePatch) ?: HudStylePatch()
        val categories = parseCategories(root.optJSONObject("categories"))
        val presentations = parsePresentations(root.optJSONObject("presentations"))
        val elements = parseElements(root.optJSONObject("elements"))
        val layouts = parseLayouts(root.optJSONArray("layouts"))
        return HudDesignPackManifest(summary, fonts, icons, defaults, categories, presentations, elements, layouts)
    }

    private fun parseLayouts(arr: JSONArray?): List<HudPackLayoutEntry> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val obj = arr.optJSONObject(i)
            val file = obj?.let { optTrimmed(it, "file") }
            if (obj == null || file == null) {
                null
            } else {
                HudPackLayoutEntry(
                    name = optTrimmed(obj, "name") ?: "Layout ${i + 1}",
                    relativePath = file,
                    orientation = HudPackLayoutOrientation.fromRaw(optTrimmed(obj, "orientation")),
                )
            }
        }
    }

    private fun parseFonts(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (key in obj.keys()) {
            val path = obj.optString(key, "").trim()
            if (key.isNotBlank() && path.isNotEmpty()) out[key.trim()] = path
        }
        return out
    }

    private fun parseIcons(obj: JSONObject?): Map<String, HudPackIconEntry> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, HudPackIconEntry>()
        for (key in obj.keys()) {
            val alias = key.trim()
            if (alias.isEmpty()) continue
            val nested = obj.optJSONObject(key)
            if (nested != null) {
                val file = nested.optString("file", "").trim()
                val tint = HudSvgTintMode.fromRaw(nested.optString("tint", ""))
                if (file.isNotEmpty()) out[alias] = HudPackIconEntry(alias, file, tint)
            } else {
                val file = obj.optString(key, "").trim()
                if (file.isNotEmpty()) out[alias] = HudPackIconEntry(alias, file, HudSvgTintMode.STATE)
            }
        }
        return out
    }

    private fun parseCategories(obj: JSONObject?): Map<String, HudStylePatch> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, HudStylePatch>()
        for (key in obj.keys()) {
            obj.optJSONObject(key)?.let { out[key.trim().lowercase(Locale.ROOT)] = parseStylePatch(it) }
        }
        return out
    }

    private fun parsePresentations(obj: JSONObject?): Map<Presentation, HudStylePatch> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<Presentation, HudStylePatch>()
        for (key in obj.keys()) {
            val pres = resolvePresentationKey(key) ?: continue
            obj.optJSONObject(key)?.let { out[pres] = parseStylePatch(it) }
        }
        return out
    }

    private fun resolvePresentationKey(raw: String): Presentation? = when (raw.trim().uppercase(Locale.ROOT)) {
        "VALUE" -> Presentation.VALUE
        "GAUGE" -> Presentation.GAUGE
        "BAR" -> Presentation.BAR
        "THRESHOLD", "INDICATOR" -> Presentation.THRESHOLD
        "ICON" -> Presentation.ICON
        "EPHEMERAL" -> Presentation.EPHEMERAL
        "MINIMAP" -> Presentation.MINIMAP
        else -> null
    }

    private fun parseElements(obj: JSONObject?): List<Pair<String, HudStylePatch>> {
        if (obj == null) return emptyList()
        val out = ArrayList<Pair<String, HudStylePatch>>()
        for (key in obj.keys()) {
            val pattern = key.trim()
            val child = obj.optJSONObject(key)
            if (pattern.isNotEmpty() && child != null) {
                out += pattern to parseStylePatch(child)
            }
        }
        return out
    }

    private fun parseStylePatch(obj: JSONObject): HudStylePatch {
        val typo = obj.optJSONObject("typography")
        return HudStylePatch(
            card = obj.optJSONObject("card")?.let(::parseCardPatch),
            labelTypography = (typo?.optJSONObject("label") ?: obj.optJSONObject("label"))?.let(::parseTypography),
            valueTypography = (typo?.optJSONObject("value") ?: obj.optJSONObject("value"))?.let(::parseTypography),
            unitTypography = (typo?.optJSONObject("unit") ?: obj.optJSONObject("unit"))?.let(::parseTypography),
            layout = obj.optJSONObject("layout")?.let(::parseLayoutSpec),
            icon = optTrimmed(obj, "icon"),
            iconOn = optTrimmed(obj, "iconOn"),
            iconOff = optTrimmed(obj, "iconOff"),
            iconLow = optTrimmed(obj, "iconLow"),
            onColorArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "onColor")),
            offColorArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "offColor")),
            lowColorArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "lowColor")),
            gauge = obj.optJSONObject("gauge")?.let(::parseGaugePatch),
            bar = obj.optJSONObject("bar")?.let(::parseBarPatch),
        )
    }

    private fun parseCardPatch(obj: JSONObject): HudCardThemePatch {
        val padObj = obj.optJSONObject("paddingPct")
        val pad = if (padObj != null) {
            val x = optFloat(padObj, "x")
            val y = optFloat(padObj, "y")
            HudPaddingPct(
                left = optFloat(padObj, "left") ?: x ?: HudPaddingPct.DEFAULT_PAD_X_PCT,
                top = optFloat(padObj, "top") ?: y ?: HudPaddingPct.DEFAULT_PAD_Y_PCT,
                right = optFloat(padObj, "right") ?: x ?: HudPaddingPct.DEFAULT_PAD_X_PCT,
                bottom = optFloat(padObj, "bottom") ?: y ?: HudPaddingPct.DEFAULT_PAD_Y_PCT,
            )
        } else {
            null
        }
        return HudCardThemePatch(
            fillArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "fillColor")),
            borderArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "borderColor")),
            borderWidthPct = optFloat(obj, "borderWidthPct"),
            cornerRadiusPct = optFloat(obj, "cornerRadiusPct"),
            paddingPct = pad,
        )
    }

    private fun parseTypography(obj: JSONObject): HudTypographyPatch = HudTypographyPatch(
        font = optTrimmed(obj, "font"),
        sizePct = optFloat(obj, "sizePct"),
        colorArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "color")),
        bold = optBool(obj, "bold"),
        italic = optBool(obj, "italic") ?: optBool(obj, "cursive"),
        scratched = optBool(obj, "scratched") ?: optBool(obj, "strikethrough"),
        underline = optBool(obj, "underline"),
        uppercase = optBool(obj, "uppercase"),
        letterSpacingEm = optFloat(obj, "letterSpacingEm"),
        outlineArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "outlineColor")),
        outlineWidthPct = optFloat(obj, "outlineWidthPct"),
        shadowArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "shadowColor")),
    )

    private fun parseLayoutSpec(obj: JSONObject): HudInnerLayoutSpec {
        val mode = HudInnerLayoutMode.fromRaw(optTrimmed(obj, "mode"))
        val order = parseSlotList(obj.optJSONArray("order")) ?: HudInnerLayoutSpec.DEFAULT_SLOT_ORDER
        val leftCol = parseColumnBranch(
            branchObj = obj.optJSONObject("left"),
            defaultSlots = listOf(HudInnerSlot.ICON, HudInnerSlot.LABEL),
            defaultAlign = HudHAlign.LEFT,
        )
        val rightCol = parseColumnBranch(
            branchObj = obj.optJSONObject("right"),
            defaultSlots = listOf(HudInnerSlot.VALUE, HudInnerSlot.UNIT),
            defaultAlign = HudHAlign.RIGHT,
        )
        val split = (optFloat(obj, "splitPct") ?: HudInnerLayoutSpec.DEFAULT_SPLIT_PCT)
            .coerceIn(MIN_SPLIT_PCT, MAX_SPLIT_PCT)

        return HudInnerLayoutSpec(
            mode = mode,
            order = order,
            gapPct = optFloat(obj, "gapPct") ?: HudInnerLayoutSpec.DEFAULT_GAP_PCT,
            align = HudHAlign.fromRaw(optTrimmed(obj, "align")),
            verticalAlign = HudVAlign.fromRaw(optTrimmed(obj, "verticalAlign") ?: "baseline"),
            splitPct = split,
            leftColumn = leftCol,
            rightColumn = rightCol,
            slots = parseSlotsMap(obj.optJSONObject("slots")),
        )
    }

    private fun parseColumnBranch(
        branchObj: JSONObject?,
        defaultSlots: List<HudInnerSlot>,
        defaultAlign: HudHAlign,
    ): HudColumnSpec {
        if (branchObj == null) return HudColumnSpec(defaultSlots, defaultAlign)
        val slots = parseSlotList(branchObj.optJSONArray("slots")) ?: defaultSlots
        val align = optTrimmed(branchObj, "align")?.let(HudHAlign::fromRaw) ?: defaultAlign
        return HudColumnSpec(slots, align)
    }

    private fun parseSlotsMap(slotsObj: JSONObject?): Map<HudInnerSlot, HudSlotPlacementPct> {
        if (slotsObj == null) return emptyMap()
        val slotsMap = LinkedHashMap<HudInnerSlot, HudSlotPlacementPct>()
        for (slot in HudInnerSlot.entries) {
            slotsObj.optJSONObject(slot.id)?.let { sObj ->
                slotsMap[slot] = parseSlotPlacement(sObj)
            }
        }
        return slotsMap
    }

    private fun parseSlotPlacement(obj: JSONObject): HudSlotPlacementPct = HudSlotPlacementPct(
        xPct = optFloat(obj, "xPct") ?: 0f,
        yPct = optFloat(obj, "yPct") ?: 0f,
        wPct = optFloat(obj, "wPct") ?: HudSlotPlacementPct.DEFAULT_ICON_W_PCT,
        hPct = optFloat(obj, "hPct") ?: HudSlotPlacementPct.DEFAULT_ICON_H_PCT,
        maxWidthPct = optFloat(obj, "maxWidthPct") ?: HudSlotPlacementPct.DEFAULT_MAX_TEXT_W_PCT,
        sizePct = optFloat(obj, "sizePct"),
        align = HudHAlign.fromRaw(optTrimmed(obj, "align")),
        anchor = HudSlotAnchor.fromRaw(optTrimmed(obj, "anchor") ?: "center_left"),
        visible = optBool(obj, "visible") ?: true,
    )

    private fun parseSlotList(arr: JSONArray?): List<HudInnerSlot>? {
        if (arr == null) return null
        val list = (0 until arr.length()).mapNotNull { HudInnerSlot.fromRaw(arr.optString(it, "")) }
        return list.ifEmpty { null }
    }

    private fun parseGaugePatch(obj: JSONObject): HudGaugeThemePatch = HudGaugeThemePatch(
        trackArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "trackColor")),
        accentArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "accentColor")),
        redlineArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "redlineColor")),
        needleArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "needleColor")),
        tickMajorArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "tickMajorColor")),
        tickMinorArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "tickMinorColor")),
        redlineFraction = optFloat(obj, "redlineFraction")?.coerceIn(MIN_REDLINE_FRAC, 1f),
        strokePct = optFloat(obj, "strokePct"),
        centerXPct = optFloat(obj, "centerXPct"),
        centerYPct = optFloat(obj, "centerYPct"),
        radiusScale = optFloat(obj, "radiusScale")?.coerceIn(MIN_RADIUS_SCALE, MAX_RADIUS_SCALE),
    )

    private fun parseBarPatch(obj: JSONObject): HudBarThemePatch {
        val boxObj = obj.optJSONObject("trackBoxPct")
        val trackBox = boxObj?.let {
            HudRectPct(
                leftPct = optFloat(it, "leftPct") ?: DEFAULT_TRACK_LEFT_PCT,
                topPct = optFloat(it, "topPct") ?: DEFAULT_TRACK_TOP_PCT,
                widthPct = optFloat(it, "widthPct") ?: DEFAULT_TRACK_W_PCT,
                heightPct = optFloat(it, "heightPct") ?: DEFAULT_TRACK_H_PCT,
            )
        }
        val segCount = if (obj.has("segmentCount")) {
            obj.optInt("segmentCount", BarPalette.DEFAULT_SEGMENT_COUNT)
        } else {
            null
        }
        return HudBarThemePatch(
            direction = optTrimmed(obj, "direction")?.let(BarDirection::fromIdOrName),
            trackArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "trackColor")),
            accentArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "accentColor")),
            redlineArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "redlineColor")),
            tickMajorArgb = HudSvgParser.parseColorArgb(optTrimmed(obj, "tickMajorColor")),
            redlineFraction = optFloat(obj, "redlineFraction")?.coerceIn(MIN_REDLINE_FRAC, 1f),
            segmentCount = segCount,
            trackBoxPct = trackBox,
        )
    }

    private fun optTrimmed(obj: JSONObject, key: String): String? =
        if (obj.has(key) && !obj.isNull(key)) obj.optString(key, "").trim().ifEmpty { null } else null

    private fun optFloat(obj: JSONObject, key: String): Float? =
        if (obj.has(key) && !obj.isNull(key)) {
            val d = obj.optDouble(key, Double.NaN)
            if (d.isFinite()) d.toFloat() else null
        } else {
            null
        }

    private fun optBool(obj: JSONObject, key: String): Boolean? =
        if (obj.has(key) && !obj.isNull(key)) obj.optBoolean(key) else null
}
