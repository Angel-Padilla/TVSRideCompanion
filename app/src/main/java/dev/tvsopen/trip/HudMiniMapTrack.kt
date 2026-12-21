package dev.tvsopen.trip

import dev.tvsopen.nav.maps.OsmTileKey
import dev.tvsopen.nav.maps.OsmTileStore
import dev.tvsopen.nav.maps.WebMercator
import dev.tvsopen.protocol.Presentation
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Visual base layer for a [Presentation.MINIMAP] HUD widget. */
enum class MiniMapStyle(val id: String, val label: String) {
    /** Pure vector route & radar rings; works 100% offline and supports vanished backgrounds. */
    VECTOR("vector", "Vector track"),

    /** OpenStreetMap street tiles beneath the GPS route and rider chevron. */
    STREET_TILES("street_tiles", "Street map"),
    ;

    companion object {
        fun fromIdOrName(raw: String?): MiniMapStyle {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: VECTOR
        }
    }
}

/** Viewport framing and rotation mode for a [Presentation.MINIMAP] HUD widget. */
enum class MiniMapCameraMode(val id: String, val label: String) {
    /** Centered on rider, rotated so the motorcycle's heading always points up. */
    FOLLOW_HEADING_UP("follow_heading", "Follow (Heading-Up)"),

    /** Centered on rider with North pointing up and the rider chevron rotating. */
    FOLLOW_NORTH_UP("follow_north", "Follow (North-Up)"),

    /** Auto-fits the entire recorded trip circuit inside the widget with North pointing up. */
    FULL_TRACK("full_track", "Full track"),
    ;

    val isFollow: Boolean get() = this != FULL_TRACK

    companion object {
        fun fromIdOrName(raw: String?): MiniMapCameraMode {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: FOLLOW_HEADING_UP
        }
    }
}

/** Zoom radius presets used when [MiniMapCameraMode.isFollow] is active. */
enum class MiniMapZoom(
    val id: String,
    val label: String,
    val halfSpanMeters: Float,
    val osmZoom: Int,
) {
    CLOSE("close", "Close", halfSpanMeters = 90f, osmZoom = 17),
    MEDIUM("medium", "Medium", halfSpanMeters = 180f, osmZoom = 16),
    WIDE("wide", "Wide", halfSpanMeters = 360f, osmZoom = 15),
    ;

    companion object {
        fun fromIdOrName(raw: String?): MiniMapZoom {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: MEDIUM
        }
    }
}

/** Trail coloring strategy for the traveled GPS path on a mini-map. */
enum class MiniMapTrailColor(val id: String, val label: String) {
    /** Smooth Green -> Amber -> Red gradient scaled to ground speed. */
    SPEED_HEATMAP("heatmap", "Speed heatmap"),

    /** Single solid color ([HudWidget.onColorArgb] or default primary accent). */
    SOLID("solid", "Solid color"),
    ;

    companion object {
        fun fromIdOrName(raw: String?): MiniMapTrailColor {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: SPEED_HEATMAP
        }
    }
}

/** Viewing angle for a [Presentation.MINIMAP] HUD widget when following the driver. */
enum class MiniMapPerspective(val id: String, val label: String) {
    /** Flat overhead view (`0°` tilt). */
    TOP_DOWN("top_down", "Top-down"),

    /** Inclined 3D chase perspective looking forward from behind the driver. */
    INCLINED_BEHIND("inclined_behind", "Inclined (Behind)"),
    ;

    companion object {
        fun fromIdOrName(raw: String?): MiniMapPerspective {
            val token = raw?.trim().orEmpty()
            return entries.firstOrNull {
                it.id.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
            } ?: TOP_DOWN
        }
    }
}

/** One projected node along a recorded trip's GPS polyline. */
data class GpsTrackNode(
    val tUs: Long,
    val latitude: Double,
    val longitude: Double,
    val eastM: Float,
    val northM: Float,
    val speedKmh: Float,
    /** Compass bearing in degrees (`0 = North`, `90 = East`, `[0, 360)`). */
    val headingDeg: Float,
)

/** Sub-frame interpolated rider pose along [TripGpsTrack] at a specific video/journal timestamp. */
data class GpsPose(
    val activeIndex: Int,
    val segmentFraction: Float,
    val latitude: Double,
    val longitude: Double,
    val eastM: Float,
    val northM: Float,
    val speedKmh: Float,
    val headingDeg: Float,
)

