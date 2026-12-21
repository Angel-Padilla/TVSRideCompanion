package dev.tvsopen.trip

import dev.tvsopen.protocol.Presentation
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject

/**
 * Primary background layer of the Jog-Tracker Trip Summary stage.
 *
 * - [MEDIA]: Approach A photo/video fills the background (with grading opacity scrim),
 *   and the GPS track can appear as a floating inset card element.
 * - [GPS_TRACK]: The GPS route map fills the background (with grading opacity scrim),
 *   and the Approach A photo/video can appear as a floating PiP inset element.
 */
enum class SummaryStageBackground(val id: String, val label: String) {
    MEDIA("media", "Photo / Video"),
    GPS_TRACK("gps_track", "GPS Track"),
    ;

    companion object {
        fun fromIdOrName(raw: String?): SummaryStageBackground {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: MEDIA
        }
    }
}

enum class SummaryMediaKind(val id: String) {
    PHOTO("photo"),
    VIDEO("video"),
    ;

    companion object {
        fun fromIdOrName(raw: String?): SummaryMediaKind {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: PHOTO
        }
    }
}

enum class SummaryPlacementKind(val id: String) {
    POINT("point"),
    RANGE("range"),
    ;

    companion object {
        fun fromIdOrName(raw: String?): SummaryPlacementKind {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: POINT
        }
    }
}

/**
 * One Approach A timeline media attachment: either a [SummaryPlacementKind.POINT]
 * photo pin at [atUs] (crossfading smoothly within [radiusUs]) or a
 * [SummaryPlacementKind.RANGE] photo/video span across `[startUs, endUs]`.
 */
data class SummaryMediaItem(
    val id: String,
    val kind: SummaryMediaKind,
    val placement: SummaryPlacementKind,
    /** Relative path inside [TripFiles.dir], e.g. `media/snap-1200.jpg` or `original.mp4`. */
    val relativePath: String,
    val label: String = "",
    val atUs: Long = 0L,
    val radiusUs: Long = DEFAULT_POINT_RADIUS_US,
    val startUs: Long = 0L,
    val endUs: Long = 0L,
    /** Playback offset inside [relativePath] corresponding to [startUs] on the trip timeline. */
    val videoTrimStartUs: Long = 0L,
) {
    companion object {
        const val DEFAULT_POINT_RADIUS_US = 15_000_000L
        private const val SHORT_ID_LEN = 8

        fun newId(): String = "sm-" + UUID.randomUUID().toString().replace("-", "").take(SHORT_ID_LEN)
    }
}

/**
 * Persisted `summary.json` configuration for a trip's Jog-Tracker Summary stage:
 * Approach A background photos & synced video spans, grading opacity scrim,
 * GPS-vs-Media background inversion, and draggable inset element placement.
 */
