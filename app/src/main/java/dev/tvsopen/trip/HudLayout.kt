package dev.tvsopen.trip

import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.RoninU368Signals
import dev.tvsopen.protocol.SignalCatalog
import dev.tvsopen.protocol.SignalDef
import dev.tvsopen.protocol.SignalKind
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/** How a HUD widget behaves when its signal has no fresh sample at the current time. */
enum class MissingValueBehavior {
    /** Show `—` (or an unlit indicator) so the layout remains visible. */
    DASH,

    /** Hide the widget until a fresh sample arrives. */
    HIDE,
}

/**
 * One configurable HUD element placed over the oriented video rectangle.
 *
 * [centerX], [centerY], [width], and [height] are normalized to `[0, 1]` of the
 * oriented video dimensions with origin `(0, 0)` at the top left. [rotationDegrees]
 * is clockwise around `(centerX, centerY)` in isotropic pixel space, separate from
 * camera orientation.
 */
data class HudWidget(
    val id: String,
    val signalId: String,
    val presentation: Presentation,
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
    val rotationDegrees: Float = 0f,
    val opacity: Float = 1f,
    val backgroundOpacity: Float = 1f,
    val iconOnOpacity: Float = 1f,
    val iconOffOpacity: Float = 1f,
    val textColorArgb: Int? = null,
    val textOpacity: Float = 1f,
    val valueColorArgb: Int? = null,
    val valueOpacity: Float = 1f,
    val invertBoolean: Boolean = false,
    val thresholdMode: ThresholdMode = ThresholdMode.TERNARY,
    val thresholdComparator: ThresholdComparator = ThresholdComparator.GREATER,
    val thresholdVisual: ThresholdVisualStyle = ThresholdVisualStyle.AUTO,
    val thresholdValue: Double = 0.0,
    val lowColorArgb: Int? = null,
    val gaugeStyle: GaugeStyle = GaugeStyle.ARC,
    val barStyle: BarStyle = BarStyle.CONTINUOUS,
    val barDirection: BarDirection = BarDirection.LEFT_TO_RIGHT,
    val designPackId: String? = null,
    val miniMapStyle: MiniMapStyle = MiniMapStyle.VECTOR,
    val miniMapCamera: MiniMapCameraMode = MiniMapCameraMode.FOLLOW_HEADING_UP,
    val miniMapZoom: MiniMapZoom = MiniMapZoom.MEDIUM,
    val miniMapPerspective: MiniMapPerspective = MiniMapPerspective.TOP_DOWN,
    val miniMapTiltDegrees: Float = DEFAULT_MINIMAP_TILT_DEG,
    val miniMapWindowEnabled: Boolean = true,
    val miniMapAheadMeters: Float = DEFAULT_MINIMAP_AHEAD_M,
    val miniMapBehindMeters: Float = DEFAULT_MINIMAP_BEHIND_M,
    val miniMapTrailColor: MiniMapTrailColor = MiniMapTrailColor.SPEED_HEATMAP,
    val miniMapShowAhead: Boolean = true,
    val miniMapShowRings: Boolean = true,
    val miniMapDarkTiles: Boolean = true,
    val miniMapHighlights: Set<MapHighlightKind> = emptySet(),
    val onColorArgb: Int? = null,
    val offColorArgb: Int? = null,
    val layerOrder: Int = 0,
    val whenMissing: MissingValueBehavior = MissingValueBehavior.DASH,
) {
    /** Clamp dimensions, position inside the `[0, 1]` video rectangle, rotation, and opacities. */
    fun sanitized(): HudWidget {
        val w = width.takeIf(Float::isFinite)?.coerceIn(MIN_SIZE, 1f) ?: DEFAULT_LANDSCAPE_WIDTH
        val h = height.takeIf(Float::isFinite)?.coerceIn(MIN_SIZE, 1f) ?: DEFAULT_LANDSCAPE_HEIGHT
        val halfW = w / 2f
        val halfH = h / 2f
        val cx = centerX.takeIf(Float::isFinite)?.coerceIn(halfW, 1f - halfW) ?: HALF
        val cy = centerY.takeIf(Float::isFinite)?.coerceIn(halfH, 1f - halfH) ?: HALF
        val rot = rotationDegrees.takeIf(Float::isFinite)?.coerceIn(-MAX_ROTATION_DEG, MAX_ROTATION_DEG) ?: 0f
        return copy(
            centerX = cx,
            centerY = cy,
            width = w,
            height = h,
            rotationDegrees = rot,
            opacity = sanitizeOpacity(opacity),
            backgroundOpacity = sanitizeOpacity(backgroundOpacity),
            iconOnOpacity = sanitizeOpacity(iconOnOpacity),
            iconOffOpacity = sanitizeOpacity(iconOffOpacity),
            textOpacity = sanitizeOpacity(textOpacity),
            valueOpacity = sanitizeOpacity(valueOpacity),
            thresholdValue = thresholdValue.takeIf(Double::isFinite) ?: 0.0,
            miniMapTiltDegrees = sanitizeRange(
                miniMapTiltDegrees,
                MIN_MINIMAP_TILT_DEG,
                MAX_MINIMAP_TILT_DEG,
                DEFAULT_MINIMAP_TILT_DEG,
            ),
            miniMapAheadMeters = sanitizeRange(
                miniMapAheadMeters,
                MIN_MINIMAP_AHEAD_M,
                MAX_MINIMAP_AHEAD_M,
                DEFAULT_MINIMAP_AHEAD_M,
            ),
            miniMapBehindMeters = sanitizeRange(
                miniMapBehindMeters,
                MIN_MINIMAP_BEHIND_M,
                MAX_MINIMAP_BEHIND_M,
                DEFAULT_MINIMAP_BEHIND_M,
            ),
        )
    }

    companion object {
        const val MIN_SIZE = 0.06f
        const val MAX_ROTATION_DEG = 360f
        const val DEFAULT_MINIMAP_TILT_DEG = 58f
        const val MIN_MINIMAP_TILT_DEG = 35f
        const val MAX_MINIMAP_TILT_DEG = 70f
        const val DEFAULT_MINIMAP_AHEAD_M = 150f
        const val MIN_MINIMAP_AHEAD_M = 20f
        const val MAX_MINIMAP_AHEAD_M = 600f
        const val DEFAULT_MINIMAP_BEHIND_M = 40f
        const val MIN_MINIMAP_BEHIND_M = 0f
        const val MAX_MINIMAP_BEHIND_M = 300f
        internal const val DEFAULT_LANDSCAPE_WIDTH = 0.24f
        internal const val DEFAULT_LANDSCAPE_HEIGHT = 0.18f
        internal const val DEFAULT_PORTRAIT_WIDTH = 0.42f
        internal const val DEFAULT_PORTRAIT_HEIGHT = 0.11f
        private const val HALF = 0.5f

        private fun sanitizeOpacity(raw: Float): Float = raw.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 1f

        internal fun sanitizeRange(raw: Float, minVal: Float, maxVal: Float, fallback: Float): Float =
            raw.takeIf(Float::isFinite)?.coerceIn(minVal, maxVal) ?: fallback
    }
}