/** Axis-aligned local-meter and geographic bounds of a recorded GPS track. */
data class GpsTrackBounds(
    val minEastM: Float,
    val maxEastM: Float,
    val minNorthM: Float,
    val maxNorthM: Float,
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
    val maxSpeedKmh: Float,
) {
    val centerEastM: Float get() = (minEastM + maxEastM) * HALF_F
    val centerNorthM: Float get() = (minNorthM + maxNorthM) * HALF_F
    val centerLat: Double get() = (minLat + maxLat) * HALF_D
    val centerLon: Double get() = (minLon + maxLon) * HALF_D
    val spanEastM: Float get() = max(MIN_TRACK_SPAN_M, maxEastM - minEastM)
    val spanNorthM: Float get() = max(MIN_TRACK_SPAN_M, maxNorthM - minNorthM)

    companion object {
        private const val MIN_TRACK_SPAN_M = 30f
        private const val HALF_F = 0.5f
        private const val HALF_D = 0.5
    }
}

/**
 * Pre-indexed GPS polyline for 30/60 fps HUD mini-map rendering and OSM tile pre-warming.
 *
 * Projects WGS-84 coordinates into local tangent-plane meters relative to the first
 * recorded fix, stabilizes compass heading when stationary at traffic lights, and
 * interpolates rider position and heading smoothly between ~1 Hz GNSS samples.
 */
