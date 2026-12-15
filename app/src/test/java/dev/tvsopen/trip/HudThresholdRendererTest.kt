package dev.tvsopen.trip

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import dev.tvsopen.protocol.Checksum
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.RoninU368Signals
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.w3c.dom.Element

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK])
class HudThresholdRendererTest {
    private val catalog = RoninU368Signals.catalog
    private val renderer = HudCanvasRenderer()
    private val speed = requireNotNull(catalog.signal("u368.10.speed"))
    private val engineTemp = requireNotNull(catalog.signal("u368.18.engine_temp"))
    private val shiftIndication = requireNotNull(catalog.signal("u368.11.shift_indication"))

    @Test
    fun `chevron indicator SVG assets match embedded 24x24 even-odd glyph paths`() {
        val dir = listOf(
            File("src/main/assets/${HudThresholdRenderer.ASSET_DIR}"),
            File("app/src/main/assets/${HudThresholdRenderer.ASSET_DIR}"),
        ).first { it.isDirectory }
        val factory = DocumentBuilderFactory.newInstance()
        val backedGlyphs = HudThresholdGlyph.entries.filter { it.assetFile != null }
        assertEquals(2, backedGlyphs.size)

        for (glyph in backedGlyphs) {
            val file = File(dir, requireNotNull(glyph.assetFile))
            assertTrue("Missing ${file.path}", file.isFile)
            val root = factory.newDocumentBuilder().parse(file).documentElement
            assertEquals("0 0 24 24", root.getAttribute("viewBox"))
            val paths = root.getElementsByTagName("path")
            assertEquals(1, paths.length)
            val pathEl = paths.item(0) as Element
            assertEquals("evenodd", pathEl.getAttribute("fill-rule"))
            assertEquals(glyph.pathData, pathEl.getAttribute("d"))
        }
    }

    @Test
    fun `ternary light indicator lights green above neutral red below neutral and off at neutral`() {
        // engine_temp (5A 18 byte 8) has bias -40, so raw=30 -> -10 C, raw=40 -> 0 C, raw=65 -> +25 C.
        val layout = HudLayout(
            widgets = listOf(
                HudWidget(
                    id = "temp-ind",
                    signalId = engineTemp.id,
                    presentation = Presentation.THRESHOLD,
                    centerX = 0.5f,
                    centerY = 0.5f,
                    width = 0.35f,
                    height = 0.35f,
                    backgroundOpacity = 0f,
                    iconOffOpacity = 0f,
                    thresholdMode = ThresholdMode.TERNARY,
                    thresholdValue = 0.0,
                ),
            ),
        )
        // Equal to neutral (0.0 C) -> OFF (0 pixels when iconOffOpacity = 0f)
        assertEquals(0, nonTransparentCount(renderEngineTemp(layout, rawTempByte = 40)))
        // Missing sample -> OFF (never invents an active green or red reading)
        assertEquals(0, nonTransparentCount(renderBitmap(layout, timeline = null)))

        // Greater than neutral (+25 C > 0 C) -> lights up in GREEN
        val highBmp = renderEngineTemp(layout, rawTempByte = 65)
        val highCenter = highBmp.getPixel(320, 180)
        assertEquals(255, Color.alpha(highCenter))
        assertTrue("expected green (G > R)", Color.green(highCenter) - Color.red(highCenter) > 100)

        // Lower than neutral (-10 C < 0 C) -> lights up in RED
        val lowBmp = renderEngineTemp(layout, rawTempByte = 30)
        val lowCenter = lowBmp.getPixel(320, 180)
        assertEquals(255, Color.alpha(lowCenter))
        assertTrue("expected red (R > G)", Color.red(lowCenter) - Color.green(lowCenter) > 100)

        // Modifying neutral value to +25.0 makes +25 C OFF and +10 C (raw=50) RED!
        val shiftedNeutral = layout.updateWidget("temp-ind") { it.copy(thresholdValue = 25.0) }
        assertEquals(0, nonTransparentCount(renderEngineTemp(shiftedNeutral, rawTempByte = 65)))
        val belowShifted = renderEngineTemp(shiftedNeutral, rawTempByte = 50).getPixel(320, 180)
        assertTrue(Color.red(belowShifted) - Color.green(belowShifted) > 100)
    }

    @Test
    fun `binary comparators evaluate greater lower and equal thresholds with custom light color`() {
        assertTrue(ThresholdComparator.GREATER.matches(61.0, 60.0))
        assertFalse(ThresholdComparator.GREATER.matches(60.0, 60.0))
        assertTrue(ThresholdComparator.GREATER_OR_EQUAL.matches(60.0, 60.0))
        assertTrue(ThresholdComparator.LESS.matches(59.0, 60.0))
        assertFalse(ThresholdComparator.LESS.matches(60.0, 60.0))
        assertTrue(ThresholdComparator.LESS_OR_EQUAL.matches(60.0, 60.0))
        assertTrue(ThresholdComparator.EQUAL.matches(60.0, 60.0))
        assertFalse(ThresholdComparator.EQUAL.matches(60.5, 60.0))

        val layout = HudLayout(
            widgets = listOf(
                HudWidget(
                    id = "spd-bin",
                    signalId = speed.id,
                    presentation = Presentation.THRESHOLD,
                    centerX = 0.5f,
                    centerY = 0.5f,
                    width = 0.35f,
                    height = 0.35f,
                    backgroundOpacity = 0f,
                    iconOffOpacity = 0f,
                    thresholdMode = ThresholdMode.BINARY,
                    thresholdComparator = ThresholdComparator.GREATER_OR_EQUAL,
                    thresholdValue = 80.0,
                    onColorArgb = HudBooleanIcons.COLOR_ON_CYAN,
                ),
            ),
        )
        assertEquals(0, nonTransparentCount(renderSpeed(layout, kmh = 79)))
        val litPx = renderSpeed(layout, kmh = 80).getPixel(320, 180)
        assertEquals(255, Color.alpha(litPx))
        assertTrue("expected chosen cyan color (B > R)", Color.blue(litPx) - Color.red(litPx) > 100)
    }

