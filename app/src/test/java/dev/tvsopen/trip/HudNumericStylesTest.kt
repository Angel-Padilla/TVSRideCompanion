package dev.tvsopen.trip

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK])
class HudNumericStylesTest {
    private val gaugeRenderer = HudGaugeRenderer()
    private val barRenderer = HudBarRenderer()

    private fun sampleReading(fraction: Float?, valueText: String): FormattedHudReading =
        FormattedHudReading(
            label = "RPM",
            valueText = valueText,
            unitText = "rpm",
            hasValue = fraction != null,
            gaugeFraction = fraction,
            indicatorActive = null,
        )

    private fun renderCentered(canvasW: Int, canvasH: Int, drawBlock: (Canvas) -> Unit): Bitmap {
        val bmp = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(bmp)
        val save = canvas.save()
        canvas.translate(canvasW / 2f, canvasH / 2f)
        drawBlock(canvas)
        canvas.restoreToCount(save)
        return bmp
    }

    private fun nonTransparentCount(
        bmp: Bitmap,
        left: Int = 0,
        top: Int = 0,
        right: Int = bmp.width,
        bottom: Int = bmp.height,
    ): Int {
        var count = 0
        for (y in top until bottom) {
            for (x in left until right) {
                if (Color.alpha(bmp.getPixel(x, y)) > 0) count++
            }
        }
        return count
    }

    private fun countMatchingPixels(bmp: Bitmap, predicate: (Int) -> Boolean): Int {
        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return pixels.count { Color.alpha(it) > 0 && predicate(it) }
    }

    private fun bitmapsEqual(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        val pixelsA = IntArray(a.width * a.height)
        val pixelsB = IntArray(b.width * b.height)
        a.getPixels(pixelsA, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pixelsB, 0, b.width, 0, 0, b.width, b.height)
        return pixelsA.contentEquals(pixelsB)
    }

    private fun <S> assertPairwiseDistinct(renderedByStyle: Map<S, Bitmap>) {
        val entries = renderedByStyle.entries.toList()
        for (i in entries.indices) {
            for (j in i + 1 until entries.size) {
                assertFalse(
                    "${entries[i].key} and ${entries[j].key} produced identical bitmaps",
                    bitmapsEqual(entries[i].value, entries[j].value),
                )
            }
        }
    }

    @Test
    fun `every GaugeStyle renders missing zero mid and redline inside bounds and styles are pairwise distinct`() {
        val readings = listOf(
            sampleReading(null, HudValueFormatter.MISSING_TEXT),
            sampleReading(0f, "0"),
            sampleReading(0.5f, "5000"),
            sampleReading(0.92f, "9200"),
        )
        val canvasW = 360
        val canvasH = 300
        val widgetW = 220f
        val widgetH = 200f
        val left = ((canvasW - widgetW) / 2f).toInt()
        val top = ((canvasH - widgetH) / 2f).toInt()

        for (style in GaugeStyle.entries) {
            for (reading in readings) {
                val bmp = renderCentered(canvasW, canvasH) { canvas ->
                    gaugeRenderer.draw(canvas, widgetW, widgetH, reading, style)
                }
                val inside = nonTransparentCount(bmp, left, top, canvasW - left, canvasH - top)
                assertTrue("$style/${reading.valueText} inside=$inside", inside > 400)
                assertEquals("$style/${reading.valueText} leaked", inside, nonTransparentCount(bmp))
            }
        }

        // Dial missing reading omits needle deflection rather than inventing a 0 needle.
        val dialMissing = renderCentered(canvasW, canvasH) { canvas ->
            gaugeRenderer.draw(canvas, widgetW, widgetH, sampleReading(null, "—"), GaugeStyle.DIAL)
        }
        val dialZeroSameText = renderCentered(canvasW, canvasH) { canvas ->
            gaugeRenderer.draw(canvas, widgetW, widgetH, sampleReading(0f, "—"), GaugeStyle.DIAL)
        }
        assertFalse(bitmapsEqual(dialMissing, dialZeroSameText))

        val probeReading = sampleReading(0.6f, "6000")
        assertPairwiseDistinct(
            GaugeStyle.entries.associateWith { style ->
                renderCentered(canvasW, canvasH) { canvas ->
                    gaugeRenderer.draw(canvas, widgetW, widgetH, probeReading, style)
                }
            },
        )
    }

