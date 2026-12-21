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
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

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
    private val perspectiveRenderer = HudMiniMapPerspective()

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
        highlights: List<MapHighlightPoint> = emptyList(),
        safeVerticalBounds: Pair<Float, Float> = HudMiniMapPerspective.DEFAULT_SAFE_VERTICAL_BOUNDS,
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
            drawEmptyPlaceholder(canvas, shortSide, widget, textStyle)
        } else {
            val pose = safeTrack.poseAt(journalTimeUs)
            val aheadStartIdx = if (pose != null) safeTrack.firstSmoothedWaypointAfter(journalTimeUs) else 0
            val useInclined = pose != null &&
                widget.miniMapCamera.isFollow &&
                widget.miniMapPerspective == MiniMapPerspective.INCLINED_BEHIND
            drawActiveMapStyle(
                canvas = canvas,
                w = w,
                h = h,
                safeTrack = safeTrack,
                pose = pose,
                aheadStartIdx = aheadStartIdx,
                useInclined = useInclined,
                widget = widget,
                highlights = highlights,
                safeVerticalBounds = safeVerticalBounds,
            )
            val rotatesWithDriver = useInclined || widget.miniMapCamera == MiniMapCameraMode.FOLLOW_HEADING_UP
            val mapRotationDeg = if (rotatesWithDriver && pose != null) -pose.headingDeg else 0f
            drawCompassBadge(canvas, w, h, shortSide, mapRotationDeg, safeVerticalBounds.first)
        }
        canvas.restoreToCount(saveCount)
    }

    @Suppress("LongParameterList") // dispatches top-down vs inclined 3D rendering for vector or street tiles
    private fun drawActiveMapStyle(
        canvas: Canvas,
        w: Float,
        h: Float,
        safeTrack: TripGpsTrack,
        pose: GpsPose?,
        aheadStartIdx: Int,
        useInclined: Boolean,
        widget: HudWidget,
        highlights: List<MapHighlightPoint>,
        safeVerticalBounds: Pair<Float, Float>,
    ) {
        when (widget.miniMapStyle) {
            MiniMapStyle.VECTOR -> if (useInclined && pose != null) {
                perspectiveRenderer.drawInclinedVector(
                    canvas = canvas,
                    w = w,
                    h = h,
                    track = safeTrack,
                    pose = pose,
                    aheadStartIdx = aheadStartIdx,
                    widget = widget,
                    highlights = highlights,
                    safeVerticalBounds = safeVerticalBounds,
                )
            } else {
                drawVectorMap(canvas, w, h, safeTrack, pose, aheadStartIdx, widget, highlights, safeVerticalBounds)
            }
            MiniMapStyle.STREET_TILES -> if (useInclined && pose != null) {
                drawTileBackdropIfVisible(canvas, widget)
                perspectiveRenderer.drawInclinedStreetTiles(
                    canvas = canvas,
                    w = w,
                    h = h,
                    track = safeTrack,
                    pose = pose,
                    aheadStartIdx = aheadStartIdx,
                    widget = widget,
                    tileStore = tileStore,
                    darkTileFilter = darkTileFilter,
                    onTileLoaded = onTileLoaded,
                    highlights = highlights,
                    safeVerticalBounds = safeVerticalBounds,
                )
            } else {
                drawStreetTilesMap(canvas, w, h, safeTrack, pose, aheadStartIdx, widget, highlights, safeVerticalBounds)
            }
        }
    }

    private fun drawEmptyPlaceholder(
        canvas: Canvas,
        shortSide: Float,
        widget: HudWidget,
        textStyle: HudTextStyle,
    ) {
        if (widget.miniMapShowRings) {
            drawRadarRings(canvas, shortSide, max(MIN_RING_OPACITY, widget.backgroundOpacity))
        }
        if ((textStyle.textArgb ushr ALPHA_SHIFT) != 0) {
            textPaint.color = textStyle.textArgb
            textPaint.textSize = max(MIN_TEXT_PX, shortSide * PLACEHOLDER_TEXT_RATIO)
            val baseline = (-textPaint.ascent() - textPaint.descent()) * HALF
            canvas.drawText("No GPS track", 0f, baseline, textPaint)
        }
    }

    @Suppress("LongParameterList") // vector-mode projection, route segments, highlights, and rider chevron
    private fun drawVectorMap(
        canvas: Canvas,
        w: Float,
        h: Float,
        track: TripGpsTrack,
        pose: GpsPose?,
        aheadStartIdx: Int,
        widget: HudWidget,
        highlights: List<MapHighlightPoint>,
        safeVerticalBounds: Pair<Float, Float>,
    ) {
        val bounds = track.bounds ?: return
        val safe = resolveSafeWindow(h, safeVerticalBounds)
        val shortSide = min(w, safe.spanPx)
        val usableW = w * CONTENT_INSET_RATIO
        val usableH = safe.spanPx * CONTENT_INSET_RATIO
        val cam = resolveVectorCamera(bounds, pose, usableW, usableH, widget)

        val worldSave = canvas.save()
        if (safe.centerY != 0f) canvas.translate(0f, safe.centerY)
        if (widget.miniMapShowRings &&
            widget.miniMapCamera.isFollow &&
            widget.backgroundOpacity > RING_VISIBILITY_FLOOR
        ) {
            drawRadarRings(canvas, shortSide, widget.backgroundOpacity)
        }
        if (cam.mapRotDeg != 0f) canvas.rotate(cam.mapRotDeg)
        drawProjectedPolyline(
            canvas = canvas,
            shortSide = shortSide,
            track = track,
            pose = pose,
            aheadStartIdx = aheadStartIdx,
            widget = widget,
            projectX = { node -> (node.eastM - cam.centerEastM) * cam.pxPerMeter },
            projectY = { node -> -(node.northM - cam.centerNorthM) * cam.pxPerMeter },
            poseX = pose?.let { (it.eastM - cam.centerEastM) * cam.pxPerMeter } ?: 0f,
            poseY = pose?.let { -(it.northM - cam.centerNorthM) * cam.pxPerMeter } ?: 0f,
        )
        canvas.restoreToCount(worldSave)

        draw2dMapHighlights(canvas, w, h, shortSide, cam.mapRotDeg, safe.centerY, highlights, widget) { hp ->
            ((hp.eastM - cam.centerEastM) * cam.pxPerMeter) to (-(hp.northM - cam.centerNorthM) * cam.pxPerMeter)
        }
        if (pose != null) {
            val fullX = (pose.eastM - cam.centerEastM) * cam.pxPerMeter
            val fullY = -(pose.northM - cam.centerNorthM) * cam.pxPerMeter + safe.centerY
            drawCameraAwareRider(canvas, shortSide, pose.headingDeg, widget.miniMapCamera, fullX, fullY, safe.centerY)
        }
    }

    @Suppress("LongParameterList") // OSM raster tile layer + Web Mercator GPS route + highlights + rider chevron
    private fun drawStreetTilesMap(
        canvas: Canvas,
        w: Float,
        h: Float,
        track: TripGpsTrack,
        pose: GpsPose?,
        aheadStartIdx: Int,
        widget: HudWidget,
        highlights: List<MapHighlightPoint>,
        safeVerticalBounds: Pair<Float, Float>,
    ) {
        val bounds = track.bounds ?: return
        val safe = resolveSafeWindow(h, safeVerticalBounds)
        val shortSide = min(w, safe.spanPx)
        val cam = resolveStreetCamera(track, bounds, pose, widget, shortSide)
        drawTileBackdropIfVisible(canvas, widget)

        val worldSave = canvas.save()
        if (safe.centerY != 0f) canvas.translate(0f, safe.centerY)
        if (cam.mapRotDeg != 0f) canvas.rotate(cam.mapRotDeg)
        if (widget.backgroundOpacity > 0f) {
            drawOsmTileGrid(
                canvas = canvas,
                w = w,
                h = h + abs(safe.centerY) * 2f,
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

        draw2dMapHighlights(canvas, w, h, shortSide, cam.mapRotDeg, safe.centerY, highlights, widget) { hp ->
            cam.projectLonX(hp.latitude, hp.longitude) to cam.projectLatY(hp.latitude, hp.longitude)
        }
        if (pose != null) {
            drawCameraAwareRider(
                canvas = canvas,
                shortSide = shortSide,
                poseHeadingDeg = pose.headingDeg,
                camera = widget.miniMapCamera,
                projectedX = cam.poseX,
                projectedY = cam.poseY + safe.centerY,
                followY = safe.centerY,
            )
        }
    }

    @Suppress("LongParameterList") // rotates unprojected 2D route coords into screen space for horizontal callout pills
    private fun draw2dMapHighlights(
        canvas: Canvas,
        w: Float,
        h: Float,
        shortSide: Float,
        mapRotDeg: Float,
        safeCenterY: Float,
        highlights: List<MapHighlightPoint>,
        widget: HudWidget,
        projectUnrotated: (MapHighlightPoint) -> Pair<Float, Float>,
    ) {
        if (widget.miniMapHighlights.isEmpty() || highlights.isEmpty()) return
        val rad = Math.toRadians(mapRotDeg.toDouble())
        val cosR = cos(rad).toFloat()
        val sinR = sin(rad).toFloat()
        HudMiniMapHighlights.draw(
            canvas = canvas,
            w = w,
            h = h,
            shortSide = shortSide,
            highlights = highlights,
            enabledKinds = widget.miniMapHighlights,
            projectScreen = { hp ->
                val (ux, uy) = projectUnrotated(hp)
                val rx = ux * cosR - uy * sinR
                val ry = ux * sinR + uy * cosR + safeCenterY
                rx to ry
            },
        )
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
        followY: Float = 0f,
    ) {
        val mx = if (camera.isFollow) 0f else projectedX
        val my = if (camera.isFollow) followY else projectedY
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

    @Suppress("LongParameterList") // positions rotating North badge inside active safe top margin
    private fun drawCompassBadge(
        canvas: Canvas,
        w: Float,
        h: Float,
        shortSide: Float,
        mapRotationDeg: Float,
        safeTopFraction: Float = 0f,
    ) {
        val badgeRadius = max(MIN_COMPASS_RADIUS_PX, shortSide * COMPASS_RADIUS_RATIO)
        val inset = badgeRadius + shortSide * COMPASS_INSET_RATIO
        val cx = w * HALF - inset
        val cy = -h * HALF + h * safeTopFraction.coerceIn(0f, HALF) + inset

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
        private const val MIN_SAFE_WINDOW_FRACTION = 0.18f

        private data class SafeVerticalWindow(val centerY: Float, val spanPx: Float)

        private data class VectorCameraFrame(
            val centerEastM: Float,
            val centerNorthM: Float,
            val pxPerMeter: Float,
            val mapRotDeg: Float,
        )

        private fun resolveVectorCamera(
            bounds: GpsTrackBounds,
            pose: GpsPose?,
            usableW: Float,
            usableH: Float,
            widget: HudWidget,
        ): VectorCameraFrame = if (widget.miniMapCamera.isFollow && pose != null) {
            VectorCameraFrame(
                centerEastM = pose.eastM,
                centerNorthM = pose.northM,
                pxPerMeter = min(usableW, usableH) / (widget.miniMapZoom.halfSpanMeters * 2f),
                mapRotDeg = if (widget.miniMapCamera == MiniMapCameraMode.FOLLOW_HEADING_UP) -pose.headingDeg else 0f,
            )
        } else {
            VectorCameraFrame(
                centerEastM = bounds.centerEastM,
                centerNorthM = bounds.centerNorthM,
                pxPerMeter = min(usableW / bounds.spanEastM, usableH / bounds.spanNorthM),
                mapRotDeg = 0f,
            )
        }

        private fun resolveSafeWindow(h: Float, bounds: Pair<Float, Float>): SafeVerticalWindow {
            val top = bounds.first.coerceIn(0f, 1f)
            val bot = max(top + MIN_SAFE_WINDOW_FRACTION, bounds.second.coerceIn(0f, 1f)).coerceAtMost(1f)
            val centerY = ((top + bot) * HALF - HALF) * h
            val spanPx = max(MIN_DRAW_PX, (bot - top) * h)
            return SafeVerticalWindow(centerY, spanPx)
        }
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