class TripGpsTrack private constructor(
    val nodes: List<GpsTrackNode>,
    val bounds: GpsTrackBounds?,
    val smoothedWaypoints: List<GpsTrackNode> = nodes,
    internal val nodeCumulativeMeters: FloatArray = computeCumulativeMeters(nodes),
) {
    val isEmpty: Boolean get() = nodes.isEmpty()
    val size: Int get() = nodes.size

    /** Exact cumulative path distance in meters along [nodes] at [pose]. */
    internal fun poseDistanceMeters(pose: GpsPose): Float {
        if (nodeCumulativeMeters.isEmpty()) return 0f
        val i = pose.activeIndex.coerceIn(0, nodeCumulativeMeters.lastIndex)
        val base = nodeCumulativeMeters[i]
        val nextIdx = i + 1
        return if (nextIdx < nodeCumulativeMeters.size && pose.segmentFraction > 0f) {
            base + (nodeCumulativeMeters[nextIdx] - base) * pose.segmentFraction.coerceIn(0f, 1f)
        } else {
            base
        }
    }

    /** Index in [smoothedWaypoints] of the first waypoint strictly ahead of [tUs] (`smoothedWaypoints.size` if none). */
    fun firstSmoothedWaypointAfter(tUs: Long): Int {
        var lo = 0
        var hi = smoothedWaypoints.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (smoothedWaypoints[mid].tUs <= tUs) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /** Interpolated rider pose at journal time [tUs], or `null` before the first fix or after a long tunnel outage. */
    fun poseAt(tUs: Long): GpsPose? {
        if (nodes.isEmpty() || tUs < nodes.first().tUs) return null
        val idx = lastIndexAtOrBefore(tUs)
        val a = nodes[idx]
        val elapsedUs = tUs - a.tUs
        val next = nodes.getOrNull(idx + 1)
        return when {
            elapsedUs > PhoneGpsSignals.GPS_MAX_HOLD_US -> null
            next == null || next.tUs <= a.tUs || next.tUs - a.tUs > PhoneGpsSignals.GPS_MAX_HOLD_US ->
                GpsPose(idx, 0f, a.latitude, a.longitude, a.eastM, a.northM, a.speedKmh, a.headingDeg)
            else -> interpolatePose(idx, a, next, tUs)
        }
    }

    /** Normalized `0..1` speed fraction for adaptive Green -> Amber -> Red trail coloring. */
    fun speedHeatFraction(speedKmh: Float): Float {
        val ceiling = max(MIN_HEATMAP_CEILING_KMH, bounds?.maxSpeedKmh ?: DEFAULT_HEATMAP_CEILING_KMH)
        return (speedKmh / ceiling).coerceIn(0f, 1f)
    }

    /** Choose an OSM slippy-map zoom (`12..17`) that fits the full track inside [targetPixelSpan]. */
    fun bestFullTrackOsmZoom(targetPixelSpan: Float): Int {
        val b = bounds ?: return MiniMapZoom.MEDIUM.osmZoom
        val safePixels = max(MIN_FIT_PIXELS, targetPixelSpan * FULL_TRACK_PAD_RATIO)
        var chosen = WebMercator.MIN_ZOOM
        for (z in MAX_FULL_TRACK_ZOOM downTo WebMercator.MIN_ZOOM) {
            val topLeft = WebMercator.project(b.maxLat, b.minLon, z)
            val bottomRight = WebMercator.project(b.minLat, b.maxLon, z)
            val spanPxX = (bottomRight.tileX - topLeft.tileX) * WebMercator.TILE_SIZE_PX
            val spanPxY = (bottomRight.tileY - topLeft.tileY) * WebMercator.TILE_SIZE_PX
            if (spanPxX <= safePixels && spanPxY <= safePixels) {
                chosen = z
                break
            }
        }
        return chosen
    }

    /** Enumerate unique OSM tiles needed to render [layout]'s street-map widgets across this trip. */
    fun collectRequiredOsmTiles(
        layout: HudLayout,
        referenceShortSidePx: Float = DEFAULT_PREFETCH_WIDGET_PX,
    ): Set<OsmTileKey> {
        val streetWidgets = layout.widgets.filter {
            it.presentation == Presentation.MINIMAP && it.miniMapStyle == MiniMapStyle.STREET_TILES
        }
        if (nodes.isEmpty() || streetWidgets.isEmpty()) return emptySet()
        val keys = LinkedHashSet<OsmTileKey>()
        for (widget in streetWidgets) {
            collectWidgetOsmTiles(widget, referenceShortSidePx, keys)
            if (keys.size >= OsmTileStore.MAX_EXPORT_PREFETCH_TILES) break
        }
        return keys
    }

    private fun collectWidgetOsmTiles(
        widget: HudWidget,
        referenceShortSidePx: Float,
        out: MutableSet<OsmTileKey>,
    ) {
        if (widget.miniMapCamera == MiniMapCameraMode.FULL_TRACK) {
            val b = bounds ?: return
            val zoom = bestFullTrackOsmZoom(referenceShortSidePx)
            addNeighborhoodTiles(b.centerLat, b.centerLon, zoom, radius = 2, out = out)
            return
        }
        val zoom = widget.miniMapZoom.osmZoom
        val tileRadius = if (widget.miniMapPerspective == MiniMapPerspective.INCLINED_BEHIND) {
            INCLINED_FOLLOW_TILE_RADIUS
        } else {
            FLAT_FOLLOW_TILE_RADIUS
        }
        for (node in nodes) {
            addNeighborhoodTiles(node.latitude, node.longitude, zoom, radius = tileRadius, out = out)
            if (out.size >= OsmTileStore.MAX_EXPORT_PREFETCH_TILES) break
        }
    }

    /** Compact quantized pose signature for Media3 `HudBitmapOverlay` frame-cache invalidation. */
    internal fun poseSignatureAt(tUs: Long): Long? {
        val pose = poseAt(tUs) ?: return null
        val eastDeciM = (pose.eastM * SIGNATURE_POS_SCALE).roundToLong() and SIGNATURE_COORD_MASK
        val northDeciM = (pose.northM * SIGNATURE_POS_SCALE).roundToLong() and SIGNATURE_COORD_MASK
        val hdgHalfDeg = (pose.headingDeg * SIGNATURE_HDG_SCALE).roundToLong() and SIGNATURE_HDG_MASK
        return (eastDeciM shl SIGNATURE_EAST_SHIFT) or (northDeciM shl SIGNATURE_NORTH_SHIFT) or hdgHalfDeg
    }

    private fun interpolatePose(idx: Int, a: GpsTrackNode, b: GpsTrackNode, tUs: Long): GpsPose {
        val frac = ((tUs - a.tUs).toDouble() / (b.tUs - a.tUs).toDouble()).toFloat().coerceIn(0f, 1f)
        return GpsPose(
            activeIndex = idx,
            segmentFraction = frac,
            latitude = a.latitude + (b.latitude - a.latitude) * frac.toDouble(),
            longitude = a.longitude + (b.longitude - a.longitude) * frac.toDouble(),
            eastM = a.eastM + (b.eastM - a.eastM) * frac,
            northM = a.northM + (b.northM - a.northM) * frac,
            speedKmh = a.speedKmh + (b.speedKmh - a.speedKmh) * frac,
            headingDeg = lerpAngleDeg(a.headingDeg, b.headingDeg, frac),
        )
    }

    private fun lastIndexAtOrBefore(tUs: Long): Int {
        var lo = 0
        var hi = nodes.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (nodes[mid].tUs <= tUs) lo = mid + 1 else hi = mid
        }
        return (lo - 1).coerceAtLeast(0)
    }

    companion object {
        internal const val EARTH_METERS_PER_DEG_LAT = 111_132.0
        private const val MIN_MOVING_SPEED_MPS = 0.8f
        private const val MIN_HEADING_MOVE_M = 1.2f
        private const val FULL_CIRCLE_DEG = 360f
        private const val HALF_CIRCLE_DEG = 180f
        private const val MIN_HEATMAP_CEILING_KMH = 30f
        private const val DEFAULT_HEATMAP_CEILING_KMH = 95f
        private const val MAX_FULL_TRACK_ZOOM = 17
        private const val MIN_FIT_PIXELS = 96f
        private const val FULL_TRACK_PAD_RATIO = 0.80f
        private const val DEFAULT_PREFETCH_WIDGET_PX = 360f
        private const val SIGNATURE_POS_SCALE = 10f
        private const val SIGNATURE_HDG_SCALE = 2f
        private const val SIGNATURE_COORD_MASK = 0xFFFFFL
        private const val SIGNATURE_HDG_MASK = 0x7FFL
        private const val SIGNATURE_NORTH_SHIFT = 12
        private const val SIGNATURE_EAST_SHIFT = 32
        private const val FLAT_FOLLOW_TILE_RADIUS = 1
        private const val INCLINED_FOLLOW_TILE_RADIUS = 2

        val EMPTY = TripGpsTrack(emptyList(), null, emptyList(), FloatArray(0))

        internal fun computeCumulativeMeters(nodes: List<GpsTrackNode>): FloatArray {
            if (nodes.isEmpty()) return FloatArray(0)
            val cum = FloatArray(nodes.size)
            var acc = 0f
            for (i in 1 until nodes.size) {
                val prev = nodes[i - 1]
                val cur = nodes[i]
                acc += hypot(cur.eastM - prev.eastM, cur.northM - prev.northM)
                cum[i] = acc
            }
            return cum
        }

        fun build(records: List<GpsRecord>): TripGpsTrack {
            val valid = records
                .filter { GpsSpeedResolver.hasValidCoordinates(it.latitude, it.longitude) }
                .sortedBy { it.tUs }
            if (valid.isEmpty()) return EMPTY

            val originLat = valid.first().latitude
            val originLon = valid.first().longitude
            val metersPerDegLon = EARTH_METERS_PER_DEG_LAT * cos(Math.toRadians(originLat))

            val coords = valid.map { rec ->
                val east = ((rec.longitude - originLon) * metersPerDegLon).toFloat()
                val north = ((rec.latitude - originLat) * EARTH_METERS_PER_DEG_LAT).toFloat()
                east to north
            }
            val headings = computeStabilizedHeadings(valid, coords)
            val builtNodes = ArrayList<GpsTrackNode>(valid.size)
            var minE = Float.POSITIVE_INFINITY
            var maxE = Float.NEGATIVE_INFINITY
            var minN = Float.POSITIVE_INFINITY
            var maxN = Float.NEGATIVE_INFINITY
            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLon = Double.POSITIVE_INFINITY
            var maxLon = Double.NEGATIVE_INFINITY
            var maxSpd = 0f

            for (i in valid.indices) {
                val rec = valid[i]
                val (e, n) = coords[i]
                val spdKmh = ((rec.speedMps ?: 0f) * GpsSpeedResolver.MPS_TO_KMH.toFloat()).coerceAtLeast(0f)
                builtNodes += GpsTrackNode(rec.tUs, rec.latitude, rec.longitude, e, n, spdKmh, headings[i])
                minE = min(minE, e)
                maxE = max(maxE, e)
                minN = min(minN, n)
                maxN = max(maxN, n)
                minLat = min(minLat, rec.latitude)
                maxLat = max(maxLat, rec.latitude)
                minLon = min(minLon, rec.longitude)
                maxLon = max(maxLon, rec.longitude)
                maxSpd = max(maxSpd, spdKmh)
            }
            val bounds = GpsTrackBounds(minE, maxE, minN, maxN, minLat, maxLat, minLon, maxLon, maxSpd)
            val smoothed = GpsPathSmoother.smooth(builtNodes, originLat, originLon, metersPerDegLon)
            return TripGpsTrack(builtNodes, bounds, smoothed)
        }

        private fun computeStabilizedHeadings(
            records: List<GpsRecord>,
            coords: List<Pair<Float, Float>>,
        ): FloatArray {
            val out = FloatArray(records.size)
            var lastHeading = initialCourseHeading(records, coords)
            for (i in records.indices) {
                val rec = records[i]
                val explicit = rec.bearingDeg?.takeIf {
                    it.isFinite() && (rec.speedMps ?: 0f) >= MIN_MOVING_SPEED_MPS
                }
                val displaced = displacementBearingAt(coords, i)
                val resolved = explicit ?: displaced ?: lastHeading
                val normalized = normalizeDeg(resolved)
                out[i] = normalized
                lastHeading = normalized
            }
            return out
        }

        private fun initialCourseHeading(records: List<GpsRecord>, coords: List<Pair<Float, Float>>): Float {
            val firstExplicit = records.firstNotNullOfOrNull { rec ->
                rec.bearingDeg?.takeIf { it.isFinite() && (rec.speedMps ?: 0f) >= MIN_MOVING_SPEED_MPS }
            }
            if (firstExplicit != null) return normalizeDeg(firstExplicit)
            val (e0, n0) = coords.first()
            val moved = coords.drop(1).firstOrNull { (e, n) -> hypot(e - e0, n - n0) >= MIN_HEADING_MOVE_M }
            return if (moved != null) bearingFromDelta(moved.first - e0, moved.second - n0) else 0f
        }

        private fun displacementBearingAt(coords: List<Pair<Float, Float>>, index: Int): Float? {
            val prev = coords[max(0, index - 1)]
            val next = coords[min(coords.lastIndex, index + 1)]
            val de = next.first - prev.first
            val dn = next.second - prev.second
            return if (hypot(de, dn) >= MIN_HEADING_MOVE_M) bearingFromDelta(de, dn) else null
        }

        private fun bearingFromDelta(dEast: Float, dNorth: Float): Float =
            normalizeDeg(Math.toDegrees(atan2(dEast.toDouble(), dNorth.toDouble())).toFloat())

        internal fun normalizeDeg(deg: Float): Float {
            val rem = deg % FULL_CIRCLE_DEG
            return if (rem < 0f) rem + FULL_CIRCLE_DEG else rem
        }

        internal fun lerpAngleDeg(fromDeg: Float, toDeg: Float, fraction: Float): Float {
            var delta = normalizeDeg(toDeg) - normalizeDeg(fromDeg)
            if (delta > HALF_CIRCLE_DEG) delta -= FULL_CIRCLE_DEG
            if (delta < -HALF_CIRCLE_DEG) delta += FULL_CIRCLE_DEG
            return normalizeDeg(fromDeg + delta * fraction.coerceIn(0f, 1f))
        }

        private fun addNeighborhoodTiles(
            lat: Double,
            lon: Double,
            zoom: Int,
            radius: Int,
            out: MutableSet<OsmTileKey>,
        ) {
            val n = 1 shl zoom.coerceIn(0, WebMercator.MAX_ZOOM)
            val pt = WebMercator.project(lat, lon, zoom)
            val cx = floor(pt.tileX).toInt()
            val cy = floor(pt.tileY).toInt()
            for (dy in -radius..radius) {
                val ty = cy + dy
                if (ty !in 0 until n) continue
                for (dx in -radius..radius) {
                    val tx = Math.floorMod(cx + dx, n)
                    out += OsmTileKey(zoom, tx, ty)
                    if (out.size >= OsmTileStore.MAX_EXPORT_PREFETCH_TILES) return
                }
            }
        }
    }
}