/**
 * `hud.json`: per-trip HUD widget list, preset provenance, and signed millisecond
 * sync adjustment ([hudDelayMs]). Every edit bumps [revision] so an export job can
 * snapshot the exact revision it rendered.
 */
@Suppress("TooManyFunctions") // cohesive immutable editing operations for a single HUD layout
data class HudLayout(
    val revision: Int = 1,
    val presetId: String? = null,
    val designPackId: String? = null,
    val hudDelayMs: Long = 0L,
    val showLostFrameWarning: Boolean = true,
    val widgets: List<HudWidget> = emptyList(),
    val schema: Int = SCHEMA,
) {
    /** Widgets ordered back-to-front (lowest [HudWidget.layerOrder] first). */
    fun orderedWidgets(): List<HudWidget> = widgets.sortedWith(compareBy({ it.layerOrder }, { it.id }))

    fun widget(id: String): HudWidget? = widgets.firstOrNull { it.id == id }

    /** Add a new widget for [signal] on top of existing layers. */
    fun addWidget(
        signal: SignalDef,
        isPortrait: Boolean,
        presentation: Presentation = defaultPresentation(signal),
        id: String = newWidgetId(),
    ): HudLayout {
        val chosen = if (presentation in signal.presentations) presentation else defaultPresentation(signal)
        val (baseW, baseH) = defaultSizeFor(chosen, isPortrait)
        val step = (widgets.size % CASCADE_STEPS) * CASCADE_STEP
        val nextLayer = (widgets.maxOfOrNull { it.layerOrder } ?: -1) + 1
        val created = HudWidget(
            id = id,
            signalId = signal.id,
            presentation = chosen,
            centerX = HALF + step,
            centerY = HALF + step,
            width = baseW,
            height = baseH,
            invertBoolean = signal.kind == SignalKind.FLAG && HudBooleanIcons.defaultInvertFor(signal.id),
            layerOrder = nextLayer,
        ).sanitized()
        return copy(revision = revision + 1, widgets = normalizeLayers(orderedWidgets() + created))
    }

    /** Transform one widget in place, clamping bounds and bumping [revision] if it changed. */
    fun updateWidget(id: String, transform: (HudWidget) -> HudWidget): HudLayout {
        var changed = false
        val updated = widgets.map { current ->
            if (current.id != id) {
                current
            } else {
                val next = transform(current).copy(id = current.id, layerOrder = current.layerOrder).sanitized()
                if (next != current) changed = true
                next
            }
        }
        return if (changed) copy(revision = revision + 1, widgets = updated) else this
    }

    /** Move [id] one step toward the front. */
    fun bringForward(id: String): HudLayout = shiftLayer(id, delta = 1)

    /** Move [id] one step toward the back. */
    fun sendBackward(id: String): HudLayout = shiftLayer(id, delta = -1)

    /** Duplicate [id] slightly offset and placed on top. */
    fun duplicateWidget(id: String, newId: String = newWidgetId()): HudLayout {
        val source = widget(id) ?: return this
        val nextLayer = (widgets.maxOfOrNull { it.layerOrder } ?: -1) + 1
        val copyWidget = source.copy(
            id = newId,
            centerX = source.centerX + DUPLICATE_OFFSET,
            centerY = source.centerY + DUPLICATE_OFFSET,
            layerOrder = nextLayer,
        ).sanitized()
        return copy(revision = revision + 1, widgets = normalizeLayers(orderedWidgets() + copyWidget))
    }

    fun removeWidget(id: String): HudLayout {
        if (widgets.none { it.id == id }) return this
        val remaining = orderedWidgets().filterNot { it.id == id }
        return copy(revision = revision + 1, widgets = normalizeLayers(remaining))
    }

    fun withSyncDelay(delayMs: Long): HudLayout {
        val clamped = delayMs.coerceIn(-MAX_SYNC_DELAY_MS, MAX_SYNC_DELAY_MS)
        return if (clamped == hudDelayMs) this else copy(revision = revision + 1, hudDelayMs = clamped)
    }

    fun withShowLostFrameWarning(enabled: Boolean): HudLayout =
        if (enabled == showLostFrameWarning) this else copy(revision = revision + 1, showLostFrameWarning = enabled)

    fun withDesignPack(packId: String?): HudLayout {
        val normalized = packId?.trim()?.takeIf { it.isNotEmpty() && !it.equals(DEFAULT_PACK_ID, ignoreCase = true) }
        return if (normalized == designPackId) this else copy(revision = revision + 1, designPackId = normalized)
    }

    /** Replace widgets with an editable copy of [preset], keeping [hudDelayMs] and any pack it does not set. */
    fun applyPreset(preset: HudPreset, idFactory: () -> String = ::newWidgetId): HudLayout {
        val fresh = preset.widgets
            .sortedBy { it.layerOrder }
            .mapIndexed { index, w -> w.copy(id = idFactory(), layerOrder = index).sanitized() }
        return copy(
            revision = revision + 1,
            presetId = preset.id,
            designPackId = preset.designPackId ?: designPackId,
            widgets = fresh,
        )
    }

    private fun shiftLayer(id: String, delta: Int): HudLayout {
        val ordered = orderedWidgets().toMutableList()
        val index = ordered.indexOfFirst { it.id == id }
        val target = index + delta
        if (index < 0 || target !in ordered.indices) return this
        val moved = ordered[index]
        ordered[index] = ordered[target]
        ordered[target] = moved
        return copy(revision = revision + 1, widgets = normalizeLayers(ordered))
    }

    companion object {
        const val SCHEMA = 1
        const val DEFAULT_PACK_ID = "default"
        const val MAX_SYNC_DELAY_MS = 60_000L
        private const val HALF = 0.5f
        private const val DUPLICATE_OFFSET = 0.04f
        private const val CASCADE_STEP = 0.03f
        private const val CASCADE_STEPS = 5
        private const val GAUGE_LANDSCAPE_HEIGHT = 0.28f
        private const val GAUGE_PORTRAIT_HEIGHT = 0.18f
        private const val ICON_LANDSCAPE_WIDTH = 0.13f
        private const val ICON_LANDSCAPE_HEIGHT = 0.18f
        private const val ICON_PORTRAIT_WIDTH = 0.22f
        private const val ICON_PORTRAIT_HEIGHT = 0.11f
        private const val MINIMAP_LANDSCAPE_WIDTH = 0.26f
        private const val MINIMAP_LANDSCAPE_HEIGHT = 0.44f
        private const val MINIMAP_PORTRAIT_WIDTH = 0.46f
        private const val MINIMAP_PORTRAIT_HEIGHT = 0.26f
        private const val SHIFT_INDICATION_ID = "u368.11.shift_indication"
        private const val ID_RADIX = 36
        private const val ID_LENGTH = 6
        private const val WIDGET_ID_BOUND = 2_176_782_336L

        fun defaultPresentation(signal: SignalDef): Presentation = when {
            Presentation.MINIMAP in signal.presentations -> Presentation.MINIMAP
            signal.kind == SignalKind.FLAG -> Presentation.ICON
            signal.id == SHIFT_INDICATION_ID && Presentation.THRESHOLD in signal.presentations ->
                Presentation.THRESHOLD
            else -> Presentation.VALUE
        }

        private fun defaultSizeFor(presentation: Presentation, isPortrait: Boolean): Pair<Float, Float> =
            when (presentation) {
                Presentation.MINIMAP -> if (isPortrait) {
                    MINIMAP_PORTRAIT_WIDTH to MINIMAP_PORTRAIT_HEIGHT
                } else {
                    MINIMAP_LANDSCAPE_WIDTH to MINIMAP_LANDSCAPE_HEIGHT
                }
                Presentation.GAUGE -> if (isPortrait) {
                    HudWidget.DEFAULT_PORTRAIT_WIDTH to GAUGE_PORTRAIT_HEIGHT
                } else {
                    HudWidget.DEFAULT_LANDSCAPE_WIDTH to GAUGE_LANDSCAPE_HEIGHT
                }
                Presentation.THRESHOLD, Presentation.ICON, Presentation.EPHEMERAL -> if (isPortrait) {
                    ICON_PORTRAIT_WIDTH to ICON_PORTRAIT_HEIGHT
                } else {
                    ICON_LANDSCAPE_WIDTH to ICON_LANDSCAPE_HEIGHT
                }
                else -> if (isPortrait) {
                    HudWidget.DEFAULT_PORTRAIT_WIDTH to HudWidget.DEFAULT_PORTRAIT_HEIGHT
                } else {
                    HudWidget.DEFAULT_LANDSCAPE_WIDTH to HudWidget.DEFAULT_LANDSCAPE_HEIGHT
                }
            }

        fun newWidgetId(random: Random = Random.Default): String =
            "w-" + random.nextLong(WIDGET_ID_BOUND).toString(ID_RADIX).padStart(ID_LENGTH, '0')

        private fun normalizeLayers(ordered: List<HudWidget>): List<HudWidget> =
            ordered.mapIndexed { index, w -> w.copy(layerOrder = index) }
    }
}