data class TripSummaryConfig(
    val stageBackground: SummaryStageBackground = SummaryStageBackground.MEDIA,
    val gpsMapStyle: MiniMapStyle = MiniMapStyle.VECTOR,
    val gpsCameraMode: MiniMapCameraMode = MiniMapCameraMode.FULL_TRACK,
    val gpsZoom: MiniMapZoom = MiniMapZoom.MEDIUM,
    val gpsPerspective: MiniMapPerspective = MiniMapPerspective.TOP_DOWN,
    val gpsTiltDegrees: Float = HudWidget.DEFAULT_MINIMAP_TILT_DEG,
    val gpsWindowEnabled: Boolean = true,
    val gpsAheadMeters: Float = HudWidget.DEFAULT_MINIMAP_AHEAD_M,
    val gpsBehindMeters: Float = HudWidget.DEFAULT_MINIMAP_BEHIND_M,
    val gpsShowAhead: Boolean = true,
    val gpsShowRings: Boolean = true,
    val gpsDarkTiles: Boolean = true,
    val gpsHighlights: Set<MapHighlightKind> = emptySet(),
    val primaryMetrics: List<SummaryStatMetric> = DEFAULT_PRIMARY_METRICS,
    val secondaryMetrics: List<SummaryStatMetric> = DEFAULT_SECONDARY_METRICS,
    val showInsetElement: Boolean = true,
    /** Normalized `0..1` center X of the floating inset element (GPS card or Media PiP). */
    val insetX: Float = DEFAULT_INSET_X,
    /** Normalized `0..1` center Y of the floating inset element (GPS card or Media PiP). */
    val insetY: Float = DEFAULT_INSET_Y,
    /** Normalized fraction of stage width (`0.20..0.52`) for the floating inset element. */
    val insetScale: Float = DEFAULT_INSET_SCALE,
    /** Dark gradient scrim strength (`0.0..0.95`) applied over background media or GPS map. */
    val gradingOpacity: Float = DEFAULT_GRADING_OPACITY,
    /** Optional whole-trip fallback background photo relative to [TripFiles.dir]. */
    val wholeTripPhotoPath: String? = null,
    val wholeTripPhotoLabel: String = "Trip background",
    val items: List<SummaryMediaItem> = emptyList(),
) {
    fun withGradingOpacity(opacity: Float): TripSummaryConfig =
        copy(gradingOpacity = opacity.coerceIn(MIN_GRADING_OPACITY, MAX_GRADING_OPACITY))

    fun withInsetPosition(x: Float, y: Float): TripSummaryConfig = copy(
        insetX = x.coerceIn(MIN_INSET_COORD, MAX_INSET_COORD),
        insetY = y.coerceIn(MIN_INSET_COORD, MAX_INSET_COORD),
    )

    fun withInsetScale(scale: Float): TripSummaryConfig =
        copy(insetScale = scale.coerceIn(MIN_INSET_SCALE, MAX_INSET_SCALE))

    fun addItem(item: SummaryMediaItem): TripSummaryConfig = copy(items = items + item)

    fun removeItem(id: String): TripSummaryConfig = copy(items = items.filterNot { it.id == id })

    fun sanitizedGps(): TripSummaryConfig = copy(
        gpsTiltDegrees = HudWidget.sanitizeRange(
            gpsTiltDegrees,
            HudWidget.MIN_MINIMAP_TILT_DEG,
            HudWidget.MAX_MINIMAP_TILT_DEG,
            HudWidget.DEFAULT_MINIMAP_TILT_DEG,
        ),
        gpsAheadMeters = HudWidget.sanitizeRange(
            gpsAheadMeters,
            HudWidget.MIN_MINIMAP_AHEAD_M,
            HudWidget.MAX_MINIMAP_AHEAD_M,
            HudWidget.DEFAULT_MINIMAP_AHEAD_M,
        ),
        gpsBehindMeters = HudWidget.sanitizeRange(
            gpsBehindMeters,
            HudWidget.MIN_MINIMAP_BEHIND_M,
            HudWidget.MAX_MINIMAP_BEHIND_M,
            HudWidget.DEFAULT_MINIMAP_BEHIND_M,
        ),
        primaryMetrics = normalizeSlots(primaryMetrics, PRIMARY_SLOT_COUNT, DEFAULT_PRIMARY_METRICS),
        secondaryMetrics = normalizeSlots(secondaryMetrics, SECONDARY_SLOT_COUNT, DEFAULT_SECONDARY_METRICS),
    )

    fun withPrimaryMetric(slotIndex: Int, metric: SummaryStatMetric): TripSummaryConfig {
        val slots = normalizeSlots(primaryMetrics, PRIMARY_SLOT_COUNT, DEFAULT_PRIMARY_METRICS).toMutableList()
        if (slotIndex in slots.indices) slots[slotIndex] = metric
        return copy(primaryMetrics = slots)
    }

    fun withSecondaryMetric(slotIndex: Int, metric: SummaryStatMetric): TripSummaryConfig {
        val slots = normalizeSlots(secondaryMetrics, SECONDARY_SLOT_COUNT, DEFAULT_SECONDARY_METRICS).toMutableList()
        if (slotIndex in slots.indices) slots[slotIndex] = metric
        return copy(secondaryMetrics = slots)
    }

    fun toggleGpsHighlight(kind: MapHighlightKind): TripSummaryConfig {
        val next = if (kind in gpsHighlights) gpsHighlights - kind else gpsHighlights + kind
        return copy(gpsHighlights = next)
    }

    internal fun toMiniMapWidget(
        id: String,
        backgroundOpacity: Float,
        styleOverride: MiniMapStyle = gpsMapStyle,
    ): HudWidget = HudWidget(
        id = id,
        signalId = PhoneGpsSignals.GPS_MINIMAP_ID,
        presentation = Presentation.MINIMAP,
        centerX = HALF_CENTER,
        centerY = HALF_CENTER,
        width = 1f,
        height = 1f,
        miniMapStyle = styleOverride,
        miniMapCamera = gpsCameraMode,
        miniMapZoom = gpsZoom,
        miniMapPerspective = gpsPerspective,
        miniMapTiltDegrees = gpsTiltDegrees,
        miniMapWindowEnabled = gpsWindowEnabled,
        miniMapAheadMeters = gpsAheadMeters,
        miniMapBehindMeters = gpsBehindMeters,
        miniMapShowAhead = gpsShowAhead,
        miniMapShowRings = gpsShowRings,
        miniMapDarkTiles = gpsDarkTiles,
        miniMapHighlights = gpsHighlights,
        backgroundOpacity = backgroundOpacity,
    ).sanitized()

    companion object {
        const val DEFAULT_GRADING_OPACITY = 0.58f
        const val MIN_GRADING_OPACITY = 0.0f
        const val MAX_GRADING_OPACITY = 0.94f
        const val DEFAULT_INSET_X = 0.78f
        const val DEFAULT_INSET_Y = 0.20f
        const val DEFAULT_INSET_SCALE = 0.34f
        const val PRIMARY_SLOT_COUNT = 4
        const val SECONDARY_SLOT_COUNT = 3
        val DEFAULT_PRIMARY_METRICS: List<SummaryStatMetric> = listOf(
            SummaryStatMetric.DISTANCE,
            SummaryStatMetric.TOP_SPEED,
            SummaryStatMetric.AVG_SPEED,
            SummaryStatMetric.ELEVATION_GAIN_LOSS,
        )
        val DEFAULT_SECONDARY_METRICS: List<SummaryStatMetric> = listOf(
            SummaryStatMetric.PEAK_RPM,
            SummaryStatMetric.MAX_THROTTLE,
            SummaryStatMetric.MAX_ENGINE_TEMP,
        )
        private const val MIN_INSET_COORD = 0.12f
        private const val MAX_INSET_COORD = 0.88f
        private const val MIN_INSET_SCALE = 0.22f
        private const val MAX_INSET_SCALE = 0.52f
        private const val HALF_CENTER = 0.5f

        internal fun normalizeSlots(
            current: List<SummaryStatMetric>,
            count: Int,
            defaults: List<SummaryStatMetric>,
        ): List<SummaryStatMetric> = List(count) { idx ->
            current.getOrNull(idx) ?: defaults.getOrElse(idx) { SummaryStatMetric.NONE }
        }
    }
}