/**
 * Consolidates dense stationary/slow-speed 1 Hz GNSS crumb clusters and runs a
 * corner-aware two-pass Laplacian filter so the upcoming mini-map path renders
 * as a smooth continuous curve while keeping sharp street intersections intact.
 */
private object GpsPathSmoother {
    private const val MIN_SPLINE_WAYPOINTS = 3
    private const val MIN_WAYPOINT_SPACING_M = 4.0f
    private const val MIN_TERMINAL_SPACING_M = 1.5f
    private const val MIN_CHORD_LEN_M = 0.5f
    private const val SHARP_CORNER_COS = 0.35f
    private const val SMOOTH_WEIGHT_MIN = 0.08f
    private const val SMOOTH_WEIGHT_MAX = 0.42f
    private const val HALF_F = 0.5f
    private const val SMOOTH_PASSES = 2

    fun smooth(
        nodes: List<GpsTrackNode>,
        originLat: Double,
        originLon: Double,
        metersPerDegLon: Double,
    ): List<GpsTrackNode> {
        val consolidated = consolidate(nodes)
        if (consolidated.size < MIN_SPLINE_WAYPOINTS) return consolidated
        var current = consolidated
        repeat(SMOOTH_PASSES) {
            current = smoothOnce(current, originLat, originLon, metersPerDegLon)
        }
        return current
    }