/** A named HUD template (built-in or saved by the rider). */
data class HudPreset(
    val id: String,
    val name: String,
    val widgets: List<HudWidget>,
    val builtIn: Boolean = false,
    /** Design Pack this preset is styled for; applying the preset also selects it. */
    val designPackId: String? = null,
)

/** Built-in aspect-aware presets: Blank and Speed + RPM + Gear. */
object HudPresets {
    const val BLANK_ID = "blank"
    const val STARTER_ID = "starter"

    fun blank(): HudPreset = HudPreset(id = BLANK_ID, name = "Blank", widgets = emptyList(), builtIn = true)

    fun starter(catalog: SignalCatalog, isPortrait: Boolean): HudPreset {
        val ids = RoninU368Signals.presetSignalIds
        val speed = catalog.signal(ids[0]) ?: catalog.signals.firstOrNull()
        val rpm = catalog.signal(ids[1])
        val gear = catalog.signal(ids[2])
        val slots = if (isPortrait) PORTRAIT_SLOTS else LANDSCAPE_SLOTS
        val widgets = ArrayList<HudWidget>(STARTER_COUNT)
        speed?.let {
            widgets += slots[0].toWidget(it.id, Presentation.VALUE, layerOrder = 0)
        }
        rpm?.let {
            val pres = if (Presentation.GAUGE in it.presentations) Presentation.GAUGE else Presentation.VALUE
            widgets += slots[1].toWidget(it.id, pres, layerOrder = 1)
        }
        gear?.let {
            widgets += slots[2].toWidget(it.id, Presentation.VALUE, layerOrder = 2)
        }
        return HudPreset(
            id = STARTER_ID,
            name = "Speed, RPM & Gear",
            widgets = widgets,
            builtIn = true,
        )
    }

