package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.PathParser
import java.io.StringReader
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/** Whether an imported SVG icon recolors with widget ON/OFF/text state or keeps its own fills. */
enum class HudSvgTintMode(val id: String) {
    STATE("state"),
    PRESERVE("preserve"),
    ;

    companion object {
        fun fromRaw(raw: String?): HudSvgTintMode =
            if (raw?.trim().equals(PRESERVE.id, ignoreCase = true)) PRESERVE else STATE
    }
}

/** One pre-parsed vector shape inside an imported [HudSvgAsset]. */
internal class HudSvgShape(
    val path: Path,
    val fillArgb: Int?,
    val strokeArgb: Int?,
    val strokeWidth: Float,
    val opacity: Float,
)

/**
 * Pre-parsed offline SVG vector graphic from an imported HUD Design Pack.
 *
 * Parses `<svg viewBox>`, `<g>`, `<path>`, `<rect>`, `<circle>`, `<ellipse>`,
 * `<line>`, `<polygon>`, and `<polyline>` once at pack-load time so per-frame
 * video and live-preview [draw] calls perform zero XML or string parsing.
 */
class HudSvgAsset internal constructor(
    val viewBoxLeft: Float,
    val viewBoxTop: Float,
    val viewBoxWidth: Float,
    val viewBoxHeight: Float,
    internal val shapes: List<HudSvgShape>,
) {
    val isEmpty: Boolean get() = shapes.isEmpty() || viewBoxWidth <= 0f || viewBoxHeight <= 0f

    @Suppress("LongParameterList") // zero-allocation draw using caller-owned Paint, Path, and Matrix scratch buffers
    internal fun draw(
        canvas: Canvas,
        bounds: RectF,
        tintMode: HudSvgTintMode,
        stateColorArgb: Int,
        alphaFraction: Float,
        fillPaint: Paint,
        strokePaint: Paint,
        scratchPath: Path,
        matrix: Matrix,
    ) {
        if (isEmpty || bounds.width() <= 0f || bounds.height() <= 0f) return
        val clampedAlpha = alphaFraction.coerceIn(0f, 1f)
        if (clampedAlpha <= 0f) return

        val scale = min(bounds.width() / viewBoxWidth, bounds.height() / viewBoxHeight)
        val renderedW = viewBoxWidth * scale
        val renderedH = viewBoxHeight * scale
        val dx = bounds.left + (bounds.width() - renderedW) * HALF - viewBoxLeft * scale
        val dy = bounds.top + (bounds.height() - renderedH) * HALF - viewBoxTop * scale
        matrix.setScale(scale, scale)
        matrix.postTranslate(dx, dy)

        for (shape in shapes) {
            val shapeAlpha = (clampedAlpha * shape.opacity).coerceIn(0f, 1f)
            scratchPath.reset()
            scratchPath.fillType = shape.path.fillType
            scratchPath.addPath(shape.path, matrix)
            scratchPath.fillType = shape.path.fillType

            val fillColor = resolveShapeColor(shape.fillArgb, tintMode, stateColorArgb, shapeAlpha)
            if (fillColor != null && (fillColor ushr ALPHA_SHIFT) != 0) {
                fillPaint.color = fillColor
                canvas.drawPath(scratchPath, fillPaint)
            }
            val strokeColor = resolveShapeColor(shape.strokeArgb, tintMode, stateColorArgb, shapeAlpha)
            if (strokeColor != null && shape.strokeWidth > 0f && (strokeColor ushr ALPHA_SHIFT) != 0) {
                strokePaint.strokeWidth = max(1f, shape.strokeWidth * scale)
                strokePaint.color = strokeColor
                canvas.drawPath(scratchPath, strokePaint)
            }
        }
    }

    private fun resolveShapeColor(
        intrinsicArgb: Int?,
        tintMode: HudSvgTintMode,
        stateColorArgb: Int,
        opacity: Float,
    ): Int? {
        if (intrinsicArgb == null) return null
        return if (tintMode == HudSvgTintMode.STATE) {
            val intrinsicAlpha = ((intrinsicArgb ushr ALPHA_SHIFT) and CHANNEL_MASK) / FULL_ALPHA_F
            HudCanvasRenderer.scaleColorAlpha(stateColorArgb, opacity * intrinsicAlpha)
        } else {
            HudCanvasRenderer.scaleColorAlpha(intrinsicArgb, opacity)
        }
    }

    private companion object {
        const val HALF = 0.5f
        const val ALPHA_SHIFT = 24
        const val CHANNEL_MASK = 0xFF
        const val FULL_ALPHA_F = 255f
    }
}