/** Resolved Approach A media state at one instant [tUs] along the trip timeline. */
data class ResolvedSummaryMedia(
    val primaryPath: String? = null,
    val primaryKind: SummaryMediaKind? = null,
    val primaryLabel: String? = null,
    val activeItemId: String? = null,
    /** Target timestamp in microseconds inside [primaryPath] when [primaryKind] is [SummaryMediaKind.VIDEO]. */
    val primaryVideoSeekUs: Long? = null,
    /** Secondary photo path used during smooth crossfades (`0 = primary`, `1 = secondary`). */
    val secondaryPhotoPath: String? = null,
    val secondaryBlend: Float = 0f,
) {
    val hasMedia: Boolean get() = primaryPath != null
}

/**
 * Pure Approach A timeline media resolver:
 * 1. Active [SummaryPlacementKind.RANGE] spans covering [tUs] take top precedence (newest wins).
 * 2. Otherwise the nearest [SummaryPlacementKind.POINT] photo pin within its [SummaryMediaItem.radiusUs]
 *    crossfades smoothly against [TripSummaryConfig.wholeTripPhotoPath].
 * 3. Otherwise falls back to [TripSummaryConfig.wholeTripPhotoPath], or empty when none is set.
 */
object SummaryMediaResolver {
    const val RANGE_EDGE_FADE_US = 1_500_000L
    private const val EDGE_FADE_DIVISOR = 4L
    private const val HALF = 0.5f

