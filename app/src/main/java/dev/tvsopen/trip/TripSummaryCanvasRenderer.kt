package dev.tvsopen.trip

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import dev.tvsopen.nav.maps.OsmTileStore
import java.io.Closeable
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Off-screen Android [Canvas] renderer that draws the Jog-Tracker Trip Summary
 * stage — Approach A crossfading background photos or decoded video frames,
 * full-bleed or inset GPS track, grading-opacity scrim, jog-tracker stat tiles,
 * and animated multi-series timeline — into a [Bitmap] for both static PNG/JPEG
 * cards and Media3 animated MP4 summary videos.
 */
@Suppress("TooManyFunctions") // cohesive off-screen summary frame renderer for image and MP4 exports
internal class TripSummaryCanvasRenderer @Suppress("LongParameterList") constructor(
    private val files: TripFiles,
    private val manifest: TripManifest,
    private val timeline: TripTimeline?,
    private val config: TripSummaryConfig,
    private val activeAnalytics: TripAnalytics?,
    private val fullChartPoints: List<SummaryInstantSample>,
    private val totalDurationUs: Long,
    private val rangeStartUs: Long,
    private val rangeEndUs: Long,
    private val highlightRange: Boolean,
    tileStore: OsmTileStore? = null,
    private val fastVideoSyncSeek: Boolean = false,
) : Closeable {
    private val miniMapRenderer = HudMiniMapRenderer(tileStore = tileStore)
    private val hudTextStyle = HudTextStyle()
    private val mapWidget = config.toMiniMapWidget(
        id = "summary-export-gps",
        backgroundOpacity = MAP_BG_OPACITY,
    )

    private val photoCache = LinkedHashMap<String, Bitmap>(PHOTO_CACHE_CAP, LOAD_FACTOR, true)
    private val retrievers = HashMap<String, MediaMetadataRetriever>()
    private val drawMatrix = Matrix()
    private val scratchRect = RectF()
    private val clipPath = Path()
    private val curveAreaPath = Path()
    private val curveLinePath = Path()

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val monoBoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    /** Render one summary frame at [tripTimeUs] onto [canvas] (`0..width`, `0..height`). */
    fun renderFrame(canvas: Canvas, width: Int, height: Int, tripTimeUs: Long) {
        val w = width.toFloat().coerceAtLeast(MIN_CANVAS_PX)
        val h = height.toFloat().coerceAtLeast(MIN_CANVAS_PX)
        val scale = min(w, h) / REF_SHORT_SIDE_PX
        val resolved = SummaryMediaResolver.resolveAt(config, tripTimeUs)

        drawPrimaryBackground(canvas, w, h, tripTimeUs, resolved)
        drawGradingScrim(canvas, w, h)
        if (config.showInsetElement) {
            drawFloatingInset(canvas, w, h, scale, tripTimeUs, resolved)
        }
        drawHeaderSection(canvas, w, scale, resolved)
        drawBottomMetricsAndTimeline(canvas, w, h, scale, tripTimeUs)
    }

    private fun drawPrimaryBackground(
        canvas: Canvas,
        w: Float,
        h: Float,
        tripTimeUs: Long,
        resolved: ResolvedSummaryMedia,
    ) {
        scratchRect.set(0f, 0f, w, h)
        if (config.stageBackground == SummaryStageBackground.GPS_TRACK) {
            fillPaint.shader = null
            fillPaint.color = COLOR_BLACKOUT
            canvas.drawRect(scratchRect, fillPaint)
            val scale = min(w, h) / REF_SHORT_SIDE_PX
            drawGpsMapInRect(canvas, scratchRect, tripTimeUs, computeBackgroundSafeBounds(h, scale))
        } else {
            drawMediaInRect(canvas, scratchRect, resolved)
        }
    }

    private fun computeBackgroundSafeBounds(h: Float, scale: Float): Pair<Float, Float> {
        val pad = OUTER_PAD_PX * scale
        val gap = GAP_PX * scale
        val headerBot = pad + (PILL_HEIGHT_PX + SUBTITLE_OFFSET_PX) * scale + gap
        var bottomTop = h - pad - TIMELINE_CARD_H_PX * scale
        val analytics = activeAnalytics
        if (analytics != null) {
            if (resolveSecondaryChips(analytics).isNotEmpty()) {
                bottomTop -= (MOTO_CHIP_H_PX * scale + gap)
            }
            val primaryRows = resolvePrimaryRows().size
            if (primaryRows > 0) {
                bottomTop -= primaryRows * (STAT_TILE_H_PX * scale + gap)
            }
        }
        val topFrac = (headerBot / h).coerceIn(MIN_BG_SAFE_TOP_FRAC, MAX_BG_SAFE_TOP_FRAC)
        val botFrac = ((bottomTop - gap) / h).coerceIn(topFrac + MIN_BG_SAFE_SPAN_FRAC, MAX_BG_SAFE_BOT_FRAC)
        return topFrac to botFrac
    }

    private fun drawGradingScrim(canvas: Canvas, w: Float, h: Float) {
        val op = config.gradingOpacity
        val topA = ((op * SCRIM_TOP_FACTOR).coerceIn(0f, MAX_SCRIM_ALPHA) * BYTE_MAX).roundToInt()
        val midA = ((op * SCRIM_MID_FACTOR).coerceIn(0f, MAX_SCRIM_ALPHA) * BYTE_MAX).roundToInt()
        val botA = ((op * SCRIM_BOT_FACTOR).coerceIn(0f, MAX_SCRIM_BOT_ALPHA) * BYTE_MAX).roundToInt()
        fillPaint.shader = LinearGradient(
            0f,
            0f,
            0f,
            h,
            intArrayOf(argbBlack(topA), argbBlack(midA), argbBlack(botA)),
            floatArrayOf(0f, SCRIM_MID_STOP, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(0f, 0f, w, h, fillPaint)
        fillPaint.shader = null
    }

    @Suppress("LongParameterList") // positions and clips floating GPS or Media PiP card on canvas
    private fun drawFloatingInset(
        canvas: Canvas,
        w: Float,
        h: Float,
        scale: Float,
        tripTimeUs: Long,
        resolved: ResolvedSummaryMedia,
    ) {
        val cardW = (w * config.insetScale).coerceAtLeast(MIN_INSET_W_PX * scale)
        val cardH = cardW / INSET_ASPECT
        val margin = INSET_MARGIN_PX * scale
        val left = (config.insetX * w - cardW * HALF_F).coerceIn(margin, max(margin, w - cardW - margin))
        val top = (config.insetY * h - cardH * HALF_F).coerceIn(margin, max(margin, h - cardH - margin))
        val radius = CARD_CORNER_PX * scale
        scratchRect.set(left, top, left + cardW, top + cardH)

        fillPaint.color = COLOR_CARD_DARK
        canvas.drawRoundRect(scratchRect, radius, radius, fillPaint)

        val save = canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(scratchRect, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)
        if (config.stageBackground == SummaryStageBackground.MEDIA) {
            drawGpsMapInRect(canvas, scratchRect, tripTimeUs)
        } else {
            drawMediaInRect(canvas, scratchRect, resolved)
        }
        canvas.restoreToCount(save)

        strokePaint.strokeWidth = BORDER_STROKE_PX * scale
        strokePaint.color = COLOR_CARD_BORDER
        scratchRect.set(left, top, left + cardW, top + cardH)
        canvas.drawRoundRect(scratchRect, radius, radius, strokePaint)
    }

    private fun drawGpsMapInRect(
        canvas: Canvas,
        rect: RectF,
        tripTimeUs: Long,
        safeVerticalBounds: Pair<Float, Float> = HudMiniMapPerspective.DEFAULT_SAFE_VERTICAL_BOUNDS,
    ) {
        val highlights = activeAnalytics?.mapHighlights ?: timeline?.mapHighlights.orEmpty()
        val save = canvas.save()
        canvas.translate(rect.centerX(), rect.centerY())
        miniMapRenderer.draw(
            canvas = canvas,
            w = rect.width(),
            h = rect.height(),
            track = timeline?.gpsTrack,
            journalTimeUs = tripTimeUs,
            widget = mapWidget,
            textStyle = hudTextStyle,
            highlights = highlights,
            safeVerticalBounds = safeVerticalBounds,
        )
        canvas.restoreToCount(save)
    }

    private fun drawMediaInRect(canvas: Canvas, rect: RectF, resolved: ResolvedSummaryMedia) {
        fillPaint.shader = LinearGradient(
            rect.left,
            rect.top,
            rect.left,
            rect.bottom,
            COLOR_FALLBACK_TOP,
            COLOR_BLACKOUT,
            Shader.TileMode.CLAMP,
        )
        canvas.drawRect(rect, fillPaint)
        fillPaint.shader = null

        val secPath = resolved.secondaryPhotoPath
        if (secPath != null && resolved.secondaryBlend > MIN_VISIBLE_ALPHA) {
            loadCachedPhoto(secPath)?.let { bmp ->
                drawCenterCropBitmap(canvas, bmp, rect, resolved.secondaryBlend.coerceIn(0f, 1f))
            }
        }
        val primPath = resolved.primaryPath ?: return
        when (resolved.primaryKind) {
            SummaryMediaKind.PHOTO -> loadCachedPhoto(primPath)?.let { bmp ->
                drawCenterCropBitmap(canvas, bmp, rect, (1f - resolved.secondaryBlend).coerceIn(0f, 1f))
            }
            SummaryMediaKind.VIDEO -> decodeVideoFrame(primPath, resolved.primaryVideoSeekUs ?: 0L)?.let { frame ->
                try {
                    drawCenterCropBitmap(canvas, frame, rect, 1f)
                } finally {
                    frame.recycle()
                }
            }
            null -> Unit
        }
    }

    private fun drawCenterCropBitmap(canvas: Canvas, bmp: Bitmap, dest: RectF, alpha: Float) {
        if (bmp.width <= 0 || bmp.height <= 0) return
        val scale = max(dest.width() / bmp.width.toFloat(), dest.height() / bmp.height.toFloat())
        val dx = dest.left + (dest.width() - bmp.width * scale) * HALF_F
        val dy = dest.top + (dest.height() - bmp.height * scale) * HALF_F
        drawMatrix.reset()
        drawMatrix.postScale(scale, scale)
        drawMatrix.postTranslate(dx, dy)

        val save = canvas.save()
        canvas.clipRect(dest)
        bitmapPaint.alpha = (alpha * BYTE_MAX).roundToInt().coerceIn(0, BYTE_MAX)
        canvas.drawBitmap(bmp, drawMatrix, bitmapPaint)
        bitmapPaint.alpha = BYTE_MAX
        canvas.restoreToCount(save)
    }

    private fun drawHeaderSection(
        canvas: Canvas,
        w: Float,
        scale: Float,
        resolved: ResolvedSummaryMedia,
    ) {
        val pad = OUTER_PAD_PX * scale
        val pillY = pad
        val pillH = PILL_HEIGHT_PX * scale
        val modeLabel = if (manifest.mode == TripCaptureMode.LOG_ONLY) "LOGGED TRIP" else "RECORDED TRIP"

        labelPaint.textSize = SMALL_TEXT_PX * scale
        labelPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val badgeW = labelPaint.measureText(modeLabel) + PILL_HPAD_PX * 2f * scale
        scratchRect.set(pad, pillY, pad + badgeW, pillY + pillH)
        fillPaint.color = COLOR_GREEN_BADGE_FILL
        canvas.drawRoundRect(scratchRect, pillH * HALF_F, pillH * HALF_F, fillPaint)
        strokePaint.strokeWidth = BORDER_STROKE_PX * scale
        strokePaint.color = COLOR_GREEN_ACCENT
        canvas.drawRoundRect(scratchRect, pillH * HALF_F, pillH * HALF_F, strokePaint)
        labelPaint.color = COLOR_TEXT_WHITE
        val textBase = pillY + pillH * HALF_F - (labelPaint.ascent() + labelPaint.descent()) * HALF_F
        canvas.drawText(modeLabel, pad + PILL_HPAD_PX * scale, textBase, labelPaint)

        resolved.primaryLabel?.takeIf(String::isNotBlank)?.let { mediaText ->
            val mediaLeft = scratchRect.right + GAP_PX * scale
            val maxMediaW = (w - mediaLeft - pad).coerceAtLeast(0f)
            val rawW = labelPaint.measureText(mediaText) + PILL_HPAD_PX * 2f * scale
            if (maxMediaW > pillH * 2f) {
                scratchRect.set(mediaLeft, pillY, mediaLeft + min(rawW, maxMediaW), pillY + pillH)
                fillPaint.color = COLOR_CARD_DARK
                canvas.drawRoundRect(scratchRect, pillH * HALF_F, pillH * HALF_F, fillPaint)
                canvas.drawText(mediaText, mediaLeft + PILL_HPAD_PX * scale, textBase, labelPaint)
            }
        }

        labelPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        labelPaint.color = COLOR_TEXT_SUBTLE
        val durSec = (activeAnalytics?.totalDurationUs ?: totalDurationUs) / MICROS_PER_SECOND
        val scopeLabel = if (highlightRange) "Selected range" else "Full trip"
        val altLabel = activeAnalytics?.elevation?.source?.label ?: "Telemetry"
        val sub = "$scopeLabel · ${formatClockSec(durSec)} · Altitude: $altLabel"
        canvas.drawText(sub, pad, pillY + pillH + SUBTITLE_OFFSET_PX * scale, labelPaint)
    }

    private fun drawBottomMetricsAndTimeline(
        canvas: Canvas,
        w: Float,
        h: Float,
        scale: Float,
        tripTimeUs: Long,
    ) {
        val pad = OUTER_PAD_PX * scale
        val gap = GAP_PX * scale
        val timelineH = TIMELINE_CARD_H_PX * scale
        val timelineTop = h - pad - timelineH
        drawTimelineCard(canvas, pad, timelineTop, w - pad * 2f, timelineH, scale, tripTimeUs)

        val analytics = activeAnalytics ?: return
        var cursorBottom = timelineTop - gap
        val chips = resolveSecondaryChips(analytics)
        if (chips.isNotEmpty()) {
            val stripH = MOTO_CHIP_H_PX * scale
            drawSecondaryChipStrip(canvas, pad, cursorBottom - stripH, w - pad * 2f, stripH, scale, chips)
            cursorBottom -= (stripH + gap)
        }
        val rows = resolvePrimaryRows()
        val tileH = STAT_TILE_H_PX * scale
        val rowWidth = w - pad * 2f
        for (rowIdx in rows.indices.reversed()) {
            val rowTop = cursorBottom - tileH
            drawPrimaryStatRow(canvas, pad, rowTop, rowWidth, tileH, gap, scale, rows[rowIdx], analytics)
            cursorBottom = rowTop - gap
        }
    }

    private fun resolvePrimaryRows(): List<List<SummaryStatMetric>> {
        val normalized = TripSummaryConfig.normalizeSlots(
            config.primaryMetrics,
            TripSummaryConfig.PRIMARY_SLOT_COUNT,
            TripSummaryConfig.DEFAULT_PRIMARY_METRICS,
        )
        val r1 = normalized.subList(0, PRIMARY_ROW_COLS).filter { it != SummaryStatMetric.NONE }
        val r2 = normalized.subList(PRIMARY_ROW_COLS, TripSummaryConfig.PRIMARY_SLOT_COUNT)
            .filter { it != SummaryStatMetric.NONE }
        return listOf(r1, r2).filter { it.isNotEmpty() }
    }

    private fun resolveSecondaryChips(analytics: TripAnalytics): List<Pair<String, String>> {
        val normalized = TripSummaryConfig.normalizeSlots(
            config.secondaryMetrics,
            TripSummaryConfig.SECONDARY_SLOT_COUNT,
            TripSummaryConfig.DEFAULT_SECONDARY_METRICS,
        )
        return normalized.mapIndexedNotNull { idx, metric ->
            if (metric == SummaryStatMetric.NONE) {
                null
            } else {
                val stat = metric.format(analytics)
                val isDefaultSlot = metric == TripSummaryConfig.DEFAULT_SECONDARY_METRICS.getOrNull(idx)
                if (stat.hasData || !isDefaultSlot) stat.label to stat.compactValue else null
            }
        }
    }

    @Suppress("LongParameterList") // renders one row (1 or 2 columns) of primary jog-tracker stat tiles
    private fun drawPrimaryStatRow(
        canvas: Canvas,
        pad: Float,
        rowTop: Float,
        rowWidth: Float,
        tileH: Float,
        gap: Float,
        scale: Float,
        rowMetrics: List<SummaryStatMetric>,
        analytics: TripAnalytics,
    ) {
        if (rowMetrics.size == 1) {
            val stat = rowMetrics[0].format(analytics)
            drawStatTile(
                canvas,
                RectF(pad, rowTop, pad + rowWidth, rowTop + tileH),
                scale,
                stat.label,
                stat.value,
                stat.subtitle,
            )
        } else if (rowMetrics.size >= 2) {
            val colW = (rowWidth - gap) * HALF_F
            val s0 = rowMetrics[0].format(analytics)
            val s1 = rowMetrics[1].format(analytics)
            drawStatTile(
                canvas,
                RectF(pad, rowTop, pad + colW, rowTop + tileH),
                scale,
                s0.label,
                s0.value,
                s0.subtitle,
            )
            drawStatTile(
                canvas,
                RectF(pad + colW + gap, rowTop, pad + rowWidth, rowTop + tileH),
                scale,
                s1.label,
                s1.value,
                s1.subtitle,
            )
        }
    }

    @Suppress("LongParameterList") // draws one rounded translucent jog-tracker metric tile
    private fun drawStatTile(
        canvas: Canvas,
        rect: RectF,
        scale: Float,
        title: String,
        value: String,
        subtitle: String,
    ) {
        val radius = CARD_CORNER_PX * scale
        fillPaint.color = COLOR_CARD_DARK
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        strokePaint.strokeWidth = BORDER_STROKE_PX * scale
        strokePaint.color = COLOR_CARD_BORDER
        canvas.drawRoundRect(rect, radius, radius, strokePaint)

        val x = rect.left + TILE_INSET_PX * scale
        labelPaint.textSize = SMALL_TEXT_PX * scale
        labelPaint.color = COLOR_TEXT_SUBTLE
        canvas.drawText(title, x, rect.top + TILE_LABEL_Y_PX * scale, labelPaint)

        monoBoldPaint.textSize = VALUE_TEXT_PX * scale
        monoBoldPaint.color = COLOR_TEXT_WHITE
        canvas.drawText(value, x, rect.top + TILE_VALUE_Y_PX * scale, monoBoldPaint)

        monoBoldPaint.textSize = SMALL_TEXT_PX * scale
        monoBoldPaint.color = COLOR_TEXT_SUBTLE
        canvas.drawText(subtitle, x, rect.top + TILE_SUB_Y_PX * scale, monoBoldPaint)
    }

    @Suppress("LongParameterList") // draws secondary compact summary chip row
    private fun drawSecondaryChipStrip(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        scale: Float,
        chips: List<Pair<String, String>>,
    ) {
        if (chips.isEmpty()) return

        val gap = GAP_PX * scale
        val chipW = (width - gap * (chips.size - 1)) / chips.size.toFloat()
        val rad = SMALL_CORNER_PX * scale
        chips.forEachIndexed { idx, (k, v) ->
            val cl = left + idx * (chipW + gap)
            scratchRect.set(cl, top, cl + chipW, top + height)
            fillPaint.color = COLOR_CARD_DARK
            canvas.drawRoundRect(scratchRect, rad, rad, fillPaint)
            strokePaint.strokeWidth = BORDER_STROKE_PX * scale
            strokePaint.color = COLOR_CARD_BORDER
            canvas.drawRoundRect(scratchRect, rad, rad, strokePaint)

            labelPaint.textSize = SMALL_TEXT_PX * scale
            labelPaint.color = COLOR_TEXT_SUBTLE
            val baseY = top + height * HALF_F - (labelPaint.ascent() + labelPaint.descent()) * HALF_F
            canvas.drawText(k, cl + TILE_INSET_PX * scale, baseY, labelPaint)

            monoBoldPaint.textSize = SMALL_TEXT_PX * scale
            monoBoldPaint.color = COLOR_TEXT_WHITE
            val vw = monoBoldPaint.measureText(v)
            canvas.drawText(v, cl + chipW - TILE_INSET_PX * scale - vw, baseY, monoBoldPaint)
        }
    }

    @Suppress("LongParameterList") // draws animated timeline card with instant readout, curves, and playhead
    private fun drawTimelineCard(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        height: Float,
        scale: Float,
        tripTimeUs: Long,
    ) {
        val rad = CARD_CORNER_PX * scale
        scratchRect.set(left, top, left + width, top + height)
        fillPaint.color = COLOR_TIMELINE_DARK
        canvas.drawRoundRect(scratchRect, rad, rad, fillPaint)
        strokePaint.strokeWidth = BORDER_STROKE_PX * scale
        strokePaint.color = COLOR_CARD_BORDER
        canvas.drawRoundRect(scratchRect, rad, rad, strokePaint)

        val inset = TILE_INSET_PX * scale
        val sample = if (timeline != null && activeAnalytics != null) {
            TripSummaryEngine.sampleAt(timeline, activeAnalytics.elevation, tripTimeUs)
        } else {
            null
        }
        val readout = buildInstantReadout(tripTimeUs, sample)
        monoBoldPaint.textSize = READOUT_TEXT_PX * scale
        monoBoldPaint.color = COLOR_TEXT_WHITE
        canvas.drawText(readout, left + inset, top + TIMELINE_HEADER_Y_PX * scale, monoBoldPaint)

        val plotLeft = left + inset
        val plotW = (width - inset * 2f).coerceAtLeast(MIN_PLOT_W_PX)
        val plotTop = top + TIMELINE_PLOT_TOP_PX * scale
        val plotH = (height - TIMELINE_PLOT_TOP_PX * scale - inset).coerceAtLeast(MIN_PLOT_W_PX)
        val plotRect = RectF(plotLeft, plotTop, plotLeft + plotW, plotTop + plotH)
        drawTimelineCurvesAndPlayhead(canvas, plotRect, scale, tripTimeUs)
    }

    private fun drawTimelineCurvesAndPlayhead(
        canvas: Canvas,
        plot: RectF,
        scale: Float,
        tripTimeUs: Long,
    ) {
        val safeDur = totalDurationUs.coerceAtLeast(1L).toFloat()
        val chartH = plot.height() * CHART_FRAC
        val chartBottom = plot.top + chartH
        val stripTop = plot.top + plot.height() * STRIP_TOP_FRAC
        val stripH = (plot.bottom - stripTop).coerceAtLeast(MIN_STRIP_PX)

        val rsX = plot.left + (rangeStartUs.toFloat() / safeDur).coerceIn(0f, 1f) * plot.width()
        val reX = plot.left + (rangeEndUs.toFloat() / safeDur).coerceIn(0f, 1f) * plot.width()
        fillPaint.color = if (highlightRange) COLOR_RANGE_ACTIVE else COLOR_RANGE_IDLE
        canvas.drawRect(rsX, plot.top, max(rsX + MIN_STRIP_PX, reX), chartBottom, fillPaint)

        plotAltitudeAndSpeed(canvas, plot.left, plot.top, plot.width(), chartH, safeDur, scale)
        plotMediaStrip(canvas, RectF(plot.left, stripTop, plot.right, stripTop + stripH), safeDur)

        val playX = plot.left + (tripTimeUs.toFloat() / safeDur).coerceIn(0f, 1f) * plot.width()
        strokePaint.strokeWidth = PLAYHEAD_STROKE_PX * scale
        strokePaint.color = COLOR_TEXT_WHITE
        canvas.drawLine(playX, plot.top, playX, plot.bottom, strokePaint)
    }

    @Suppress("LongParameterList") // plots normalized altitude area and speed curve onto timeline canvas
    private fun plotAltitudeAndSpeed(
        canvas: Canvas,
        left: Float,
        top: Float,
        width: Float,
        chartH: Float,
        safeDur: Float,
        scale: Float,
    ) {
        if (fullChartPoints.size < 2) return
        val alts = fullChartPoints.mapNotNull { it.altitudeM }
        if (alts.size >= 2) {
            val minA = alts.min()
            val spanA = (alts.max() - minA).coerceAtLeast(MIN_ALT_SPAN_M)
            curveAreaPath.reset()
            curveLinePath.reset()
            var started = false
            for (pt in fullChartPoints) {
                val a = pt.altitudeM ?: continue
                val x = left + (pt.tUs.toFloat() / safeDur).coerceIn(0f, 1f) * width
                val norm = ((a - minA) / spanA).toFloat().coerceIn(0f, 1f)
                val y = top + chartH - (norm * chartH * PLOT_SCALE + chartH * PLOT_BASE)
                if (!started) {
                    curveAreaPath.moveTo(x, top + chartH)
                    curveAreaPath.lineTo(x, y)
                    curveLinePath.moveTo(x, y)
                    started = true
                } else {
                    curveAreaPath.lineTo(x, y)
                    curveLinePath.lineTo(x, y)
                }
            }
            curveAreaPath.lineTo(left + width, top + chartH)
            curveAreaPath.close()
            fillPaint.color = COLOR_ALT_AREA
            canvas.drawPath(curveAreaPath, fillPaint)
            strokePaint.strokeWidth = ALT_STROKE_PX * scale
            strokePaint.color = COLOR_GREEN_ACCENT
            canvas.drawPath(curveLinePath, strokePaint)
        }

        val maxSpd = (fullChartPoints.mapNotNull { it.effectiveSpeedKmh }.maxOrNull() ?: DEFAULT_MAX_SPD)
            .coerceAtLeast(MIN_MAX_SPD)
        curveLinePath.reset()
        var spdStarted = false
        for (pt in fullChartPoints) {
            val spd = pt.effectiveSpeedKmh ?: continue
            val x = left + (pt.tUs.toFloat() / safeDur).coerceIn(0f, 1f) * width
            val norm = (spd / maxSpd).toFloat().coerceIn(0f, 1f)
            val y = top + chartH - (norm * chartH * PLOT_SCALE + chartH * PLOT_BASE)
            if (!spdStarted) {
                curveLinePath.moveTo(x, y)
                spdStarted = true
            } else {
                curveLinePath.lineTo(x, y)
            }
        }
        if (spdStarted) {
            strokePaint.strokeWidth = SPEED_STROKE_PX * scale
            strokePaint.color = COLOR_BLUE_PRIMARY
            canvas.drawPath(curveLinePath, strokePaint)
        }
    }

    private fun plotMediaStrip(
        canvas: Canvas,
        strip: RectF,
        safeDur: Float,
    ) {
        fillPaint.color = if (config.wholeTripPhotoPath != null) COLOR_STRIP_HAS_BG else COLOR_STRIP_EMPTY
        canvas.drawRect(strip, fillPaint)
        val stripH = strip.height()
        for (item in config.items) {
            if (item.placement == SummaryPlacementKind.RANGE) {
                val sx = strip.left + (item.startUs.toFloat() / safeDur).coerceIn(0f, 1f) * strip.width()
                val ex = strip.left + (item.endUs.toFloat() / safeDur).coerceIn(0f, 1f) * strip.width()
                fillPaint.color = if (item.kind == SummaryMediaKind.VIDEO) COLOR_VIDEO_SPAN else COLOR_GREEN_ACCENT
                canvas.drawRect(sx, strip.top + 1f, max(sx + MIN_STRIP_PX, ex), strip.bottom - 1f, fillPaint)
            } else {
                val px = strip.left + (item.atUs.toFloat() / safeDur).coerceIn(0f, 1f) * strip.width()
                val dotRad = (stripH * PIN_RAD_FRAC).coerceAtLeast(MIN_PIN_PX)
                fillPaint.color = COLOR_GREEN_ACCENT
                canvas.drawCircle(px, strip.top + stripH * HALF_F, dotRad, fillPaint)
            }
        }
    }

    private fun loadCachedPhoto(relativePath: String): Bitmap? {
        val cached = photoCache[relativePath]
        if (cached != null) return cached
        val decoded = decodeBoundedBitmap(File(files.dir, relativePath))
        if (decoded != null) {
            if (photoCache.size >= PHOTO_CACHE_CAP) {
                photoCache.entries.firstOrNull()?.let { photoCache.remove(it.key) }
            }
            photoCache[relativePath] = decoded
        }
        return decoded
    }

    private fun decodeVideoFrame(relativePath: String, seekUs: Long): Bitmap? = runCatching {
        val file = File(files.dir, relativePath)
        if (!file.isFile) return null
        val retriever = retrievers.getOrPut(relativePath) {
            MediaMetadataRetriever().apply { setDataSource(file.absolutePath) }
        }
        val mode = if (fastVideoSyncSeek) {
            MediaMetadataRetriever.OPTION_CLOSEST_SYNC
        } else {
            MediaMetadataRetriever.OPTION_CLOSEST
        }
        retriever.getFrameAtTime(seekUs.coerceAtLeast(0L), mode)
            ?: retriever.getFrameAtTime(seekUs.coerceAtLeast(0L), MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    }.getOrNull()

    override fun close() {
        retrievers.values.forEach { r -> runCatching { r.release() } }
        retrievers.clear()
        photoCache.clear()
    }

    private companion object {
        const val PHOTO_CACHE_CAP = 6
        const val LOAD_FACTOR = 0.75f
        const val MAX_DECODE_DIM = 1920
        const val MIN_CANVAS_PX = 64f
        const val REF_SHORT_SIDE_PX = 1080f
        const val HALF_F = 0.5f
        const val MAP_BG_OPACITY = 0.9f
        const val BYTE_MAX = 255
        const val MIN_VISIBLE_ALPHA = 0.01f

        const val SCRIM_TOP_FACTOR = 0.76f
        const val SCRIM_MID_FACTOR = 0.54f
        const val SCRIM_BOT_FACTOR = 1.05f
        const val SCRIM_MID_STOP = 0.45f
        const val MAX_SCRIM_ALPHA = 0.95f
        const val MAX_SCRIM_BOT_ALPHA = 0.98f

        const val INSET_ASPECT = 1.55f
        const val MIN_INSET_W_PX = 240f
        const val INSET_MARGIN_PX = 32f
        const val OUTER_PAD_PX = 36f
        const val GAP_PX = 16f
        const val CARD_CORNER_PX = 26f
        const val SMALL_CORNER_PX = 18f
        const val BORDER_STROKE_PX = 2f

        const val PILL_HEIGHT_PX = 48f
        const val PILL_HPAD_PX = 20f
        const val SUBTITLE_OFFSET_PX = 34f
        const val SMALL_TEXT_PX = 24f
        const val READOUT_TEXT_PX = 26f
        const val VALUE_TEXT_PX = 40f

        const val STAT_TILE_H_PX = 132f
        const val PRIMARY_ROW_COLS = 2
        const val TILE_INSET_PX = 22f
        const val TILE_LABEL_Y_PX = 36f
        const val TILE_VALUE_Y_PX = 82f
        const val TILE_SUB_Y_PX = 114f
        const val MOTO_CHIP_H_PX = 58f
        const val MIN_BG_SAFE_TOP_FRAC = 0.06f
        const val MAX_BG_SAFE_TOP_FRAC = 0.36f
        const val MIN_BG_SAFE_SPAN_FRAC = 0.18f
        const val MAX_BG_SAFE_BOT_FRAC = 0.92f

        const val TIMELINE_CARD_H_PX = 216f
        const val TIMELINE_HEADER_Y_PX = 42f
        const val TIMELINE_PLOT_TOP_PX = 62f
        const val MIN_PLOT_W_PX = 16f
        const val CHART_FRAC = 0.74f
        const val STRIP_TOP_FRAC = 0.80f
        const val MIN_STRIP_PX = 4f
        const val PLOT_SCALE = 0.86f
        const val PLOT_BASE = 0.06f
        const val MIN_ALT_SPAN_M = 5.0
        const val DEFAULT_MAX_SPD = 60.0
        const val MIN_MAX_SPD = 10.0
        const val ALT_STROKE_PX = 3f
        const val SPEED_STROKE_PX = 4f
        const val PLAYHEAD_STROKE_PX = 4f
        const val PIN_RAD_FRAC = 0.32f
        const val MIN_PIN_PX = 4f

        const val MICROS_PER_SECOND = 1_000_000L
        const val SECONDS_PER_MIN = 60L
        const val SECONDS_PER_HOUR = 3_600L
        const val READOUT_PARTS_CAP = 4
        const val ALPHA_SHIFT = 24

        const val COLOR_BLACKOUT = 0xFF0A0B0D.toInt()
        const val COLOR_FALLBACK_TOP = 0xFF0F2347.toInt()
        const val COLOR_CARD_DARK = 0xA60A0B0D.toInt()
        const val COLOR_TIMELINE_DARK = 0xC80A0B0D.toInt()
        const val COLOR_CARD_BORDER = 0x38FFFFFF
        const val COLOR_TEXT_WHITE = 0xFFFFFFFF.toInt()
        const val COLOR_TEXT_SUBTLE = 0xCCE2E8F0.toInt()
        const val COLOR_BLUE_PRIMARY = 0xFF0052FF.toInt()
        const val COLOR_GREEN_ACCENT = 0xFF05B169.toInt()
        const val COLOR_GREEN_BADGE_FILL = 0x4005B169
        const val COLOR_VIDEO_SPAN = 0xFFA8B8CC.toInt()
        const val COLOR_ALT_AREA = 0x3305B169
        const val COLOR_RANGE_ACTIVE = 0x3805B169
        const val COLOR_RANGE_IDLE = 0x16FFFFFF
        const val COLOR_STRIP_HAS_BG = 0x2EFFFFFF
        const val COLOR_STRIP_EMPTY = 0x14FFFFFF
        const val RGB_BLACKOUT_MASK = 0x000A0B0D

        fun argbBlack(alpha: Int): Int = (alpha.coerceIn(0, BYTE_MAX) shl ALPHA_SHIFT) or RGB_BLACKOUT_MASK

        fun formatClockSec(totalSeconds: Long): String {
            val sec = totalSeconds.coerceAtLeast(0L)
            val h = sec / SECONDS_PER_HOUR
            val m = (sec % SECONDS_PER_HOUR) / SECONDS_PER_MIN
            val s = sec % SECONDS_PER_MIN
            return if (h > 0L) {
                String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.ROOT, "%02d:%02d", m, s)
            }
        }

        fun buildInstantReadout(tripTimeUs: Long, sample: SummaryInstantSample?): String {
            val parts = ArrayList<String>(READOUT_PARTS_CAP)
            parts += formatClockSec(tripTimeUs / MICROS_PER_SECOND)
            sample?.effectiveSpeedKmh?.let { parts += String.format(Locale.ROOT, "%.0f km/h", it) }
            sample?.altitudeM?.let { parts += String.format(Locale.ROOT, "%.0f m", it) }
            sample?.rpm?.takeIf { it > 0 }?.let { parts += "$it rpm" }
            return parts.joinToString(" · ")
        }

        fun decodeBoundedBitmap(file: File): Bitmap? = runCatching {
            if (!file.isFile) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth / sample > MAX_DECODE_DIM || bounds.outHeight / sample > MAX_DECODE_DIM) {
                sample *= 2
            }
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }
}