    fun builtIns(catalog: SignalCatalog?, isPortrait: Boolean): List<HudPreset> =
        listOfNotNull(blank(), catalog?.let { starter(it, isPortrait) })

    private class Slot(val id: String, val x: Float, val y: Float, val w: Float, val h: Float) {
        fun toWidget(signalId: String, presentation: Presentation, layerOrder: Int): HudWidget =
            HudWidget(id, signalId, presentation, x, y, w, h, layerOrder = layerOrder).sanitized()
    }

    private const val STARTER_COUNT = 3
    private val PORTRAIT_SLOTS = listOf(
        Slot("p-speed", 0.30f, 0.86f, 0.48f, 0.12f),
        Slot("p-rpm", 0.76f, 0.85f, 0.36f, 0.16f),
        Slot("p-gear", 0.82f, 0.10f, 0.24f, 0.10f),
    )
    private val LANDSCAPE_SLOTS = listOf(
        Slot("l-speed", 0.18f, 0.82f, 0.26f, 0.22f),
        Slot("l-rpm", 0.50f, 0.80f, 0.24f, 0.30f),
        Slot("l-gear", 0.88f, 0.16f, 0.16f, 0.20f),
    )
}

/** Oriented dimensions of a saved clip after applying container rotation. */
val VideoInfo.swapsAxes: Boolean
    get() = Math.floorMod(rotationDegrees, HALF_TURN_DEG) != 0