/** Pure offline XML pull parser turning standard SVG markup into [HudSvgAsset]. */
@Suppress("TooManyFunctions") // cohesive SVG element and color attribute parsers
internal object HudSvgParser {
    private const val DEFAULT_VIEWBOX_SIZE = 24f
    private const val FULL_ALPHA = 0xFF
    private const val ALPHA_SHIFT = 24
    private const val RED_SHIFT = 16
    private const val GREEN_SHIFT = 8
    private const val HEX_RADIX = 16
    private const val SHORT_RGB_LEN = 3
    private const val SHORT_ARGB_LEN = 4
    private const val RGB_LEN = 6
    private const val ARGB_LEN = 8
    private const val VIEWBOX_PARTS = 4
    private const val VB_WIDTH_IDX = 2
    private const val VB_HEIGHT_IDX = 3
    private const val HEX_DOUBLE_MULT = 17
    private const val COORD_PAIR_STEP = 2
    private val NUMBER_SPLIT = Regex("[\\s,]+")

    private val NAMED_COLORS = mapOf(
        "white" to 0xFFFFFFFF.toInt(),
        "black" to 0xFF000000.toInt(),
        "red" to 0xFFFF3B30.toInt(),
        "green" to 0xFF2ECC71.toInt(),
        "blue" to 0xFF4D88FF.toInt(),
        "cyan" to 0xFF00E5FF.toInt(),
        "yellow" to 0xFFFFD60A.toInt(),
        "orange" to 0xFFFF9F0A.toInt(),
        "amber" to 0xFFFFB020.toInt(),
        "gray" to 0xFF8E95A2.toInt(),
        "grey" to 0xFF8E95A2.toInt(),
        "currentcolor" to 0xFFFFFFFF.toInt(),
    )

    private data class GroupStyle(
        val fillRaw: String? = null,
        val strokeRaw: String? = null,
        val strokeWidth: Float = 0f,
        val fillRule: String? = null,
        val opacity: Float = 1f,
    )