    @Test
    fun `shift indication defaults to chevron indicator and renders distinct up and down chevrons`() {
        val added = HudLayout().addWidget(shiftIndication, isPortrait = false, id = "shift")
        val shiftWidget = added.widget("shift")!!
        assertEquals(Presentation.THRESHOLD, shiftWidget.presentation)
        assertEquals(
            ResolvedThresholdVisual.CHEVRONS,
            shiftWidget.thresholdVisual.resolve(shiftIndication.id, shiftIndication.label),
        )

        // Neutral = 1.0: raw high-nibble 2 (> 1) -> Chevron UP (green), 0 (< 1) -> Chevron DOWN (red), 1 -> OFF.
        val layout = added.updateWidget("shift") {
            it.copy(
                centerX = 0.5f,
                centerY = 0.5f,
                width = 0.35f,
                height = 0.35f,
                backgroundOpacity = 0f,
                iconOffOpacity = 0f,
                thresholdValue = 1.0,
            )
        }
        assertEquals(0, nonTransparentCount(renderShift(layout, shiftNibble = 1)))

        val upBmp = renderShift(layout, shiftNibble = 2)
        val downBmp = renderShift(layout, shiftNibble = 0)
        assertTrue(countMatching(upBmp) { Color.green(it) - Color.red(it) > 100 } > 200)
        assertTrue(countMatching(downBmp) { Color.red(it) - Color.green(it) > 100 } > 200)
        assertFalse("Chevron UP and Chevron DOWN geometries must differ", sameAlphaMask(upBmp, downBmp))

        // Codec persistence preserves threshold fields across encode/decode.
        val decoded = requireNotNull(HudLayoutCodec.decode(HudLayoutCodec.encode(layout)))
        assertEquals(layout, decoded)
    }

    private fun renderBitmap(layout: HudLayout, timeline: TripTimeline?): Bitmap {
        val bmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        renderer.render(
            canvas = Canvas(bmp),
            width = bmp.width,
            height = bmp.height,
            frame = HudFrame(catalog = catalog, layout = layout, timeline = timeline, journalTimeUs = 1_500_000L),
        )
        return bmp
    }

    private fun renderSpeed(layout: HudLayout, kmh: Int): Bitmap {
        val frame = U368Fixture.speed.copyOf().also {
            it[2] = kmh.toByte()
            Checksum.apply(it)
        }
        return renderSingleFrame(layout, frame)
    }

    private fun renderEngineTemp(layout: HudLayout, rawTempByte: Int): Bitmap {
        val frame = U368Fixture.engine.copyOf().also {
            it[8] = rawTempByte.toByte()
            Checksum.apply(it)
        }
        return renderSingleFrame(layout, frame)
    }

    private fun renderShift(layout: HudLayout, shiftNibble: Int): Bitmap {
        val frame = U368Fixture.status.copyOf().also {
            val gearLowNibble = it[5].toInt() and 0x0F
            it[5] = (((shiftNibble and 0x0F) shl 4) or gearLowNibble).toByte()
            Checksum.apply(it)
        }
        return renderSingleFrame(layout, frame)
    }

    private fun renderSingleFrame(layout: HudLayout, plainFrame: ByteArray): Bitmap {
        val header = JournalHeader("ronin_u368", catalog.id, catalog.revision, monoStartNs = 0L, wallStartMs = 0L)
        val journal = Journal(
            header = header,
            records = listOf(LinkRecord(0, true), FrameRecord(1_000_000, plainFrame), EndRecord(2_000_000)),
            complete = true,
            skippedLines = 0,
        )
        return renderBitmap(layout, TripTimeline.build(journal, catalog))
    }

    private fun nonTransparentCount(bmp: Bitmap): Int = countMatching(bmp) { true }

    private fun countMatching(bmp: Bitmap, predicate: (Int) -> Boolean): Int {
        var count = 0
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                val px = bmp.getPixel(x, y)
                if (Color.alpha(px) > 0 && predicate(px)) count++
            }
        }
        return count
    }

    private fun sameAlphaMask(a: Bitmap, b: Bitmap): Boolean {
        for (y in 0 until a.height) {
            for (x in 0 until a.width) {
                if ((Color.alpha(a.getPixel(x, y)) > 0) != (Color.alpha(b.getPixel(x, y)) > 0)) return false
            }
        }
        return true
    }
}