    fun resolveAt(config: TripSummaryConfig, tUs: Long): ResolvedSummaryMedia {
        val fallbackPhoto = config.wholeTripPhotoPath
        val activeRange = config.items.lastOrNull {
            it.placement == SummaryPlacementKind.RANGE && tUs in it.startUs..it.endUs
        }
        return if (activeRange != null) {
            resolveRangeHit(activeRange, fallbackPhoto, tUs)
        } else {
            val bestPin = nearestPointPin(config.items, tUs)
            if (bestPin != null) {
                resolvePointHit(bestPin, fallbackPhoto, tUs)
            } else if (fallbackPhoto != null) {
                ResolvedSummaryMedia(
                    primaryPath = fallbackPhoto,
                    primaryKind = SummaryMediaKind.PHOTO,
                    primaryLabel = config.wholeTripPhotoLabel,
                )
            } else {
                ResolvedSummaryMedia()
            }
        }
    }

    private fun resolveRangeHit(
        range: SummaryMediaItem,
        fallbackPhoto: String?,
        tUs: Long,
    ): ResolvedSummaryMedia {
        val spanUs = (range.endUs - range.startUs).coerceAtLeast(1L)
        val fadeWindow = min(RANGE_EDGE_FADE_US, spanUs / EDGE_FADE_DIVISOR)
        val edgeDist = min(tUs - range.startUs, range.endUs - tUs).coerceAtLeast(0L)
        val edgeBlend = if (fadeWindow > 0L && edgeDist < fadeWindow) {
            ((1f - edgeDist.toFloat() / fadeWindow.toFloat()) * HALF).coerceIn(0f, HALF)
        } else {
            0f
        }
        val videoSeek = if (range.kind == SummaryMediaKind.VIDEO) {
            (tUs - range.startUs).coerceAtLeast(0L) + range.videoTrimStartUs
        } else {
            null
        }
        return ResolvedSummaryMedia(
            primaryPath = range.relativePath,
            primaryKind = range.kind,
            primaryLabel = range.label.ifBlank { defaultLabel(range) },
            activeItemId = range.id,
            primaryVideoSeekUs = videoSeek,
            secondaryPhotoPath = fallbackPhoto?.takeIf { edgeBlend > 0f && it != range.relativePath },
            secondaryBlend = if (fallbackPhoto != null) edgeBlend else 0f,
        )
    }

    private fun resolvePointHit(
        pin: SummaryMediaItem,
        fallbackPhoto: String?,
        tUs: Long,
    ): ResolvedSummaryMedia {
        val rad = pin.radiusUs.coerceAtLeast(1L)
        val dist = abs(tUs - pin.atUs).coerceAtMost(rad)
        val norm = (dist.toFloat() / rad.toFloat()).coerceIn(0f, 1f)
        val smoothBlend = norm * norm
        return ResolvedSummaryMedia(
            primaryPath = pin.relativePath,
            primaryKind = SummaryMediaKind.PHOTO,
            primaryLabel = pin.label.ifBlank { defaultLabel(pin) },
            activeItemId = pin.id,
            secondaryPhotoPath = fallbackPhoto?.takeIf { it != pin.relativePath },
            secondaryBlend = smoothBlend,
        )
    }

    private fun nearestPointPin(items: List<SummaryMediaItem>, tUs: Long): SummaryMediaItem? =
        items
            .filter {
                it.placement == SummaryPlacementKind.POINT &&
                    it.kind == SummaryMediaKind.PHOTO &&
                    abs(tUs - it.atUs) <= it.radiusUs.coerceAtLeast(1L)
            }
            .minByOrNull { abs(tUs - it.atUs) }

    private fun defaultLabel(item: SummaryMediaItem): String = when (item.kind) {
        SummaryMediaKind.PHOTO -> "Snapshot"
        SummaryMediaKind.VIDEO -> "Video clip"
    }
}

internal object TripSummaryConfigCodec {
    private const val SCHEMA = 1