    fun parse(svgText: String): HudSvgAsset? = runCatching {
        val parser = XmlPullParserFactory.newInstance().apply { isNamespaceAware = false }.newPullParser()
        parser.setInput(StringReader(svgText))

        var vbLeft = 0f
        var vbTop = 0f
        var vbWidth = DEFAULT_VIEWBOX_SIZE
        var vbHeight = DEFAULT_VIEWBOX_SIZE
        val styleStack = ArrayDeque<GroupStyle>()
        styleStack.addLast(GroupStyle())
        val shapes = ArrayList<HudSvgShape>()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                val tag = parser.name.lowercase(Locale.ROOT)
                val parent = styleStack.last()
                val merged = mergeStyle(parser, parent)
                styleStack.addLast(merged)
                if (tag == "svg") {
                    val vb = parseViewBox(parser)
                    vbLeft = vb[0]
                    vbTop = vb[1]
                    vbWidth = vb[VB_WIDTH_IDX]
                    vbHeight = vb[VB_HEIGHT_IDX]
                } else {
                    buildShapePath(tag, parser)?.let { path ->
                        path.fillType = resolveFillType(merged.fillRule)
                        val shape = createStyledShape(path, merged)
                        if (shape != null) shapes += shape
                    }
                }
            } else if (event == XmlPullParser.END_TAG && styleStack.size > 1) {
                styleStack.removeLast()
            }
            event = parser.next()
        }
        HudSvgAsset(vbLeft, vbTop, vbWidth, vbHeight, shapes).takeIf { !it.isEmpty }
    }.getOrNull()

    fun parseColorArgb(raw: String?): Int? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("none", ignoreCase = true) ||
            trimmed.equals("transparent", ignoreCase = true)
        ) {
            return null
        }
        return if (trimmed.startsWith("#")) {
            parseHexColor(trimmed.substring(1))
        } else {
            NAMED_COLORS[trimmed.lowercase(Locale.ROOT)]
        }
    }

    private fun parseHexColor(hex: String): Int? = when (hex.length) {
        SHORT_RGB_LEN -> expandShortHex(FULL_ALPHA.toString(HEX_RADIX)[0], hex[0], hex[1], hex[VB_WIDTH_IDX])
        SHORT_ARGB_LEN -> expandShortHex(hex[0], hex[1], hex[VB_WIDTH_IDX], hex[VB_HEIGHT_IDX])
        RGB_LEN -> hex.toLongOrNull(HEX_RADIX)?.let { ((FULL_ALPHA.toLong() shl ALPHA_SHIFT) or it).toInt() }
        ARGB_LEN -> hex.toLongOrNull(HEX_RADIX)?.toInt()
        else -> null
    }

    private fun expandShortHex(aCh: Char, rCh: Char, gCh: Char, bCh: Char): Int? = runCatching {
        val a = if (aCh == 'f' || aCh == 'F') FULL_ALPHA else aCh.digitToInt(HEX_RADIX) * HEX_DOUBLE_MULT
        val r = rCh.digitToInt(HEX_RADIX) * HEX_DOUBLE_MULT
        val g = gCh.digitToInt(HEX_RADIX) * HEX_DOUBLE_MULT
        val b = bCh.digitToInt(HEX_RADIX) * HEX_DOUBLE_MULT
        (a shl ALPHA_SHIFT) or (r shl RED_SHIFT) or (g shl GREEN_SHIFT) or b
    }.getOrNull()

    private fun mergeStyle(parser: XmlPullParser, parent: GroupStyle): GroupStyle {
        val inlineMap = parseInlineStyle(parser.getAttributeValue(null, "style"))
        val fill = parser.getAttributeValue(null, "fill") ?: inlineMap["fill"] ?: parent.fillRaw
        val stroke = parser.getAttributeValue(null, "stroke") ?: inlineMap["stroke"] ?: parent.strokeRaw
        val strokeW = (parser.getAttributeValue(null, "stroke-width") ?: inlineMap["stroke-width"])
            ?.let(::parseSvgLength) ?: parent.strokeWidth
        val rule = parser.getAttributeValue(null, "fill-rule") ?: inlineMap["fill-rule"] ?: parent.fillRule
        val localOpacity = (parser.getAttributeValue(null, "opacity") ?: inlineMap["opacity"])
            ?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 1f
        return GroupStyle(fill, stroke, strokeW, rule, (parent.opacity * localOpacity).coerceIn(0f, 1f))
    }

    private fun parseInlineStyle(styleAttr: String?): Map<String, String> {
        if (styleAttr.isNullOrBlank()) return emptyMap()
        val out = HashMap<String, String>()
        for (entry in styleAttr.split(';')) {
            val colon = entry.indexOf(':')
            if (colon > 0) {
                val key = entry.substring(0, colon).trim().lowercase(Locale.ROOT)
                val value = entry.substring(colon + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) out[key] = value
            }
        }
        return out
    }

    private fun createStyledShape(path: Path, style: GroupStyle): HudSvgShape? {
        val explicitNoFill = style.fillRaw?.trim()?.equals("none", ignoreCase = true) == true
        val fillArgb = when {
            explicitNoFill -> null
            style.fillRaw != null -> parseColorArgb(style.fillRaw)
            else -> 0xFFFFFFFF.toInt()
        }
        val strokeArgb = style.strokeRaw?.let(::parseColorArgb)
        return if (fillArgb == null && strokeArgb == null) {
            null
        } else {
            HudSvgShape(path, fillArgb, strokeArgb, style.strokeWidth, style.opacity)
        }
    }

    private fun parseViewBox(parser: XmlPullParser): FloatArray {
        val raw = parser.getAttributeValue(null, "viewBox")
            ?: parser.getAttributeValue(null, "viewbox")
        if (!raw.isNullOrBlank()) {
            val nums = raw.trim().split(NUMBER_SPLIT).mapNotNull { it.toFloatOrNull() }
            if (nums.size == VIEWBOX_PARTS && nums[VB_WIDTH_IDX] > 0f && nums[VB_HEIGHT_IDX] > 0f) {
                return floatArrayOf(nums[0], nums[1], nums[VB_WIDTH_IDX], nums[VB_HEIGHT_IDX])
            }
        }
        val w = parseSvgLength(parser.getAttributeValue(null, "width"))?.takeIf { it > 0f } ?: DEFAULT_VIEWBOX_SIZE
        val h = parseSvgLength(parser.getAttributeValue(null, "height"))?.takeIf { it > 0f } ?: DEFAULT_VIEWBOX_SIZE
        return floatArrayOf(0f, 0f, w, h)
    }

    private fun buildShapePath(tag: String, parser: XmlPullParser): Path? = when (tag) {
        "path" -> parser.getAttributeValue(null, "d")?.takeIf { it.isNotBlank() }
            ?.let { runCatching { PathParser.createPathFromPathData(it) }.getOrNull() }
        "rect" -> parseRectPath(parser)
        "circle" -> parseCirclePath(parser)
        "ellipse" -> parseEllipsePath(parser)
        "line" -> parseLinePath(parser)
        "polygon" -> parsePolyPath(parser, close = true)
        "polyline" -> parsePolyPath(parser, close = false)
        else -> null
    }

    private fun parseRectPath(parser: XmlPullParser): Path? {
        val w = attrFloat(parser, "width")?.takeIf { it > 0f }
        val h = attrFloat(parser, "height")?.takeIf { it > 0f }
        if (w == null || h == null) return null
        val x = attrFloat(parser, "x") ?: 0f
        val y = attrFloat(parser, "y") ?: 0f
        val rx = attrFloat(parser, "rx") ?: attrFloat(parser, "ry") ?: 0f
        val ry = attrFloat(parser, "ry") ?: rx
        return Path().apply {
            if (rx > 0f || ry > 0f) {
                addRoundRect(RectF(x, y, x + w, y + h), rx, ry, Path.Direction.CW)
            } else {
                addRect(x, y, x + w, y + h, Path.Direction.CW)
            }
        }
    }

    private fun parseCirclePath(parser: XmlPullParser): Path? {
        val r = attrFloat(parser, "r")?.takeIf { it > 0f } ?: return null
        val cx = attrFloat(parser, "cx") ?: 0f
        val cy = attrFloat(parser, "cy") ?: 0f
        return Path().apply { addCircle(cx, cy, r, Path.Direction.CW) }
    }

    private fun parseEllipsePath(parser: XmlPullParser): Path? {
        val rx = attrFloat(parser, "rx")?.takeIf { it > 0f }
        val ry = attrFloat(parser, "ry")?.takeIf { it > 0f }
        if (rx == null || ry == null) return null
        val cx = attrFloat(parser, "cx") ?: 0f
        val cy = attrFloat(parser, "cy") ?: 0f
        return Path().apply { addOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), Path.Direction.CW) }
    }

    private fun parseLinePath(parser: XmlPullParser): Path {
        val x1 = attrFloat(parser, "x1") ?: 0f
        val y1 = attrFloat(parser, "y1") ?: 0f
        val x2 = attrFloat(parser, "x2") ?: 0f
        val y2 = attrFloat(parser, "y2") ?: 0f
        return Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
    }

    private fun parsePolyPath(parser: XmlPullParser, close: Boolean): Path? {
        val coords = parser.getAttributeValue(null, "points")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.split(NUMBER_SPLIT)
            ?.mapNotNull { it.toFloatOrNull() }
            ?.takeIf { it.size >= VIEWBOX_PARTS }
            ?: return null
        return Path().apply {
            moveTo(coords[0], coords[1])
            var i = COORD_PAIR_STEP
            while (i + 1 < coords.size) {
                lineTo(coords[i], coords[i + 1])
                i += COORD_PAIR_STEP
            }
            if (close) close()
        }
    }

    private fun resolveFillType(fillRule: String?): Path.FillType =
        if (fillRule.equals("evenodd", ignoreCase = true)) Path.FillType.EVEN_ODD else Path.FillType.WINDING

    private fun attrFloat(parser: XmlPullParser, name: String): Float? =
        parseSvgLength(parser.getAttributeValue(null, name))

    private fun parseSvgLength(raw: String?): Float? =
        raw?.trim()?.removeSuffix("px")?.removeSuffix("pt")?.trim()?.toFloatOrNull()
}
