package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import dev.tvsopen.nav.maps.OsmTileKey
import dev.tvsopen.nav.maps.OsmTileStore
import dev.tvsopen.nav.maps.WebMercator
import dev.tvsopen.nav.maps.WebMercatorPoint
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared Android [Canvas] renderer for [dev.tvsopen.protocol.Presentation.MINIMAP] HUD widgets.
 *
 * Supports both offline vector track/radar rendering ([MiniMapStyle.VECTOR]) and
 * OpenStreetMap raster street tiles ([MiniMapStyle.STREET_TILES]), across
 * [MiniMapCameraMode.FOLLOW_HEADING_UP], [MiniMapCameraMode.FOLLOW_NORTH_UP], and
 * [MiniMapCameraMode.FULL_TRACK], with speed-heatmap or solid trails, optional
 * upcoming-path preview, rotating North compass badge, and vanished-background support.
 */
@Suppress("TooManyFunctions") // cohesive vector + raster mini-map canvas rendering pipeline
internal class HudMiniMapRenderer(
    var tileStore: OsmTileStore? = null,
    var onTileLoaded: (() -> Unit)? = null,
) {
    private val clipPath = Path()
    private val chevronPath = Path()
    private val aheadPath = Path()
    private val traveledPath = Path()
    private val tileDestRect = RectF()
    private val cardBounds = RectF()

    private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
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
    private val markerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val markerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val darkTileFilter = ColorMatrixColorFilter(
        ColorMatrix(
            floatArrayOf(
                -0.25f, -0.35f, -0.15f, 0f, 195f,
                -0.30f, -0.20f, -0.25f, 0f, 200f,
                -0.35f, -0.25f, -0.12f, 0f, 212f,
                0f, 0f, 0f, 1f, 0f,
            ),
        ),
    )

    @Suppress("LongParameterList") // internal draw entry receiving widget bounds, track, timestamp, and text colors
    fun draw(
        canvas: Canvas,
        w: Float,
        h: Float,
        track: TripGpsTrack?,
        journalTimeUs: Long,
        widget: HudWidget,
        textStyle: HudTextStyle,
    ) {
        if (w < MIN_DRAW_PX || h < MIN_DRAW_PX) return
        val shortSide = min(w, h)
        val cornerRadius = shortSide * CORNER_FRACTION
        cardBounds.set(-w * HALF, -h * HALF, w * HALF, h * HALF)

        val saveCount = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(cardBounds, cornerRadius, cornerRadius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        val safeTrack = track ?: TripGpsTrack.EMPTY
        if (safeTrack.isEmpty) {
            drawEmptyPlaceholder(canvas, shortSide, widget.backgroundOpacity, textStyle)
        } else {
            val pose = safeTrack.poseAt(journalTimeUs)
            val aheadStartIdx = if (pose != null) safeTrack.firstSmoothedWaypointAfter(journalTimeUs) else 0
            when (widget.miniMapStyle) {
                MiniMapStyle.VECTOR -> drawVectorMap(canvas, w, h, safeTrack, pose, aheadStartIdx, widget)
                MiniMapStyle.STREET_TILES -> drawStreetTilesMap(canvas, w, h, safeTrack, pose, aheadStartIdx, widget)
            }
            val mapRotationDeg = if (widget.miniMapCamera == MiniMapCameraMode.FOLLOW_HEADING_UP && pose != null) {
                -pose.headingDeg
            } else {
                0f
            }
            drawCompassBadge(canvas, w, h, shortSide, mapRotationDeg)
        }
        canvas.restoreToCount(saveCount)
    }

    private fun drawEmptyPlaceholder(
        canvas: Canvas,
        shortSide: Float,
        backgroundOpacity: Float,
        textStyle: HudTextStyle,
    ) {
        drawRadarRings(canvas, shortSide, max(MIN_RING_OPACITY, backgroundOpacity))
        if ((textStyle.textArgb ushr ALPHA_SHIFT) != 0) {
            textPaint.color = textStyle.textArgb
            textPaint.textSize = max(MIN_TEXT_PX, shortSide * PLACEHOLDER_TEXT_RATIO)
            val baseline = (-textPaint.ascent() - textPaint.descent()) * HALF
            canvas.drawText("No GPS track", 0f, baseline, textPaint)
        }
    }

    @Suppress("LongParameterList") // vector-mode projection, route segments, and rider chevron
    private fun drawVectorMap(
        canvas: Canvas,
        w: Float,
        h: Float,
        track: TripGpsTrack,
        pose: GpsPose?,
        aheadStartIdx: Int,
        widget: HudWidget,
    ) {
        val shortSide = min(w, h)
        if (widget.miniMapCamera.isFollow && widget.backgroundOpacity > RING_VISIBILITY_FLOOR) {
            drawRadarRings(canvas, shortSide, widget.backgroundOpacity)
        }
        val bounds = track.bounds ?: return
        val usableW = w * CONTENT_INSET_RATIO
        val usableH = h * CONTENT_INSET_RATIO

        val centerEastM: Float
        val centerNorthM: Float
        val pxPerMeter: Float
        val mapRotDeg: Float
        if (widget.miniMapCamera.isFollow && pose != null) {
            centerEastM = pose.eastM
            centerNorthM = pose.northM
            pxPerMeter = min(usableW, usableH) / (widget.miniMapZoom.halfSpanMeters * 2f)
            mapRotDeg = if (widget.miniMapCamera == MiniMapCameraMode.FOLLOW_HEADING_UP) -pose.headingDeg else 0f
        } else {
            centerEastM = bounds.centerEastM
            centerNorthM = bounds.centerNorthM
            pxPerMeter = min(usableW / bounds.spanEastM, usableH / bounds.spanNorthM)
            mapRotDeg = 0f
        }

        val worldSave = canvas.save()
        if (mapRotDeg != 0f) {
            canvas.rotate(mapRotDeg)
        }
        drawProjectedPolyline(
            canvas = canvas,
            shortSide = shortSide,
            track = track,
            pose = pose,
            aheadStartIdx = aheadStartIdx,
            widget = widget,
            projectX = { node -> (node.eastM - centerEastM) * pxPerMeter },
            projectY = { node -> -(node.northM - centerNorthM) * pxPerMeter },
            poseX = pose?.let { (it.eastM - centerEastM) * pxPerMeter } ?: 0f,
            poseY = pose?.let { -(it.northM - centerNorthM) * pxPerMeter } ?: 0f,
        )
        canvas.restoreToCount(worldSave)

        if (pose != null) {
            val fullX = (pose.eastM - centerEastM) * pxPerMeter
            val fullY = -(pose.northM - centerNorthM) * pxPerMeter
            drawCameraAwareRider(canvas, shortSide, pose.headingDeg, widget.miniMapCamera, fullX, fullY)
        }
    }

    @Suppress("LongParameterList") // OSM raster tile layer + Web Mercator GPS route + rider chevron
    private fun drawStreetTilesMap(
        canvas: Canvas,
        w: Float,
        h: Float,
        track: TripGpsTrack,
        pose: GpsPose?,
        aheadStartIdx: Int,
        widget: HudWidget,
    ) {
        val bounds = track.bounds ?: return
        val shortSide = min(w, h)
        val cam = resolveStreetCamera(track, bounds, pose, widget, shortSide)
        drawTileBackdropIfVisible(canvas, widget)

        val worldSave = canvas.save()
        if (cam.mapRotDeg != 0f) canvas.rotate(cam.mapRotDeg)
        if (widget.backgroundOpacity > 0f) {
            drawOsmTileGrid(
                canvas = canvas,
                w = w,
                h = h,
                zoom = cam.zoom,
                centerTileX = cam.centerMerc.tileX,
                centerTileY = cam.centerMerc.tileY,
                tileScaledPx = cam.tileScaledPx,
                widget = widget,
            )
        }
        drawProjectedPolyline(
            canvas = canvas,
            shortSide = shortSide,
            track = track,
            pose = pose,
            aheadStartIdx = aheadStartIdx,
            widget = widget,
            projectX = { node -> cam.projectLonX(node.latitude, node.longitude) },
            projectY = { node -> cam.projectLatY(node.latitude, node.longitude) },
            poseX = cam.poseX,
            poseY = cam.poseY,
        )
        canvas.restoreToCount(worldSave)

        if (pose != null) {
            drawCameraAwareRider(canvas, shortSide, pose.headingDeg, widget.miniMapCamera, cam.poseX, cam.poseY)
        }
    }

    private fun drawTileBackdropIfVisible(canvas: Canvas, widget: HudWidget) {
        val bgFraction = widget.backgroundOpacity.coerceIn(0f, 1f)
        if (bgFraction <= 0f) return
        val baseColor = if (widget.miniMapDarkTiles) COLOR_DARK_TILE_BASE else COLOR_LIGHT_TILE_BASE
        backdropPaint.color = HudCanvasRenderer.scaleColorAlpha(baseColor, bgFraction)
        canvas.drawRect(cardBounds, backdropPaint)
    }

    @Suppress("LongParameterList") // selects centered vs projected rider position & rotation from camera mode
    private fun drawCameraAwareRider(
        canvas: Canvas,
        shortSide: Float,
        poseHeadingDeg: Float,
        camera: MiniMapCameraMode,
        projectedX: Float,
        projectedY: Float,
    ) {
        val mx = if (camera.isFollow) 0f else projectedX
        val my = if (camera.isFollow) 0f else projectedY
        val hdg = if (camera == MiniMapCameraMode.FOLLOW_HEADING_UP) 0f else poseHeadingDeg
        drawRiderChevron(canvas, mx, my, shortSide, hdg)
    }

    @Suppress("LongParameterList") // draws visible 256px slippy tiles covering the rotated viewport diagonal
    private fun drawOsmTileGrid(
        canvas: Canvas,
        w: Float,
        h: Float,
        zoom: Int,
        centerTileX: Double,
        centerTileY: Double,
        tileScaledPx: Float,
        widget: HudWidget,
    ) {
        val store = tileStore
        val halfDiagTiles = (hypot(w, h) * HALF) / tileScaledPx
        val minTx = floor(centerTileX - halfDiagTiles).toInt()
        val maxTx = ceil(centerTileX + halfDiagTiles).toInt()
        val minTy = floor(centerTileY - halfDiagTiles).toInt()
        val maxTy = ceil(centerTileY + halfDiagTiles).toInt()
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
                val bmp = store?.getOrRequestAsync(OsmTileKey(zoom, wrappedX, ty), onTileLoaded)
                if (bmp != null) {
                    canvas.drawBitmap(bmp, null, tileDestRect, tilePaint)
                } else {
                    canvas.drawRect(tileDestRect, ringPaint)
                }
            }
        }
    }

    @Suppress("LongParameterList") // draws upcoming smoothed B-spline + cased traveled segments up to exact pose tip
    private fun drawProjectedPolyline(
        canvas: Canvas,
        shortSide: Float,
        track: TripGpsTrack,
        pose: GpsPose?,
        aheadStartIdx: Int,
        widget: HudWidget,
        projectX: (GpsTrackNode) -> Float,
        projectY: (GpsTrackNode) -> Float,
        poseX: Float,
        poseY: Float,
    ) {
        val nodes = track.nodes
        if (nodes.isEmpty()) return
        val trailWidth = max(MIN_TRAIL_STROKE_PX, shortSide * TRAIL_STROKE_RATIO)
        val casingWidth = trailWidth * CASING_WIDTH_MULTIPLIER

        if (widget.miniMapShowAhead) {
            drawSmoothAheadPath(
                canvas = canvas,
                waypoints = track.smoothedWaypoints,
                aheadStartIdx = aheadStartIdx,
                startFromPose = pose != null,
                poseX = poseX,
                poseY = poseY,
                trailWidth = trailWidth,
                casingWidth = casingWidth,
                projectX = projectX,
                projectY = projectY,
            )
        }
        if (pose != null) {
            drawTraveledSegments(
                canvas = canvas,
                track = track,
                pose = pose,
                widget = widget,
                trailWidth = trailWidth,
                casingWidth = casingWidth,
                projectX = projectX,
                projectY = projectY,
                poseX = poseX,
                poseY = poseY,
            )
        }
    }

    @Suppress("LongParameterList") // single continuous quadratic B-spline stroke avoids per-point cap alpha crumbs
    private fun drawSmoothAheadPath(
        canvas: Canvas,
        waypoints: List<GpsTrackNode>,
        aheadStartIdx: Int,
        startFromPose: Boolean,
        poseX: Float,
        poseY: Float,
        trailWidth: Float,
        casingWidth: Float,
        projectX: (GpsTrackNode) -> Float,
        projectY: (GpsTrackNode) -> Float,
    ) {
        val firstFutureIdx = if (startFromPose) aheadStartIdx else 1
        if (waypoints.isEmpty() || firstFutureIdx >= waypoints.size) return

        val startX = if (startFromPose) poseX else projectX(waypoints.first())
        val startY = if (startFromPose) poseY else projectY(waypoints.first())
        aheadPath.reset()
        aheadPath.moveTo(startX, startY)

        val firstWp = waypoints[firstFutureIdx]
        var prevX = projectX(firstWp)
        var prevY = projectY(firstWp)
        if (firstFutureIdx == waypoints.lastIndex) {
            aheadPath.lineTo(prevX, prevY)
        } else {
            aheadPath.lineTo((startX + prevX) * HALF, (startY + prevY) * HALF)
            for (i in (firstFutureIdx + 1) until waypoints.size) {
                val wp = waypoints[i]
                val nx = projectX(wp)
                val ny = projectY(wp)
                aheadPath.quadTo(prevX, prevY, (prevX + nx) * HALF, (prevY + ny) * HALF)
                prevX = nx
                prevY = ny
            }
            aheadPath.lineTo(prevX, prevY)
        }

        casingPaint.strokeWidth = casingWidth * AHEAD_STROKE_SCALE
        casingPaint.color = COLOR_AHEAD_CASING
        canvas.drawPath(aheadPath, casingPaint)

        trailPaint.strokeWidth = trailWidth * AHEAD_STROKE_SCALE
        trailPaint.color = COLOR_AHEAD_CORE
        canvas.drawPath(aheadPath, trailPaint)
    }

    @Suppress("LongParameterList") // traveled trail behind rider with unified casing path + speed-heatmap or solid core
    private fun drawTraveledSegments(
        canvas: Canvas,
        track: TripGpsTrack,
        pose: GpsPose,
        widget: HudWidget,
        trailWidth: Float,
        casingWidth: Float,
        projectX: (GpsTrackNode) -> Float,
        projectY: (GpsTrackNode) -> Float,
        poseX: Float,
        poseY: Float,
    ) {
        val nodes = track.nodes
        val hasTraveled = pose.activeIndex > 0 || pose.segmentFraction > 0f
        if (!hasTraveled) return

        traveledPath.reset()
        traveledPath.moveTo(projectX(nodes.first()), projectY(nodes.first()))
        for (i in 1..pose.activeIndex) {
            traveledPath.lineTo(projectX(nodes[i]), projectY(nodes[i]))
        }
        if (pose.segmentFraction > 0f) {
            traveledPath.lineTo(poseX, poseY)
        }

        casingPaint.strokeWidth = casingWidth
        casingPaint.color = COLOR_TRAIL_CASING
        canvas.drawPath(traveledPath, casingPaint)

        trailPaint.strokeWidth = trailWidth
        val solidColor = widget.onColorArgb ?: HudCanvasRenderer.COLOR_PRIMARY_ACCENT
        if (widget.miniMapTrailColor == MiniMapTrailColor.SOLID) {
            trailPaint.color = solidColor
            canvas.drawPath(traveledPath, trailPaint)
            return
        }

        for (i in 0 until pose.activeIndex) {
            val n0 = nodes[i]
            val n1 = nodes[i + 1]
            trailPaint.color = resolveSegmentColor(track, widget.miniMapTrailColor, n1.speedKmh, solidColor)
            canvas.drawLine(projectX(n0), projectY(n0), projectX(n1), projectY(n1), trailPaint)
        }
        if (pose.segmentFraction > 0f) {
            val anchor = nodes[pose.activeIndex]
            trailPaint.color = resolveSegmentColor(track, widget.miniMapTrailColor, pose.speedKmh, solidColor)
            canvas.drawLine(projectX(anchor), projectY(anchor), poseX, poseY, trailPaint)
        }
    }

    private fun drawRadarRings(canvas: Canvas, shortSide: Float, opacity: Float) {
        ringPaint.strokeWidth = max(1f, shortSide * RADAR_STROKE_RATIO)
        ringPaint.color = HudCanvasRenderer.scaleColorAlpha(COLOR_RADAR_RING, opacity)
        canvas.drawCircle(0f, 0f, shortSide * RADAR_INNER_RADIUS_RATIO, ringPaint)
        canvas.drawCircle(0f, 0f, shortSide * RADAR_OUTER_RADIUS_RATIO, ringPaint)
    }

    private fun drawRiderChevron(
        canvas: Canvas,
        x: Float,
        y: Float,
        shortSide: Float,
        headingDeg: Float,
    ) {
        val r = max(MIN_MARKER_RADIUS_PX, shortSide * MARKER_RADIUS_RATIO)
        val save = canvas.save()
        canvas.translate(x, y)
        if (headingDeg != 0f) {
            canvas.rotate(headingDeg)
        }
        markerFillPaint.color = COLOR_MARKER_HALO
        canvas.drawCircle(0f, 0f, r * MARKER_HALO_RATIO, markerFillPaint)

        chevronPath.reset()
        chevronPath.moveTo(0f, -r)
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

    private fun drawCompassBadge(
        canvas: Canvas,
        w: Float,
        h: Float,
        shortSide: Float,
        mapRotationDeg: Float,
    ) {
        val badgeRadius = max(MIN_COMPASS_RADIUS_PX, shortSide * COMPASS_RADIUS_RATIO)
        val inset = badgeRadius + shortSide * COMPASS_INSET_RATIO
        val cx = w * HALF - inset
        val cy = -h * HALF + inset

        val save = canvas.save()
        canvas.translate(cx, cy)
        if (mapRotationDeg != 0f) {
            canvas.rotate(mapRotationDeg)
        }
        markerFillPaint.color = COLOR_COMPASS_BG
        canvas.drawCircle(0f, 0f, badgeRadius, markerFillPaint)
        textPaint.color = HudBooleanIcons.COLOR_ON_RED
        textPaint.textSize = badgeRadius * COMPASS_TEXT_RATIO
        val baseline = (-textPaint.ascent() - textPaint.descent()) * HALF
        canvas.drawText("N", 0f, baseline, textPaint)
        canvas.restoreToCount(save)
    }

    companion object {
        private const val MIN_DRAW_PX = 8f
        private const val MIN_TEXT_PX = 8f
        private const val HALF = 0.5f
        private const val ALPHA_SHIFT = 24
        private const val FULL_ALPHA = 255
        private const val CORNER_FRACTION = 0.16f
        private const val CONTENT_INSET_RATIO = 0.80f
        private const val REFERENCE_MINIMAP_PX = 260f
        private const val MIN_VIEW_SCALE = 0.25f

        private const val PLACEHOLDER_TEXT_RATIO = 0.10f
        private const val RING_VISIBILITY_FLOOR = 0.08f
        private const val MIN_RING_OPACITY = 0.35f
        private const val RADAR_STROKE_RATIO = 0.008f
        private const val RADAR_INNER_RADIUS_RATIO = 0.23f
        private const val RADAR_OUTER_RADIUS_RATIO = 0.40f
        private const val FALLBACK_GRID_STROKE_RATIO = 0.006f

        private const val MIN_TRAIL_STROKE_PX = 2.2f
        private const val TRAIL_STROKE_RATIO = 0.028f
        private const val CASING_WIDTH_MULTIPLIER = 1.65f
        private const val AHEAD_STROKE_SCALE = 0.80f

        private const val MIN_MARKER_RADIUS_PX = 5f
        private const val MIN_MARKER_STROKE_PX = 1.5f
        private const val MARKER_RADIUS_RATIO = 0.062f
        private const val MARKER_HALO_RATIO = 1.55f
        private const val MARKER_WING_X_RATIO = 0.82f
        private const val MARKER_WING_Y_RATIO = 0.85f
        private const val MARKER_NOTCH_Y_RATIO = 0.36f
        private const val MARKER_OUTLINE_RATIO = 0.22f

        private const val MIN_COMPASS_RADIUS_PX = 7f
        private const val COMPASS_RADIUS_RATIO = 0.068f
        private const val COMPASS_INSET_RATIO = 0.055f
        private const val COMPASS_TEXT_RATIO = 1.15f

        private const val HEATMAP_MID = 0.5f
        private const val HEATMAP_SCALE_TWO = 2f
        private const val CHANNEL_MASK = 0xFF
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8

        internal const val COLOR_DARK_TILE_BASE = 0xFF121824.toInt()
        internal const val COLOR_LIGHT_TILE_BASE = 0xFFF2EFE9.toInt()
        private const val COLOR_RADAR_RING = 0x26DEE1E6
        private const val COLOR_FALLBACK_GRID = 0x1FDEE1E6
        private const val COLOR_AHEAD_CASING = 0x990B0E14.toInt()
        private const val COLOR_AHEAD_CORE = 0x70DEE1E6
        private const val COLOR_TRAIL_CASING = 0xCC0B0E14.toInt()
        private const val COLOR_MARKER_HALO = 0x554D88FF
        private const val COLOR_MARKER_OUTLINE = 0xFF16181C.toInt()
        private const val COLOR_COMPASS_BG = 0xBF16181C.toInt()

        private data class StreetCameraFrame(
            val zoom: Int,
            val centerMerc: WebMercatorPoint,
            val mapRotDeg: Float,
            val tileScaledPx: Float,
            val poseX: Float,
            val poseY: Float,
        ) {
            fun projectLonX(lat: Double, lon: Double): Float =
                ((WebMercator.project(lat, lon, zoom).tileX - centerMerc.tileX) * tileScaledPx).toFloat()

            fun projectLatY(lat: Double, lon: Double): Float =
                ((WebMercator.project(lat, lon, zoom).tileY - centerMerc.tileY) * tileScaledPx).toFloat()
        }

        private fun resolveStreetCamera(
            track: TripGpsTrack,
            bounds: GpsTrackBounds,
            pose: GpsPose?,
            widget: HudWidget,
            shortSide: Float,
        ): StreetCameraFrame {
            val viewScale = max(MIN_VIEW_SCALE, shortSide / REFERENCE_MINIMAP_PX)
            val followPose = pose?.takeIf { widget.miniMapCamera.isFollow }
            val zoom = if (followPose != null) {
                widget.miniMapZoom.osmZoom
            } else {
                track.bestFullTrackOsmZoom(shortSide / viewScale)
            }
            val centerMerc = WebMercator.project(
                lat = followPose?.latitude ?: bounds.centerLat,
                lon = followPose?.longitude ?: bounds.centerLon,
                zoom = zoom,
            )
            val mapRotDeg = if (widget.miniMapCamera == MiniMapCameraMode.FOLLOW_HEADING_UP && pose != null) {
                -pose.headingDeg
            } else {
                0f
            }
            val tileScaledPx = WebMercator.TILE_SIZE_PX * viewScale
            val poseMerc = pose?.let { WebMercator.project(it.latitude, it.longitude, zoom) }
            val poseX = if (poseMerc != null) ((poseMerc.tileX - centerMerc.tileX) * tileScaledPx).toFloat() else 0f
            val poseY = if (poseMerc != null) ((poseMerc.tileY - centerMerc.tileY) * tileScaledPx).toFloat() else 0f
            return StreetCameraFrame(zoom, centerMerc, mapRotDeg, tileScaledPx, poseX, poseY)
        }

        internal fun resolveSegmentColor(
            track: TripGpsTrack,
            mode: MiniMapTrailColor,
            speedKmh: Float,
            solidArgb: Int,
        ): Int = when (mode) {
            MiniMapTrailColor.SOLID -> solidArgb
            MiniMapTrailColor.SPEED_HEATMAP -> speedHeatmapArgb(track.speedHeatFraction(speedKmh))
        }

        internal fun speedHeatmapArgb(fraction: Float): Int {
            val clamped = fraction.coerceIn(0f, 1f)
            return if (clamped <= HEATMAP_MID) {
                lerpRgb(
                    HudBooleanIcons.COLOR_ON_GREEN,
                    HudBooleanIcons.COLOR_ON_AMBER,
                    clamped * HEATMAP_SCALE_TWO,
                )
            } else {
                lerpRgb(
                    HudBooleanIcons.COLOR_ON_AMBER,
                    HudBooleanIcons.COLOR_ON_RED,
                    (clamped - HEATMAP_MID) * HEATMAP_SCALE_TWO,
                )
            }
        }

        private fun lerpRgb(fromArgb: Int, toArgb: Int, t: Float): Int {
            val f = t.coerceIn(0f, 1f)
            val r0 = (fromArgb ushr RED_SHIFT) and CHANNEL_MASK
            val g0 = (fromArgb ushr GREEN_SHIFT) and CHANNEL_MASK
            val b0 = fromArgb and CHANNEL_MASK
            val r1 = (toArgb ushr RED_SHIFT) and CHANNEL_MASK
            val g1 = (toArgb ushr GREEN_SHIFT) and CHANNEL_MASK
            val b1 = toArgb and CHANNEL_MASK
            val r = (r0 + (r1 - r0) * f).roundToInt().coerceIn(0, CHANNEL_MASK)
            val g = (g0 + (g1 - g0) * f).roundToInt().coerceIn(0, CHANNEL_MASK)
            val b = (b0 + (b1 - b0) * f).roundToInt().coerceIn(0, CHANNEL_MASK)
            return (FULL_ALPHA shl ALPHA_SHIFT) or (r shl RED_SHIFT) or (g shl GREEN_SHIFT) or b
        }
    }
}