    fun encode(config: TripSummaryConfig): String = JSONObject()
        .put("schema", SCHEMA)
        .put("stageBackground", config.stageBackground.id)
        .put("gpsMapStyle", config.gpsMapStyle.id)
        .put("gpsCameraMode", config.gpsCameraMode.id)
        .put("gpsZoom", config.gpsZoom.id)
        .put("gpsPerspective", config.gpsPerspective.id)
        .put("gpsTiltDegrees", config.gpsTiltDegrees.toDouble())
        .put("gpsWindowEnabled", config.gpsWindowEnabled)
        .put("gpsAheadMeters", config.gpsAheadMeters.toDouble())
        .put("gpsBehindMeters", config.gpsBehindMeters.toDouble())
        .put("gpsShowAhead", config.gpsShowAhead)
        .put("gpsShowRings", config.gpsShowRings)
        .put("gpsDarkTiles", config.gpsDarkTiles)
        .put("gpsHighlights", JSONArray().apply { config.gpsHighlights.forEach { put(it.id) } })
        .put("primaryMetrics", JSONArray().apply { config.primaryMetrics.forEach { put(it.id) } })
        .put("secondaryMetrics", JSONArray().apply { config.secondaryMetrics.forEach { put(it.id) } })
        .put("showInsetElement", config.showInsetElement)
        .put("insetX", config.insetX.toDouble())
        .put("insetY", config.insetY.toDouble())
        .put("insetScale", config.insetScale.toDouble())
        .put("gradingOpacity", config.gradingOpacity.toDouble())
        .putOpt("wholeTripPhotoPath", config.wholeTripPhotoPath)
        .put("wholeTripPhotoLabel", config.wholeTripPhotoLabel)
        .put(
            "items",
            JSONArray().apply {
                config.items.forEach { put(encodeItem(it)) }
            },
        )
        .toString(2)

    fun decode(text: String): TripSummaryConfig? = runCatching {
        val o = JSONObject(text)
        val rawItems = o.optJSONArray("items") ?: JSONArray()
        val items = (0 until rawItems.length()).mapNotNull { idx ->
            rawItems.optJSONObject(idx)?.let(::decodeItem)
        }
        TripSummaryConfig(
            stageBackground = SummaryStageBackground.fromIdOrName(o.optString("stageBackground", "")),
            gpsMapStyle = MiniMapStyle.fromIdOrName(o.optString("gpsMapStyle", "")),
            gpsCameraMode = if (o.has("gpsCameraMode")) {
                MiniMapCameraMode.fromIdOrName(o.optString("gpsCameraMode", ""))
            } else {
                MiniMapCameraMode.FULL_TRACK
            },
            gpsZoom = MiniMapZoom.fromIdOrName(o.optString("gpsZoom", MiniMapZoom.MEDIUM.id)),
            gpsPerspective = MiniMapPerspective.fromIdOrName(
                o.optString("gpsPerspective", MiniMapPerspective.TOP_DOWN.id),
            ),
            gpsTiltDegrees = o.optDouble(
                "gpsTiltDegrees",
                HudWidget.DEFAULT_MINIMAP_TILT_DEG.toDouble(),
            ).toFloat(),
            gpsWindowEnabled = o.optBoolean("gpsWindowEnabled", true),
            gpsAheadMeters = o.optDouble(
                "gpsAheadMeters",
                HudWidget.DEFAULT_MINIMAP_AHEAD_M.toDouble(),
            ).toFloat(),
            gpsBehindMeters = o.optDouble(
                "gpsBehindMeters",
                HudWidget.DEFAULT_MINIMAP_BEHIND_M.toDouble(),
            ).toFloat(),
            gpsShowAhead = o.optBoolean("gpsShowAhead", true),
            gpsShowRings = o.optBoolean("gpsShowRings", true),
            gpsDarkTiles = o.optBoolean("gpsDarkTiles", true),
            gpsHighlights = decodeHighlightSet(o.optJSONArray("gpsHighlights")),
            primaryMetrics = decodeMetricList(
                o.optJSONArray("primaryMetrics"),
                TripSummaryConfig.PRIMARY_SLOT_COUNT,
                TripSummaryConfig.DEFAULT_PRIMARY_METRICS,
            ),
            secondaryMetrics = decodeMetricList(
                o.optJSONArray("secondaryMetrics"),
                TripSummaryConfig.SECONDARY_SLOT_COUNT,
                TripSummaryConfig.DEFAULT_SECONDARY_METRICS,
            ),
            showInsetElement = o.optBoolean("showInsetElement", true),
            insetX = o.optDouble("insetX", TripSummaryConfig.DEFAULT_INSET_X.toDouble()).toFloat(),
            insetY = o.optDouble("insetY", TripSummaryConfig.DEFAULT_INSET_Y.toDouble()).toFloat(),
            insetScale = o.optDouble("insetScale", TripSummaryConfig.DEFAULT_INSET_SCALE.toDouble()).toFloat(),
            gradingOpacity = o.optDouble(
                "gradingOpacity",
                TripSummaryConfig.DEFAULT_GRADING_OPACITY.toDouble(),
            ).toFloat().coerceIn(TripSummaryConfig.MIN_GRADING_OPACITY, TripSummaryConfig.MAX_GRADING_OPACITY),
            wholeTripPhotoPath = o.optString("wholeTripPhotoPath", "").takeIf(String::isNotBlank),
            wholeTripPhotoLabel = o.optString("wholeTripPhotoLabel", "Trip background").ifBlank { "Trip background" },
            items = items,
        ).sanitizedGps()
    }.getOrNull()