val VideoInfo.orientedWidth: Int
    get() = if (swapsAxes) height else width

val VideoInfo.orientedHeight: Int
    get() = if (swapsAxes) width else height

val VideoInfo.isPortrait: Boolean
    get() = orientedHeight > orientedWidth

private const val HALF_TURN_DEG = 180
private const val DEG_TO_RAD = Math.PI / 180.0

/**
 * Exact displayed video rectangle inside a container of `(containerWidth, containerHeight)`,
 * excluding letterbox or pillarbox bars. Used by the editor gesture layer so taps and
 * drags map directly onto normalized `[0, 1]` video coordinates.
 */
data class VideoViewport(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height

    fun contains(px: Float, py: Float): Boolean =
        width > 0f && height > 0f && px in left..right && py in top..bottom

    fun toNormalizedX(px: Float): Float = if (width <= 0f) 0f else ((px - left) / width).coerceIn(0f, 1f)

    fun toNormalizedY(py: Float): Float = if (height <= 0f) 0f else ((py - top) / height).coerceIn(0f, 1f)

    fun toPixelX(nx: Float): Float = left + nx * width

    fun toPixelY(ny: Float): Float = top + ny * height

    /**
     * Hit-test `(px, py)` against [widgets] from front to back in isotropic pixel
     * space, accounting for each widget's [HudWidget.rotationDegrees].
     */
    fun hitTest(widgets: List<HudWidget>, px: Float, py: Float): HudWidget? {
        if (!contains(px, py)) return null
        val frontToBack = widgets.sortedWith(
            compareByDescending<HudWidget> { it.layerOrder }.thenByDescending { it.id },
        )
        return frontToBack.firstOrNull { widgetContains(it, px, py) }
    }

    /** True when `(px, py)` falls inside [widget]'s rotated pixel box. */
    fun widgetContains(widget: HudWidget, px: Float, py: Float): Boolean {
        val local = toWidgetLocalPx(widget, px, py)
        val halfW = widget.width * width / 2f
        val halfH = widget.height * height / 2f
        return abs(local.first) <= halfW && abs(local.second) <= halfH
    }

    /** Convert viewport point `(px, py)` into [widget]'s unrotated local pixel coordinates. */
    fun toWidgetLocalPx(widget: HudWidget, px: Float, py: Float): Pair<Float, Float> {
        val dx = px - toPixelX(widget.centerX)
        val dy = py - toPixelY(widget.centerY)
        val rad = -widget.rotationDegrees * DEG_TO_RAD
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        return (dx * c - dy * s) to (dx * s + dy * c)
    }

    /** Bottom-right resize handle center in container pixels, rotated with [widget]. */
    fun resizeHandlePx(widget: HudWidget): Pair<Float, Float> {
        val halfW = widget.width * width / 2f
        val halfH = widget.height * height / 2f
        val rad = widget.rotationDegrees * DEG_TO_RAD
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val cx = toPixelX(widget.centerX)
        val cy = toPixelY(widget.centerY)
        return (cx + halfW * c - halfH * s) to (cy + halfW * s + halfH * c)
    }

    companion object {
        private fun hasArea(w: Float, h: Float): Boolean = w > 0f && h > 0f

        fun fit(containerWidth: Float, containerHeight: Float, videoWidth: Int, videoHeight: Int): VideoViewport {
            if (!hasArea(containerWidth, containerHeight) || !hasArea(videoWidth.toFloat(), videoHeight.toFloat())) {
                return VideoViewport(0f, 0f, 0f, 0f)
            }
            val scale = min(containerWidth / videoWidth.toFloat(), containerHeight / videoHeight.toFloat())
            val w = videoWidth * scale
            val h = videoHeight * scale
            return VideoViewport(
                left = (containerWidth - w) / 2f,
                top = (containerHeight - h) / 2f,
                width = w,
                height = h,
            )
        }
    }
}

