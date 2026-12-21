package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import dev.tvsopen.nav.maps.OsmTileKey
import dev.tvsopen.nav.maps.OsmTileStore
import dev.tvsopen.nav.maps.WebMercator
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 3D chase-camera projection and arc-length route windowing for [MiniMapPerspective.INCLINED_BEHIND].
 *
 * Places the rider anchor in the lower third of the viewport (`+0.24 * h`), tilts the ground
 * plane by [HudWidget.miniMapTiltDegrees] looking forward along [GpsPose.headingDeg], applies
 * an exact 3×3 planar projective homography to OSM street tiles and optional radar rings, and
 * slices the route polyline to `[behindMeters, aheadMeters]` around the driver when
 * [HudWidget.miniMapWindowEnabled] is active.
 */
@Suppress("TooManyFunctions") // cohesive 3D chase homography, arc-length slicing, and canvas drawing
internal class HudMiniMapPerspective {
    private val groundMatrix = Matrix()
    private val aheadPath = Path()
    private val traveledPath = Path()
    private val chevronPath = Path()
    private val tileDestRect = RectF()
    private val groundClipRect = RectF()
    private val horizonFadeRect = RectF()

    private val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val casingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val markerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val markerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }

    @Suppress("LongParameterList") // vector 3D chase render entry
    fun drawInclinedVector(
        canvas: Canvas,
        w: Float,
        h: Float,
        track: TripGpsTrack,
        pose: GpsPose,
        aheadStartIdx: Int,
        widget: HudWidget,
        highlights: List<MapHighlightPoint> = emptyList(),
        safeVerticalBounds: Pair<Float, Float> = DEFAULT_SAFE_VERTICAL_BOUNDS,
    ) {
        val shortSide = min(w, h)
        val usableShort = shortSide * CONTENT_INSET_RATIO
        val pxPerMeter = (usableShort / (widget.miniMapZoom.halfSpanMeters * SPAN_DOUBLER)) * CHASE_SCALE_BOOST
        val frame = ChaseProjector(w, h, widget.miniMapTiltDegrees, safeVerticalBounds)
        frame.populateGroundHomography(groundMatrix)

        if (widget.miniMapShowRings && widget.backgroundOpacity > RING_VISIBILITY_FLOOR) {
            drawTiltedRadarRings(canvas, w, h, shortSide, widget.backgroundOpacity, frame)
        }
        val hdgRad = Math.toRadians(pose.headingDeg.toDouble())
        val sinH = sin(hdgRad).toFloat()
        val cosH = cos(hdgRad).toFloat()
        val toRiderPoint: (Float, Float) -> RiderLocalPoint = { eastM, northM ->
            val dE = eastM - pose.eastM
            val dN = northM - pose.northM
            val rightPx = (dE * cosH - dN * sinH) * pxPerMeter
            val forwardPx = (dE * sinH + dN * cosH) * pxPerMeter
            RiderLocalPoint(rightPx, forwardPx)
        }

        drawInclinedRoute(
            canvas = canvas,
            shortSide = shortSide,
            track = track,
            pose = pose,
            aheadStartIdx = aheadStartIdx,
            widget = widget,
            frame = frame,
            toRiderPoint = toRiderPoint,
        )
        drawInclinedHighlights(canvas, w, h, shortSide, pose, widget, highlights, frame, toRiderPoint)
        drawInclinedRiderChevron(canvas, shortSide, frame)
    }

    @Suppress("LongParameterList") // street-tile 3D chase render entry
    fun drawInclinedStreetTiles(
        canvas: Canvas,
        w: Float,
        h: Float,
        track: TripGpsTrack,
        pose: GpsPose,
        aheadStartIdx: Int,
        widget: HudWidget,
        tileStore: OsmTileStore?,
        darkTileFilter: ColorMatrixColorFilter,
        onTileLoaded: (() -> Unit)?,
        highlights: List<MapHighlightPoint> = emptyList(),
        safeVerticalBounds: Pair<Float, Float> = DEFAULT_SAFE_VERTICAL_BOUNDS,
    ) {
        val shortSide = min(w, h)
        val viewScale = max(MIN_VIEW_SCALE, shortSide / REFERENCE_MINIMAP_PX) * CHASE_SCALE_BOOST
        val zoom = widget.miniMapZoom.osmZoom
        val tileScaledPx = WebMercator.TILE_SIZE_PX * viewScale
        val centerMerc = WebMercator.project(pose.latitude, pose.longitude, zoom)
        val frame = ChaseProjector(w, h, widget.miniMapTiltDegrees, safeVerticalBounds)
        frame.populateGroundHomography(groundMatrix)

        if (widget.backgroundOpacity > 0f) {
            drawWarpedOsmTiles(
                canvas = canvas,
                w = w,
                h = h,
                zoom = zoom,
                centerTileX = centerMerc.tileX,
                centerTileY = centerMerc.tileY,
                tileScaledPx = tileScaledPx,
                poseHeadingDeg = pose.headingDeg,
                widget = widget,
                frame = frame,
                tileStore = tileStore,
                darkTileFilter = darkTileFilter,
                onTileLoaded = onTileLoaded,
            )
        }

        val hdgRad = Math.toRadians(pose.headingDeg.toDouble())
        val sinH = sin(hdgRad).toFloat()
        val cosH = cos(hdgRad).toFloat()
        val originLat = track.nodes.first().latitude
        val originLon = track.nodes.first().longitude
        val metersPerDegLon = TripGpsTrack.EARTH_METERS_PER_DEG_LAT * cos(Math.toRadians(originLat))
        val toRiderPoint: (Float, Float) -> RiderLocalPoint = { eastM, northM ->
            val lat = originLat + northM.toDouble() / TripGpsTrack.EARTH_METERS_PER_DEG_LAT
            val lon = originLon + eastM.toDouble() / metersPerDegLon
            val pt = WebMercator.project(lat, lon, zoom)
            val dx = ((pt.tileX - centerMerc.tileX) * tileScaledPx).toFloat()
            val dy = ((pt.tileY - centerMerc.tileY) * tileScaledPx).toFloat()
            val dNorthPx = -dy
            val rightPx = dx * cosH - dNorthPx * sinH
            val forwardPx = dx * sinH + dNorthPx * cosH
            RiderLocalPoint(rightPx, forwardPx)
        }

        drawInclinedRoute(
            canvas = canvas,
            shortSide = shortSide,
            track = track,
            pose = pose,
            aheadStartIdx = aheadStartIdx,
            widget = widget,
            frame = frame,
            toRiderPoint = toRiderPoint,
        )
        drawInclinedHighlights(canvas, w, h, shortSide, pose, widget, highlights, frame, toRiderPoint)
        drawInclinedRiderChevron(canvas, shortSide, frame)
    }

    @Suppress("LongParameterList") // projects visible map highlight badges into 3D chase screen space
    private fun drawInclinedHighlights(
        canvas: Canvas,
        w: Float,
        h: Float,
        shortSide: Float,
        pose: GpsPose,
        widget: HudWidget,
        highlights: List<MapHighlightPoint>,
        frame: ChaseProjector,
        toRiderPoint: (Float, Float) -> RiderLocalPoint,
    ) {
        if (widget.miniMapHighlights.isEmpty() || highlights.isEmpty()) return
        val hdgRad = Math.toRadians(pose.headingDeg.toDouble())
        val sinH = sin(hdgRad).toFloat()
        val cosH = cos(hdgRad).toFloat()
        HudMiniMapHighlights.draw(
            canvas = canvas,
            w = w,
            h = h,
            shortSide = shortSide,
            highlights = highlights,
            enabledKinds = widget.miniMapHighlights,
            projectScreen = { hp ->
                val dE = hp.eastM - pose.eastM
                val dN = hp.northM - pose.northM
                val fwdM = dE * sinH + dN * cosH
                val distM = hypot(dE, dN)
                val withinWindow = !widget.miniMapWindowEnabled || (
                    (fwdM >= 0f && distM <= widget.miniMapAheadMeters) ||
                        (fwdM < 0f && distM <= widget.miniMapBehindMeters)
                    )
                val rp = toRiderPoint(hp.eastM, hp.northM)
                if (!withinWindow || rp.forwardPx < frame.minForwardPx) {
                    null
                } else {
                    val sy = frame.projectY(rp.forwardPx)
                    if (sy <= frame.horizonY + HORIZON_GUARD_PX) {
                        null
                    } else {
                        frame.projectX(rp.rightPx, rp.forwardPx) to sy
                    }
                }
            },
        )
    }

    @Suppress("LongParameterList") // clips above horizon and warps concentric radar rings onto ground plane
    private fun drawTiltedRadarRings(
        canvas: Canvas,
        w: Float,
        h: Float,
        shortSide: Float,
        opacity: Float,
        frame: ChaseProjector,
    ) {
        val topClip = max(-h * HALF, frame.horizonY + HORIZON_GUARD_PX)
        if (topClip >= h * HALF) return
        val save = canvas.save()
        groundClipRect.set(-w * HALF, topClip, w * HALF, h * HALF)
        canvas.clipRect(groundClipRect)
        canvas.concat(groundMatrix)
        ringPaint.strokeWidth = max(1f, shortSide * RADAR_STROKE_RATIO)
        ringPaint.color = HudCanvasRenderer.scaleColorAlpha(COLOR_RADAR_RING, opacity)
        canvas.drawCircle(0f, 0f, shortSide * RADAR_INNER_RADIUS_RATIO, ringPaint)
        canvas.drawCircle(0f, 0f, shortSide * RADAR_OUTER_RADIUS_RATIO, ringPaint)
        canvas.restoreToCount(save)
    }

    @Suppress("LongParameterList") // warps bounded 256px slippy tile neighborhood through planar 3D homography
    private fun drawWarpedOsmTiles(
        canvas: Canvas,
        w: Float,
        h: Float,
        zoom: Int,
        centerTileX: Double,
        centerTileY: Double,
        tileScaledPx: Float,
        poseHeadingDeg: Float,
        widget: HudWidget,
        frame: ChaseProjector,
        tileStore: OsmTileStore?,
        darkTileFilter: ColorMatrixColorFilter,
        onTileLoaded: (() -> Unit)?,
    ) {
        val farForwardPx = tileScaledPx * MAX_TILE_FORWARD_SPAN
        val farGroundY = frame.projectY(farForwardPx)
        val topClip = max(-h * HALF, max(frame.horizonY + HORIZON_GUARD_PX, farGroundY))
        if (topClip >= h * HALF) return

        val save = canvas.save()
        groundClipRect.set(-w * HALF, topClip, w * HALF, h * HALF)
        canvas.clipRect(groundClipRect)
        canvas.concat(groundMatrix)
        if (poseHeadingDeg != 0f) {
            canvas.rotate(-poseHeadingDeg)
        }

        val minTx = floor(centerTileX - MAX_TILE_FORWARD_SPAN).toInt()
        val maxTx = ceil(centerTileX + MAX_TILE_FORWARD_SPAN).toInt()
        val minTy = floor(centerTileY - MAX_TILE_FORWARD_SPAN).toInt()
        val maxTy = ceil(centerTileY + MAX_TILE_FORWARD_SPAN).toInt()
        val worldTiles = 1 shl zoom

        tilePaint.alpha = (FULL_ALPHA * widget.backgroundOpacity.coerceIn(0f, 1f)).roundToInt()
        tilePaint.colorFilter = if (widget.miniMapDarkTiles) darkTileFilter else null
        ringPaint.strokeWidth = max(1f, tileScaledPx * FALLBACK_GRID_STROKE_RATIO)
        ringPaint.color = HudCanvasRenderer.scaleColorAlpha(COLOR_FALLBACK_GRID, widget.backgroundOpacity)

        for (ty in minTy..maxTy) {
            if (ty !in 0 until worldTiles) continue
            val topPx = ((ty - centerTileY) * tileScaledPx).toFloat()
            for (tx in minTx..maxTx) {
                val leftPx = ((tx - centerTileX) * tileScaledPx).toFloat()
                tileDestRect.set(leftPx, topPx, leftPx + tileScaledPx, topPx + tileScaledPx)
                val wrappedX = Math.floorMod(tx, worldTiles)
                val bmp = tileStore?.getOrRequestAsync(OsmTileKey(zoom, wrappedX, ty), onTileLoaded)
                if (bmp != null) {
                    canvas.drawBitmap(bmp, null, tileDestRect, tilePaint)
                } else {
                    canvas.drawRect(tileDestRect, ringPaint)
                }
            }
        }
        canvas.restoreToCount(save)
        drawHorizonMist(canvas, w, h, topClip, widget)
    }

    private fun drawHorizonMist(
        canvas: Canvas,
        w: Float,
        h: Float,
        topClip: Float,
        widget: HudWidget,
    ) {
        val fadeBand = min(h * HORIZON_FADE_BAND_RATIO, h * HALF - topClip)
        if (fadeBand <= MIN_FADE_BAND_PX) return
        val baseColor = if (widget.miniMapDarkTiles) {
            HudMiniMapRenderer.COLOR_DARK_TILE_BASE
        } else {
            HudMiniMapRenderer.COLOR_LIGHT_TILE_BASE
        }
        val solid = HudCanvasRenderer.scaleColorAlpha(baseColor, widget.backgroundOpacity.coerceIn(0f, 1f))
        val clear = solid and RGB_MASK
        horizonFadeRect.set(-w * HALF, topClip - 1f, w * HALF, topClip + fadeBand)
        horizonPaint.shader = LinearGradient(
            0f,
            horizonFadeRect.top,
            0f,
            horizonFadeRect.bottom,
            solid,
            clear,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(horizonFadeRect, horizonPaint)
        horizonPaint.shader = null
    }

    @Suppress("LongParameterList") // draws windowed or full upcoming + traveled route in 3D chase space
    private fun drawInclinedRoute(
        canvas: Canvas,
        shortSide: Float,
        track: TripGpsTrack,
        pose: GpsPose,
        aheadStartIdx: Int,
        widget: HudWidget,
        frame: ChaseProjector,
        toRiderPoint: (eastM: Float, northM: Float) -> RiderLocalPoint,
    ) {
        val trailWidth = max(MIN_TRAIL_STROKE_PX, shortSide * TRAIL_STROKE_RATIO)
        val casingWidth = trailWidth * CASING_WIDTH_MULTIPLIER

        if (widget.miniMapShowAhead) {
            val maxAhead = if (widget.miniMapWindowEnabled) widget.miniMapAheadMeters else Float.POSITIVE_INFINITY
            val aheadPts = sliceAheadMeters(track.smoothedWaypoints, aheadStartIdx, pose, maxAhead)
            drawProjectedSmoothAhead(canvas, aheadPts, trailWidth, casingWidth, frame, toRiderPoint)
        }
        val maxBehind = if (widget.miniMapWindowEnabled) widget.miniMapBehindMeters else Float.POSITIVE_INFINITY
        val behindSegs = sliceBehindSegments(track, pose, maxBehind)
        drawProjectedBehindSegments(canvas, track, behindSegs, widget, trailWidth, casingWidth, frame, toRiderPoint)
    }

    @Suppress("LongParameterList") // smooth quadratic curve for upcoming 3D road ribbon
    private fun drawProjectedSmoothAhead(
        canvas: Canvas,
        points: List<TrackSamplePoint>,
        trailWidth: Float,
        casingWidth: Float,
        frame: ChaseProjector,
        toRiderPoint: (Float, Float) -> RiderLocalPoint,
    ) {
        if (points.size < 2) return
        val screenPts = projectClippedChain(points, frame, toRiderPoint)
        if (screenPts.size < 2) return

        aheadPath.reset()
        val first = screenPts.first()
        aheadPath.moveTo(first.first, first.second)
        if (screenPts.size == 2) {
            val last = screenPts.last()
            aheadPath.lineTo(last.first, last.second)
        } else {
            var prev = screenPts[1]
            aheadPath.lineTo((first.first + prev.first) * HALF, (first.second + prev.second) * HALF)
            for (i in 2 until screenPts.size) {
                val cur = screenPts[i]
                aheadPath.quadTo(
                    prev.first,
                    prev.second,
                    (prev.first + cur.first) * HALF,
                    (prev.second + cur.second) * HALF,
                )
                prev = cur
            }
            aheadPath.lineTo(prev.first, prev.second)
        }

        casingPaint.strokeWidth = casingWidth * AHEAD_STROKE_SCALE
        casingPaint.color = COLOR_AHEAD_CASING
        canvas.drawPath(aheadPath, casingPaint)

        trailPaint.strokeWidth = trailWidth * AHEAD_STROKE_SCALE
        trailPaint.color = COLOR_AHEAD_CORE
        canvas.drawPath(aheadPath, trailPaint)
    }

    @Suppress("LongParameterList") // draws cased behind-driver segments with near-plane clipping & speed heatmap
    private fun drawProjectedBehindSegments(
        canvas: Canvas,
        track: TripGpsTrack,
        segments: List<BehindSegment>,
        widget: HudWidget,
        trailWidth: Float,
        casingWidth: Float,
        frame: ChaseProjector,
        toRiderPoint: (Float, Float) -> RiderLocalPoint,
    ) {
        if (segments.isEmpty()) return
        val projectedSegs = ArrayList<ProjectedSegment>(segments.size)
        for (seg in segments) {
            val p0 = toRiderPoint(seg.startEastM, seg.startNorthM)
            val p1 = toRiderPoint(seg.endEastM, seg.endNorthM)
            val clipped = frame.clipAndProjectSegment(p0, p1)
            if (clipped != null) {
                projectedSegs += ProjectedSegment(clipped.x0, clipped.y0, clipped.x1, clipped.y1, seg.speedKmh)
            }
        }
        if (projectedSegs.isEmpty()) return

        traveledPath.reset()
        val first = projectedSegs.first()
        traveledPath.moveTo(first.x0, first.y0)
        for (seg in projectedSegs) {
            traveledPath.lineTo(seg.x1, seg.y1)
        }

        casingPaint.strokeWidth = casingWidth
        casingPaint.color = COLOR_TRAIL_CASING
        canvas.drawPath(traveledPath, casingPaint)

        trailPaint.strokeWidth = trailWidth
        val solidColor = widget.onColorArgb ?: HudCanvasRenderer.COLOR_PRIMARY_ACCENT
        if (widget.miniMapTrailColor == MiniMapTrailColor.SOLID) {
            trailPaint.color = solidColor
            canvas.drawPath(traveledPath, trailPaint)
        } else {
            for (seg in projectedSegs) {
                trailPaint.color = HudMiniMapRenderer.resolveSegmentColor(
                    track = track,
                    mode = widget.miniMapTrailColor,
                    speedKmh = seg.speedKmh,
                    solidArgb = solidColor,
                )
                canvas.drawLine(seg.x0, seg.y0, seg.x1, seg.y1, trailPaint)
            }
        }
    }

    private fun drawInclinedRiderChevron(canvas: Canvas, shortSide: Float, frame: ChaseProjector) {
        val r = max(MIN_MARKER_RADIUS_PX, shortSide * MARKER_RADIUS_RATIO)
        val pitchSquash = frame.cosTilt.coerceIn(MIN_CHEVRON_SQUASH, 1f)
        val save = canvas.save()
        canvas.translate(0f, frame.anchorY)
        canvas.scale(1f, pitchSquash)

        markerFillPaint.color = COLOR_MARKER_HALO
        canvas.drawCircle(0f, 0f, r * MARKER_HALO_RATIO, markerFillPaint)

        chevronPath.reset()
        chevronPath.moveTo(0f, -r * CHEVRON_NOSE_STRETCH)
        chevronPath.lineTo(r * MARKER_WING_X_RATIO, r * MARKER_WING_Y_RATIO)
        chevronPath.lineTo(0f, r * MARKER_NOTCH_Y_RATIO)
        chevronPath.lineTo(-r * MARKER_WING_X_RATIO, r * MARKER_WING_Y_RATIO)
        chevronPath.close()

        markerFillPaint.color = HudCanvasRenderer.COLOR_VALUE
        canvas.drawPath(chevronPath, markerFillPaint)
        markerStrokePaint.strokeWidth = max(MIN_MARKER_STROKE_PX, r * MARKER_OUTLINE_RATIO)
        markerStrokePaint.color = COLOR_MARKER_OUTLINE
        canvas.drawPath(chevronPath, markerStrokePaint)
        canvas.restoreToCount(save)
    }

    private fun projectClippedChain(
        points: List<TrackSamplePoint>,
        frame: ChaseProjector,
        toRiderPoint: (Float, Float) -> RiderLocalPoint,
    ): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>(points.size)
        for (i in 0 until points.lastIndex) {
            val a = toRiderPoint(points[i].eastM, points[i].northM)
            val b = toRiderPoint(points[i + 1].eastM, points[i + 1].northM)
            val seg = frame.clipAndProjectSegment(a, b) ?: continue
            if (out.isEmpty()) {
                out += seg.x0 to seg.y0
            }
            out += seg.x1 to seg.y1
        }
        return out
    }

    companion object {
        private const val HALF = 0.5f
        private const val SPAN_DOUBLER = 2f
        private const val CONTENT_INSET_RATIO = 0.80f
        private const val CHASE_SCALE_BOOST = 1.28f
        private const val ANCHOR_Y_RATIO = 0.24f
        private const val SAFE_ANCHOR_RATIO = 0.72f
        private const val MIN_SAFE_SPAN_RATIO = 0.16f
        private const val MIN_RIDER_CLEARANCE_PX = 18f
        private const val RIDER_CLEARANCE_RATIO = 0.15f
        private const val MIN_FOCAL_WIDTH_RATIO = 0.55f
        private const val FOCAL_HEIGHT_RATIO = 0.92f
        internal val DEFAULT_SAFE_VERTICAL_BOUNDS: Pair<Float, Float> = 0f to 1f
        private const val NEAR_PLANE_FOCAL_RATIO = 0.72f
        private const val HORIZON_GUARD_PX = 2f
        private const val MIN_FADE_BAND_PX = 2f
        private const val HORIZON_FADE_BAND_RATIO = 0.14f
        private const val MAX_TILE_FORWARD_SPAN = 2.6f
        private const val REFERENCE_MINIMAP_PX = 260f
        private const val MIN_VIEW_SCALE = 0.25f
        private const val FULL_ALPHA = 255
        private const val RGB_MASK = 0x00FFFFFF

        private const val RING_VISIBILITY_FLOOR = 0.08f
        private const val RADAR_STROKE_RATIO = 0.008f
        private const val RADAR_INNER_RADIUS_RATIO = 0.23f
        private const val RADAR_OUTER_RADIUS_RATIO = 0.40f
        private const val FALLBACK_GRID_STROKE_RATIO = 0.006f

        private const val MIN_TRAIL_STROKE_PX = 2.4f
        private const val TRAIL_STROKE_RATIO = 0.032f
        private const val CASING_WIDTH_MULTIPLIER = 1.65f
        private const val AHEAD_STROKE_SCALE = 0.82f
        private const val MIN_SEGMENT_M = 0.05f

        private const val MIN_MARKER_RADIUS_PX = 5.5f
        private const val MIN_MARKER_STROKE_PX = 1.5f
        private const val MARKER_RADIUS_RATIO = 0.068f
        private const val MARKER_HALO_RATIO = 1.60f
        private const val MARKER_WING_X_RATIO = 0.86f
        private const val MARKER_WING_Y_RATIO = 0.85f
        private const val MARKER_NOTCH_Y_RATIO = 0.36f
        private const val MARKER_OUTLINE_RATIO = 0.22f
        private const val MIN_CHEVRON_SQUASH = 0.52f
        private const val CHEVRON_NOSE_STRETCH = 1.18f

        private const val COLOR_RADAR_RING = 0x26DEE1E6
        private const val COLOR_FALLBACK_GRID = 0x1FDEE1E6
        private const val COLOR_AHEAD_CASING = 0x990B0E14.toInt()
        private const val COLOR_AHEAD_CORE = 0x78DEE1E6
        private const val COLOR_TRAIL_CASING = 0xCC0B0E14.toInt()
        private const val COLOR_MARKER_HALO = 0x554D88FF
        private const val COLOR_MARKER_OUTLINE = 0xFF16181C.toInt()

        internal data class RiderLocalPoint(val rightPx: Float, val forwardPx: Float)

        internal data class TrackSamplePoint(val eastM: Float, val northM: Float)

        internal data class BehindSegment(
            val startEastM: Float,
            val startNorthM: Float,
            val endEastM: Float,
            val endNorthM: Float,
            val speedKmh: Float,
        )

        private data class ProjectedSegment(
            val x0: Float,
            val y0: Float,
            val x1: Float,
            val y1: Float,
            val speedKmh: Float,
        )

        internal data class ClippedScreenSegment(
            val x0: Float,
            val y0: Float,
            val x1: Float,
            val y1: Float,
        )

        /** Exact planar pinhole projector from flat rider `(rightPx, forwardPx)` to tilted screen `(x, y)`. */
        internal class ChaseProjector(
            w: Float,
            h: Float,
            tiltDegrees: Float,
            safeVerticalBounds: Pair<Float, Float> = DEFAULT_SAFE_VERTICAL_BOUNDS,
        ) {
            private val clampedTilt = tiltDegrees.coerceIn(
                HudWidget.MIN_MINIMAP_TILT_DEG,
                HudWidget.MAX_MINIMAP_TILT_DEG,
            )
            private val tiltRad = Math.toRadians(clampedTilt.toDouble())
            val sinTilt: Float = sin(tiltRad).toFloat()
            val cosTilt: Float = cos(tiltRad).toFloat()
            val anchorY: Float
            val focalPx: Float

            init {
                val topFrac = safeVerticalBounds.first.coerceIn(0f, 1f)
                val botFrac = safeVerticalBounds.second.coerceIn(0f, 1f)
                if (topFrac <= 0f && botFrac >= 1f) {
                    anchorY = h * ANCHOR_Y_RATIO
                    focalPx = max(w, h) * FOCAL_HEIGHT_RATIO
                } else {
                    val safeTopY = (topFrac - HALF) * h
                    val safeBotY = (botFrac - HALF) * h
                    val safeSpan = max(h * MIN_SAFE_SPAN_RATIO, safeBotY - safeTopY)
                    val clearance = max(MIN_RIDER_CLEARANCE_PX, min(w, safeSpan) * RIDER_CLEARANCE_RATIO)
                    val minAnchor = safeTopY + clearance
                    val maxAnchor = max(minAnchor, safeBotY - clearance)
                    anchorY = (safeTopY + safeSpan * SAFE_ANCHOR_RATIO).coerceIn(minAnchor, maxAnchor)
                    focalPx = max(w * MIN_FOCAL_WIDTH_RATIO, safeSpan * FOCAL_HEIGHT_RATIO)
                }
            }

            val horizonY: Float = anchorY - focalPx * (cosTilt / sinTilt)
            val minForwardPx: Float = -NEAR_PLANE_FOCAL_RATIO * (focalPx / sinTilt)

            fun projectX(rightPx: Float, forwardPx: Float): Float {
                val s = focalPx / (focalPx + forwardPx * sinTilt)
                return rightPx * s
            }

            fun projectY(forwardPx: Float): Float {
                val s = focalPx / (focalPx + forwardPx * sinTilt)
                return anchorY - (forwardPx * cosTilt) * s
            }

            /**
             * Exact 3×3 planar projective homography mapping 2D heading-up pixel space
             * `(u = rightPx, v = -forwardPx)` directly onto 3D chase screen coordinates.
             */
            fun populateGroundHomography(outMatrix: Matrix) {
                val k = sinTilt / focalPx
                outMatrix.setValues(
                    floatArrayOf(
                        1f, 0f, 0f,
                        0f, cosTilt - anchorY * k, anchorY,
                        0f, -k, 1f,
                    ),
                )
            }

            fun clipAndProjectSegment(a: RiderLocalPoint, b: RiderLocalPoint): ClippedScreenSegment? {
                if (a.forwardPx < minForwardPx && b.forwardPx < minForwardPx) return null
                val c0 = if (a.forwardPx < minForwardPx) intersectNearPlane(a, b) else a
                val c1 = if (b.forwardPx < minForwardPx) intersectNearPlane(b, a) else b
                return ClippedScreenSegment(
                    x0 = projectX(c0.rightPx, c0.forwardPx),
                    y0 = projectY(c0.forwardPx),
                    x1 = projectX(c1.rightPx, c1.forwardPx),
                    y1 = projectY(c1.forwardPx),
                )
            }

            private fun intersectNearPlane(behind: RiderLocalPoint, ahead: RiderLocalPoint): RiderLocalPoint {
                val denom = ahead.forwardPx - behind.forwardPx
                val t = if (denom > 0f) ((minForwardPx - behind.forwardPx) / denom).coerceIn(0f, 1f) else 0f
                return RiderLocalPoint(
                    rightPx = behind.rightPx + (ahead.rightPx - behind.rightPx) * t,
                    forwardPx = minForwardPx,
                )
            }
        }

        /** Slice upcoming smoothed waypoints starting at [pose] up to [maxAheadMeters] along the path. */
        internal fun sliceAheadMeters(
            waypoints: List<GpsTrackNode>,
            aheadStartIdx: Int,
            pose: GpsPose,
            maxAheadMeters: Float,
        ): List<TrackSamplePoint> {
            if (maxAheadMeters <= 0f || waypoints.isEmpty() || aheadStartIdx >= waypoints.size) {
                return emptyList()
            }
            val out = ArrayList<TrackSamplePoint>()
            var curE = pose.eastM
            var curN = pose.northM
            out += TrackSamplePoint(curE, curN)
            var accM = 0f
            for (i in aheadStartIdx until waypoints.size) {
                val wp = waypoints[i]
                val segLen = hypot(wp.eastM - curE, wp.northM - curN)
                if (segLen >= MIN_SEGMENT_M) {
                    if (accM + segLen >= maxAheadMeters) {
                        val frac = ((maxAheadMeters - accM) / segLen).coerceIn(0f, 1f)
                        out += TrackSamplePoint(
                            eastM = curE + (wp.eastM - curE) * frac,
                            northM = curN + (wp.northM - curN) * frac,
                        )
                        break
                    }
                    accM += segLen
                    curE = wp.eastM
                    curN = wp.northM
                    out += TrackSamplePoint(curE, curN)
                }
            }
            return out
        }

        /** Slice traveled route behind [pose] to the last [maxBehindMeters] with smooth tail interpolation. */
        internal fun sliceBehindSegments(
            track: TripGpsTrack,
            pose: GpsPose,
            maxBehindMeters: Float,
        ): List<BehindSegment> {
            val nodes = track.nodes
            val hasTraveled = pose.activeIndex > 0 || pose.segmentFraction > 0f
            if (maxBehindMeters <= 0f || nodes.isEmpty() || !hasTraveled) return emptyList()

            val cum = track.nodeCumulativeMeters
            val poseDistM = track.poseDistanceMeters(pose)
            val startDistM = max(0f, poseDistM - maxBehindMeters)
            val out = ArrayList<BehindSegment>()

            for (i in 0 until pose.activeIndex) {
                val d0 = cum[i]
                val d1 = cum[i + 1]
                if (d1 <= startDistM) continue
                val n0 = nodes[i]
                val n1 = nodes[i + 1]
                val sFrac = if (d0 < startDistM && d1 > d0) ((startDistM - d0) / (d1 - d0)).coerceIn(0f, 1f) else 0f
                out += BehindSegment(
                    startEastM = n0.eastM + (n1.eastM - n0.eastM) * sFrac,
                    startNorthM = n0.northM + (n1.northM - n0.northM) * sFrac,
                    endEastM = n1.eastM,
                    endNorthM = n1.northM,
                    speedKmh = n1.speedKmh,
                )
            }
            if (pose.segmentFraction > 0f) {
                val anchor = nodes[pose.activeIndex]
                val dAnchor = cum[pose.activeIndex]
                if (poseDistM > startDistM) {
                    val sFrac = if (dAnchor < startDistM && poseDistM > dAnchor) {
                        ((startDistM - dAnchor) / (poseDistM - dAnchor)).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    out += BehindSegment(
                        startEastM = anchor.eastM + (pose.eastM - anchor.eastM) * sFrac,
                        startNorthM = anchor.northM + (pose.northM - anchor.northM) * sFrac,
                        endEastM = pose.eastM,
                        endNorthM = pose.northM,
                        speedKmh = pose.speedKmh,
                    )
                }
            }
            return out
        }
    }
}