    private fun decodeHighlightSet(arr: JSONArray?): Set<MapHighlightKind> {
        if (arr == null) return emptySet()
        val out = LinkedHashSet<MapHighlightKind>(arr.length())
        for (i in 0 until arr.length()) {
            MapHighlightKind.fromIdOrName(arr.optString(i, ""))?.let(out::add)
        }
        return out
    }

    private fun decodeMetricList(
        arr: JSONArray?,
        count: Int,
        defaults: List<SummaryStatMetric>,
    ): List<SummaryStatMetric> {
        if (arr == null) return defaults
        val parsed = (0 until min(count, arr.length())).map { idx ->
            SummaryStatMetric.fromIdOrName(arr.optString(idx, ""))
        }
        return TripSummaryConfig.normalizeSlots(parsed, count, defaults)
    }

    private fun encodeItem(item: SummaryMediaItem): JSONObject = JSONObject()
        .put("id", item.id)
        .put("kind", item.kind.id)
        .put("placement", item.placement.id)
        .put("relativePath", item.relativePath)
        .put("label", item.label)
        .put("atUs", item.atUs)
        .put("radiusUs", item.radiusUs)
        .put("startUs", item.startUs)
        .put("endUs", item.endUs)
        .put("videoTrimStartUs", item.videoTrimStartUs)

    private fun decodeItem(o: JSONObject): SummaryMediaItem? {
        val rel = o.optString("relativePath", "").trim()
        val id = o.optString("id", "").trim().ifBlank { SummaryMediaItem.newId() }
        return if (rel.isEmpty() || rel.contains("..")) {
            null
        } else {
            SummaryMediaItem(
                id = id,
                kind = SummaryMediaKind.fromIdOrName(o.optString("kind", "")),
                placement = SummaryPlacementKind.fromIdOrName(o.optString("placement", "")),
                relativePath = rel,
                label = o.optString("label", ""),
                atUs = o.optLong("atUs", 0L).coerceAtLeast(0L),
                radiusUs = o.optLong("radiusUs", SummaryMediaItem.DEFAULT_POINT_RADIUS_US).coerceAtLeast(1L),
                startUs = o.optLong("startUs", 0L).coerceAtLeast(0L),
                endUs = o.optLong("endUs", 0L).coerceAtLeast(0L),
                videoTrimStartUs = o.optLong("videoTrimStartUs", 0L).coerceAtLeast(0L),
            )
        }
    }
}

@Throws(IOException::class)
fun TripStore.saveSummary(files: TripFiles, config: TripSummaryConfig) =
    writeAtomic(files.summary, TripSummaryConfigCodec.encode(config))

fun TripStore.loadSummary(files: TripFiles): TripSummaryConfig =
    files.summary.takeIf(File::isFile)
        ?.let { runCatching { it.readText() }.getOrNull() }
        ?.let(TripSummaryConfigCodec::decode)
        ?: TripSummaryConfig()