internal object HudLayoutCodec {
    fun encode(layout: HudLayout): String = JSONObject()
        .put("schema", layout.schema)
        .put("revision", layout.revision)
        .putOpt("presetId", layout.presetId)
        .putOpt("designPackId", layout.designPackId)
        .put("hudDelayMs", layout.hudDelayMs)
        .put("showLostFrameWarning", layout.showLostFrameWarning)
        .put("widgets", encodeWidgets(layout.widgets))
        .toString(2)

    fun decode(text: String): HudLayout? = runCatching {
        val o = JSONObject(text)
        HudLayout(
            revision = o.getInt("revision"),
            presetId = optNullableString(o, "presetId"),
            designPackId = optNullableString(o, "designPackId"),
            hudDelayMs = o.optLong("hudDelayMs", 0L),
            showLostFrameWarning = o.optBoolean("showLostFrameWarning", true),
            widgets = decodeWidgets(o.getJSONArray("widgets")),
            schema = o.optInt("schema", HudLayout.SCHEMA),
        )
    }.getOrNull()

    fun encodeWidgets(widgets: List<HudWidget>): JSONArray = JSONArray().apply {
        for (w in widgets) {
            put(
                JSONObject()
                    .put("id", w.id)
                    .put("signalId", w.signalId)
                    .put("presentation", w.presentation.name)
                    .put("centerX", w.centerX.toDouble())
                    .put("centerY", w.centerY.toDouble())
                    .put("width", w.width.toDouble())
                    .put("height", w.height.toDouble())
                    .put("rotationDegrees", w.rotationDegrees.toDouble())
                    .put("opacity", w.opacity.toDouble())
                    .put("backgroundOpacity", w.backgroundOpacity.toDouble())
                    .put("iconOnOpacity", w.iconOnOpacity.toDouble())
                    .put("iconOffOpacity", w.iconOffOpacity.toDouble())
                    .putOpt("textColorArgb", w.textColorArgb)
                    .put("textOpacity", w.textOpacity.toDouble())
                    .putOpt("valueColorArgb", w.valueColorArgb)
                    .put("valueOpacity", w.valueOpacity.toDouble())
                    .put("invertBoolean", w.invertBoolean)
                    .put("thresholdMode", w.thresholdMode.id)
                    .put("thresholdComparator", w.thresholdComparator.id)
                    .put("thresholdVisual", w.thresholdVisual.id)
                    .put("thresholdValue", w.thresholdValue)
                    .putOpt("lowColorArgb", w.lowColorArgb)
                    .put("gaugeStyle", w.gaugeStyle.id)
                    .put("barStyle", w.barStyle.id)
                    .put("barDirection", w.barDirection.id)
                    .putOpt("designPackId", w.designPackId)
                    .put("miniMapStyle", w.miniMapStyle.id)
                    .put("miniMapCamera", w.miniMapCamera.id)
                    .put("miniMapZoom", w.miniMapZoom.id)
                    .put("miniMapPerspective", w.miniMapPerspective.id)
                    .put("miniMapTiltDegrees", w.miniMapTiltDegrees.toDouble())
                    .put("miniMapWindowEnabled", w.miniMapWindowEnabled)
                    .put("miniMapAheadMeters", w.miniMapAheadMeters.toDouble())
                    .put("miniMapBehindMeters", w.miniMapBehindMeters.toDouble())
                    .put("miniMapTrailColor", w.miniMapTrailColor.id)
                    .put("miniMapShowAhead", w.miniMapShowAhead)
                    .put("miniMapShowRings", w.miniMapShowRings)
                    .put("miniMapDarkTiles", w.miniMapDarkTiles)
                    .put("miniMapHighlights", JSONArray().apply { w.miniMapHighlights.forEach { put(it.id) } })
                    .putOpt("onColorArgb", w.onColorArgb)
                    .putOpt("offColorArgb", w.offColorArgb)
                    .put("layerOrder", w.layerOrder)
                    .put("whenMissing", w.whenMissing.name),
            )
        }
    }