    private fun consolidate(nodes: List<GpsTrackNode>): List<GpsTrackNode> {
        if (nodes.size < MIN_SPLINE_WAYPOINTS) return nodes
        val kept = ArrayList<GpsTrackNode>(nodes.size)
        kept += nodes.first()
        for (i in 1 until nodes.lastIndex) {
            val candidate = nodes[i]
            val prev = kept.last()
            if (hypot(candidate.eastM - prev.eastM, candidate.northM - prev.northM) >= MIN_WAYPOINT_SPACING_M) {
                kept += candidate
            }
        }
        val terminal = nodes.last()
        val lastKept = kept.last()
        if (kept.size >= 2 &&
            hypot(terminal.eastM - lastKept.eastM, terminal.northM - lastKept.northM) < MIN_TERMINAL_SPACING_M
        ) {
            kept[kept.lastIndex] = terminal
        } else {
            kept += terminal
        }
        return kept
    }

    private fun smoothOnce(
        input: List<GpsTrackNode>,
        originLat: Double,
        originLon: Double,
        metersPerDegLon: Double,
    ): List<GpsTrackNode> {
        val out = ArrayList<GpsTrackNode>(input.size)
        out += input.first()
        for (i in 1 until input.lastIndex) {
            val prev = input[i - 1]
            val cur = input[i]
            val next = input[i + 1]
            if (next.tUs - prev.tUs > PhoneGpsSignals.GPS_MAX_HOLD_US) {
                out += cur
            } else {
                val w = cornerSmoothWeight(prev, cur, next)
                val midEast = (prev.eastM + next.eastM) * HALF_F
                val midNorth = (prev.northM + next.northM) * HALF_F
                val smoothEast = cur.eastM + (midEast - cur.eastM) * w
                val smoothNorth = cur.northM + (midNorth - cur.northM) * w
                out += cur.copy(
                    latitude = originLat + smoothNorth.toDouble() / TripGpsTrack.EARTH_METERS_PER_DEG_LAT,
                    longitude = originLon + smoothEast.toDouble() / metersPerDegLon,
                    eastM = smoothEast,
                    northM = smoothNorth,
                )
            }
        }
        out += input.last()
        return out
    }

    private fun cornerSmoothWeight(prev: GpsTrackNode, cur: GpsTrackNode, next: GpsTrackNode): Float {
        val vx0 = cur.eastM - prev.eastM
        val vy0 = cur.northM - prev.northM
        val vx1 = next.eastM - cur.eastM
        val vy1 = next.northM - cur.northM
        val len0 = hypot(vx0, vy0)
        val len1 = hypot(vx1, vy1)
        return if (len0 < MIN_CHORD_LEN_M || len1 < MIN_CHORD_LEN_M) {
            SMOOTH_WEIGHT_MAX
        } else {
            val cosTurn = ((vx0 * vx1 + vy0 * vy1) / (len0 * len1)).coerceIn(-1f, 1f)
            val straightness = ((cosTurn - SHARP_CORNER_COS) / (1f - SHARP_CORNER_COS)).coerceIn(0f, 1f)
            SMOOTH_WEIGHT_MIN + (SMOOTH_WEIGHT_MAX - SMOOTH_WEIGHT_MIN) * straightness
        }
    }
}
