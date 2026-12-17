package dev.tvsopen.trip

import dev.tvsopen.protocol.SignalCatalog
import java.util.Locale
import org.json.JSONObject

/** Video orientation a Design Pack layout was arranged for. */
enum class HudPackLayoutOrientation {
    LANDSCAPE,
    PORTRAIT,
    ANY,
    ;

    fun fits(isPortrait: Boolean): Boolean = when (this) {
        LANDSCAPE -> !isPortrait
        PORTRAIT -> isPortrait
        ANY -> true
    }

    companion object {
        fun fromRaw(raw: String?): HudPackLayoutOrientation = when (raw?.trim()?.lowercase(Locale.ROOT)) {
            "landscape" -> LANDSCAPE
            "portrait" -> PORTRAIT
            else -> ANY
        }
    }
}

/** Declared entry in a pack's `manifest.json -> layouts` list. */
data class HudPackLayoutEntry(
    val name: String,
    val relativePath: String,
    val orientation: HudPackLayoutOrientation = HudPackLayoutOrientation.ANY,
)

/** A pack's ready-made widget arrangement, offered to the rider as a [HudPreset]. */
internal class HudPackLayout(
    val orientation: HudPackLayoutOrientation,
    val preset: HudPreset,
)

/** Decodes the `layouts/<name>.json` files of a Design Pack. */
internal object HudPackLayouts {
    /**
     * Read the `widgets` of a layout file, which has the same shape as a trip's
     * `hud.json`. Widget `id`s are optional because applying a preset assigns
     * new ones. A widget keeps a pack override only when it opts out to the
     * built-in style, since no other pack is known to be installed.
     *
     * Returns null when [jsonText] is not a layout or places no widgets.
     */
    fun decodeWidgets(jsonText: String): List<HudWidget>? = runCatching {
        val widgets = JSONObject(jsonText).getJSONArray("widgets")
        for (i in 0 until widgets.length()) {
            val widget = widgets.getJSONObject(i)
            if (!widget.has("id")) widget.put("id", "tpl-$i")
        }
        HudLayoutCodec.decodeWidgets(widgets).map { w ->
            val optsOut = w.designPackId.equals(HudLayout.DEFAULT_PACK_ID, ignoreCase = true)
            if (optsOut) w else w.copy(designPackId = null)
        }
    }.getOrNull()?.ifEmpty { null }
}

/**
 * Apply a just-imported pack. Its first layout in [packLayouts] is placed only
 * when nothing would be lost, i.e. this layout is empty or still the untouched
 * starter; otherwise the rider's widgets stay and only the style changes.
 */
internal fun HudLayout.withImportedPack(
    packId: String,
    packLayouts: List<HudPreset>,
    catalog: SignalCatalog?,
    isPortrait: Boolean,
): HudLayout {
    val preset = packLayouts.firstOrNull()
    return if (preset != null && hasOnlyDefaultWidgets(catalog, isPortrait)) {
        applyPreset(preset)
    } else {
        withDesignPack(packId)
    }
}

private fun HudLayout.hasOnlyDefaultWidgets(catalog: SignalCatalog?, isPortrait: Boolean): Boolean {
    val starter = catalog?.let { HudLayout().applyPreset(HudPresets.starter(it, isPortrait)) }
    return widgets.isEmpty() || widgetsWithoutIds() == starter?.widgetsWithoutIds()
}

private fun HudLayout.widgetsWithoutIds(): List<HudWidget> = orderedWidgets().map { it.copy(id = "") }