    fun decodeWidgets(arr: JSONArray): List<HudWidget> = (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        val base = HudWidget(
            id = o.getString("id"),
            signalId = o.getString("signalId"),
            presentation = decodePresentation(o.getString("presentation")),
            centerX = o.getDouble("centerX").toFloat(),
            centerY = o.getDouble("centerY").toFloat(),
            width = o.getDouble("width").toFloat(),
            height = o.getDouble("height").toFloat(),
            rotationDegrees = o.optDouble("rotationDegrees", 0.0).toFloat(),
            opacity = o.optDouble("opacity", 1.0).toFloat(),
            backgroundOpacity = o.optDouble("backgroundOpacity", 1.0).toFloat(),
            iconOnOpacity = o.optDouble("iconOnOpacity", 1.0).toFloat(),
            iconOffOpacity = o.optDouble("iconOffOpacity", 1.0).toFloat(),
            textColorArgb = optNullableInt(o, "textColorArgb"),
            textOpacity = o.optDouble("textOpacity", 1.0).toFloat(),
            valueColorArgb = optNullableInt(o, "valueColorArgb"),
            valueOpacity = o.optDouble("valueOpacity", 1.0).toFloat(),
            invertBoolean = o.optBoolean("invertBoolean", false),
            thresholdMode = ThresholdMode.fromIdOrName(o.optString("thresholdMode", ThresholdMode.TERNARY.id)),
            thresholdComparator = ThresholdComparator.fromIdOrName(
                o.optString("thresholdComparator", ThresholdComparator.GREATER.id),
            ),
            thresholdVisual = ThresholdVisualStyle.fromIdOrName(
                o.optString("thresholdVisual", ThresholdVisualStyle.AUTO.id),
            ),
            thresholdValue = o.optDouble("thresholdValue", 0.0),
            lowColorArgb = optNullableInt(o, "lowColorArgb"),
            gaugeStyle = GaugeStyle.fromIdOrName(o.optString("gaugeStyle", GaugeStyle.ARC.id)),
            barStyle = BarStyle.fromIdOrName(o.optString("barStyle", BarStyle.CONTINUOUS.id)),
            barDirection = BarDirection.fromIdOrName(o.optString("barDirection", BarDirection.LEFT_TO_RIGHT.id)),
            designPackId = optNullableString(o, "designPackId"),
            onColorArgb = optNullableInt(o, "onColorArgb"),
            offColorArgb = optNullableInt(o, "offColorArgb"),
            layerOrder = o.optInt("layerOrder", i),
            whenMissing = MissingValueBehavior.valueOf(o.optString("whenMissing", MissingValueBehavior.DASH.name)),
        )
        applyDecodedMiniMap(base, o).sanitized()
    }

    private fun applyDecodedMiniMap(base: HudWidget, o: JSONObject): HudWidget = base.copy(
        miniMapStyle = MiniMapStyle.fromIdOrName(o.optString("miniMapStyle", MiniMapStyle.VECTOR.id)),
        miniMapCamera = MiniMapCameraMode.fromIdOrName(
            o.optString("miniMapCamera", MiniMapCameraMode.FOLLOW_HEADING_UP.id),
        ),
        miniMapZoom = MiniMapZoom.fromIdOrName(o.optString("miniMapZoom", MiniMapZoom.MEDIUM.id)),
        miniMapPerspective = MiniMapPerspective.fromIdOrName(
            o.optString("miniMapPerspective", MiniMapPerspective.TOP_DOWN.id),
        ),
        miniMapTiltDegrees = o.optDouble(
            "miniMapTiltDegrees",
            HudWidget.DEFAULT_MINIMAP_TILT_DEG.toDouble(),
        ).toFloat(),
        miniMapWindowEnabled = o.optBoolean("miniMapWindowEnabled", true),
        miniMapAheadMeters = o.optDouble(
            "miniMapAheadMeters",
            HudWidget.DEFAULT_MINIMAP_AHEAD_M.toDouble(),
        ).toFloat(),
        miniMapBehindMeters = o.optDouble(
            "miniMapBehindMeters",
            HudWidget.DEFAULT_MINIMAP_BEHIND_M.toDouble(),
        ).toFloat(),
        miniMapTrailColor = MiniMapTrailColor.fromIdOrName(
            o.optString("miniMapTrailColor", MiniMapTrailColor.SPEED_HEATMAP.id),
        ),
        miniMapShowAhead = o.optBoolean("miniMapShowAhead", true),
        miniMapShowRings = o.optBoolean("miniMapShowRings", true),
        miniMapDarkTiles = o.optBoolean("miniMapDarkTiles", true),
        miniMapHighlights = decodeHighlights(o.optJSONArray("miniMapHighlights")),
    )