    @Test
    fun `every BarStyle renders missing zero mid and redline distinctly and switches accent to redline hue`() {
        val readings = listOf(
            sampleReading(null, HudValueFormatter.MISSING_TEXT),
            sampleReading(0f, "0"),
            sampleReading(0.5f, "5000"),
            sampleReading(0.92f, "9200"),
        )
        val canvasW = 400
        val canvasH = 200
        val widgetW = 280f
        val widgetH = 96f
        val left = ((canvasW - widgetW) / 2f).toInt()
        val top = ((canvasH - widgetH) / 2f).toInt()

        for (style in BarStyle.entries) {
            for (reading in readings) {
                val bmp = renderCentered(canvasW, canvasH) { canvas ->
                    barRenderer.draw(canvas, widgetW, widgetH, reading, style)
                }
                val inside = nonTransparentCount(bmp, left, top, canvasW - left, canvasH - top)
                assertTrue("$style/${reading.valueText} inside=$inside", inside > 400)
                assertEquals("$style/${reading.valueText} leaked", inside, nonTransparentCount(bmp))
            }

            val midBmp = renderCentered(canvasW, canvasH) { canvas ->
                barRenderer.draw(canvas, widgetW, widgetH, sampleReading(0.5f, "5000"), style)
            }
            val redlineBmp = renderCentered(canvasW, canvasH) { canvas ->
                barRenderer.draw(canvas, widgetW, widgetH, sampleReading(0.92f, "9200"), style)
            }
            val midAccentBlue = countMatchingPixels(midBmp) { Color.blue(it) - Color.red(it) > 80 }
            val midRed = countMatchingPixels(midBmp) { Color.red(it) > Color.blue(it) }
            val redlineRed = countMatchingPixels(redlineBmp) { Color.red(it) - Color.blue(it) > 80 }
            assertTrue("$style mid should paint accent blue (B > R), got $midAccentBlue", midAccentBlue > 50)
            assertEquals("$style mid should paint zero redline pixels", 0, midRed)
            assertTrue("$style redline should paint redline hue (R > B), got $redlineRed", redlineRed > 50)
        }

        val probeReading = sampleReading(0.6f, "6000")
        assertPairwiseDistinct(
            BarStyle.entries.associateWith { style ->
                renderCentered(canvasW, canvasH) { canvas ->
                    barRenderer.draw(canvas, widgetW, widgetH, probeReading, style)
                }
            },
        )
    }

    @Test
    fun `GaugeStyle and BarStyle fromIdOrName resolve case-insensitively and fall back safely`() {
        for (style in GaugeStyle.entries) {
            assertEquals(style, GaugeStyle.fromIdOrName(style.id))
            assertEquals(style, GaugeStyle.fromIdOrName(style.id.uppercase(Locale.ROOT)))
            assertEquals(style, GaugeStyle.fromIdOrName(style.name))
            assertEquals(style, GaugeStyle.fromIdOrName(style.name.lowercase(Locale.ROOT)))
            assertEquals(style, GaugeStyle.fromIdOrName("  ${style.id}  "))
        }
        assertEquals(GaugeStyle.ARC, GaugeStyle.fromIdOrName(null))
        assertEquals(GaugeStyle.ARC, GaugeStyle.fromIdOrName(""))
        assertEquals(GaugeStyle.ARC, GaugeStyle.fromIdOrName("future_v2_style"))

        for (style in BarStyle.entries) {
            assertEquals(style, BarStyle.fromIdOrName(style.id))
            assertEquals(style, BarStyle.fromIdOrName(style.id.uppercase(Locale.ROOT)))
            assertEquals(style, BarStyle.fromIdOrName(style.name))
            assertEquals(style, BarStyle.fromIdOrName(style.name.lowercase(Locale.ROOT)))
            assertEquals(style, BarStyle.fromIdOrName("  ${style.id}  "))
        }
        assertEquals(BarStyle.CONTINUOUS, BarStyle.fromIdOrName(null))
        assertEquals(BarStyle.CONTINUOUS, BarStyle.fromIdOrName(""))
        assertEquals(BarStyle.CONTINUOUS, BarStyle.fromIdOrName("future_v2_style"))
    }
}