    private fun decodeHighlights(arr: JSONArray?): Set<MapHighlightKind> {
        if (arr == null) return emptySet()
        val out = LinkedHashSet<MapHighlightKind>(arr.length())
        for (i in 0 until arr.length()) {
            MapHighlightKind.fromIdOrName(arr.optString(i, ""))?.let(out::add)
        }
        return out
    }

    private fun decodePresentation(raw: String): Presentation =
        if (raw == LEGACY_INDICATOR) Presentation.ICON else Presentation.valueOf(raw)

    private fun optNullableInt(o: JSONObject, key: String): Int? =
        if (o.has(key) && !o.isNull(key)) o.getInt(key) else null

    private fun optNullableString(o: JSONObject, key: String): String? =
        if (o.has(key) && !o.isNull(key)) o.getString(key).trim().takeIf { it.isNotEmpty() } else null

    private const val LEGACY_INDICATOR = "INDICATOR"
}

/**
 * User-saved HUD presets stored under [root] in `presets.json`. Applying a
 * preset copies its widgets with new IDs so edits to one trip never alter
 * saved presets or other trips.
 */
class HudPresetStore(private val root: File) {
    private val file: File get() = File(root, "presets.json")

    fun listUserPresets(): List<HudPreset> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                HudPreset(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    widgets = HudLayoutCodec.decodeWidgets(o.getJSONArray("widgets")),
                    builtIn = false,
                )
            }
        }.getOrDefault(emptyList())
    }

    fun listAll(catalog: SignalCatalog?, isPortrait: Boolean): List<HudPreset> =
        HudPresets.builtIns(catalog, isPortrait) + listUserPresets()

    @Throws(IOException::class)
    fun save(name: String, widgets: List<HudWidget>, id: String = newPresetId()): HudPreset {
        val cleanName = name.trim().ifEmpty { "Custom preset" }
        val templateWidgets = widgets
            .sortedBy { it.layerOrder }
            .mapIndexed { idx, w -> w.copy(id = "tpl-$idx", layerOrder = idx).sanitized() }
        val preset = HudPreset(id = id, name = cleanName, widgets = templateWidgets, builtIn = false)
        val existing = listUserPresets().filterNot { it.id == id }
        persist(existing + preset)
        return preset
    }

    @Throws(IOException::class)
    fun delete(id: String): Boolean {
        val existing = listUserPresets()
        val remaining = existing.filterNot { it.id == id }
        if (remaining.size == existing.size) return false
        persist(remaining)
        return true
    }

    @Throws(IOException::class)
    private fun persist(presets: List<HudPreset>) {
        if (!root.exists() && !root.mkdirs()) throw IOException("cannot create $root")
        val arr = JSONArray().apply {
            for (p in presets) {
                put(
                    JSONObject()
                        .put("id", p.id)
                        .put("name", p.name)
                        .put("widgets", HudLayoutCodec.encodeWidgets(p.widgets)),
                )
            }
        }
        val tmp = File(root, "presets.json.tmp")
        tmp.writeText(arr.toString(2))
        if (!tmp.renameTo(file)) {
            tmp.delete()
            throw IOException("cannot replace $file")
        }
    }

    companion object {
        private const val PRESET_ID_RADIX = 36
        private const val PRESET_ID_LENGTH = 6
        private const val PRESET_ID_BOUND = 2_176_782_336L

        fun newPresetId(random: Random = Random.Default): String =
            "preset-" + random.nextLong(PRESET_ID_BOUND).toString(PRESET_ID_RADIX).padStart(PRESET_ID_LENGTH, '0')
    }
}
