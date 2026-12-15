package dev.tvsopen.trip

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import dev.tvsopen.protocol.Checksum
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.RoninU368Signals
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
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
class HudCanvasRendererTest {
    private val catalog = RoninU368Signals.catalog
    private val renderer = HudCanvasRenderer()

    private fun renderBitmap(layout: HudLayout, timeline: TripTimeline? = null, timeUs: Long = 0L): Bitmap {
        val bmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        renderer.render(
            canvas = Canvas(bmp),
            width = bmp.width,
            height = bmp.height,
            frame = HudFrame(catalog = catalog, layout = layout, timeline = timeline, journalTimeUs = timeUs),
        )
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

    private fun sampleTimeline(speedKmh: Int): TripTimeline {
        val header = JournalHeader("ronin_u368", catalog.id, catalog.revision, monoStartNs = 0L, wallStartMs = 0L)
        val frame = U368Fixture.speed.copyOf().also {
            it[2] = speedKmh.toByte()
            Checksum.apply(it)
        }
        val journal = Journal(
            header = header,
            records = listOf(LinkRecord(0, true), FrameRecord(1_000_000, frame), EndRecord(2_000_000)),
            complete = true,
            skippedLines = 0,
        )
        return TripTimeline.build(journal, catalog)
    }

    @Test
    fun `value gauge and indicator widgets render within their placed region`() {
        val layout = HudLayout(
            widgets = listOf(
                HudWidget("v", "u368.10.speed", Presentation.VALUE, 0.20f, 0.25f, 0.30f, 0.30f, layerOrder = 0),
                HudWidget("g", "u368.10.rpm", Presentation.GAUGE, 0.20f, 0.72f, 0.30f, 0.40f, layerOrder = 1),
                HudWidget("i", "u368.11.neutral", Presentation.INDICATOR, 0.78f, 0.25f, 0.30f, 0.24f, layerOrder = 2),
            ),
        )
        val bmp = renderBitmap(layout, sampleTimeline(speedKmh = 68), timeUs = 1_500_000L)

        // All three widget quadrants have painted pixels; unoccupied bottom-right quadrant stays transparent.
        assertTrue(nonTransparentCount(bmp, 20, 20, 230, 140) > 1_000)
        assertTrue(nonTransparentCount(bmp, 20, 190, 230, 340) > 1_000)
        assertTrue(nonTransparentCount(bmp, 400, 20, 610, 140) > 1_000)
        assertEquals(0, nonTransparentCount(bmp, 420, 220, 635, 355))
    }

    @Test
    fun `opacity scales rendered alpha and zero opacity draws nothing`() {
        val full = HudLayout(
            widgets = listOf(HudWidget("w", "u368.10.speed", Presentation.VALUE, 0.5f, 0.5f, 0.4f, 0.4f, opacity = 1f)),
        )
        val half = full.updateWidget("w") { it.copy(opacity = 0.4f) }
        val hidden = full.updateWidget("w") { it.copy(opacity = 0f) }

        val fullBmp = renderBitmap(full)
        val halfBmp = renderBitmap(half)
        val hiddenBmp = renderBitmap(hidden)

        val fullAlpha = Color.alpha(fullBmp.getPixel(320, 180))
        val halfAlpha = Color.alpha(halfBmp.getPixel(320, 180))
        assertTrue("full alpha=$fullAlpha > half alpha=$halfAlpha", fullAlpha > halfAlpha && halfAlpha > 0)
        assertEquals(0, nonTransparentCount(hiddenBmp))
    }

    @Test
    fun `rotation turns a wide bar into a tall bar around its center`() {
        val unrotated = HudLayout(
            widgets = listOf(HudWidget("w", "u368.10.speed", Presentation.VALUE, 0.5f, 0.5f, 0.40f, 0.14f)),
        )
        val rotated = unrotated.updateWidget("w") { it.copy(rotationDegrees = 90f) }

        val unrotBmp = renderBitmap(unrotated)
        val rotBmp = renderBitmap(rotated)

        // (320 + 100, 180) is inside the 256 px wide unrotated bar, outside the 50 px wide 90-deg bar.
        assertTrue(Color.alpha(unrotBmp.getPixel(420, 180)) > 0)
        assertEquals(0, Color.alpha(rotBmp.getPixel(420, 180)))
        // (320, 180 + 90) is outside the 50 px tall unrotated bar, inside the 256 px tall 90-deg bar.
        assertEquals(0, Color.alpha(unrotBmp.getPixel(320, 270)))
        assertTrue(Color.alpha(rotBmp.getPixel(320, 270)) > 0)
    }

    @Test
    fun `missing value hides widget when configured to hide and shows card when configured to dash`() {
        val dashLayout = HudLayout(
            widgets = listOf(
                HudWidget(
                    id = "w",
                    signalId = "u368.10.speed",
                    presentation = Presentation.VALUE,
                    centerX = 0.5f,
                    centerY = 0.5f,
                    width = 0.4f,
                    height = 0.3f,
                    whenMissing = MissingValueBehavior.DASH,
                ),
            ),
        )
        val hideLayout = dashLayout.updateWidget("w") { it.copy(whenMissing = MissingValueBehavior.HIDE) }
        val timeline = sampleTimeline(speedKmh = 42)

        // Before the first sample at 1_000_000 us: DASH renders, HIDE skips.
        assertTrue(nonTransparentCount(renderBitmap(dashLayout, timeline, timeUs = 500_000L)) > 1_000)
        assertEquals(0, nonTransparentCount(renderBitmap(hideLayout, timeline, timeUs = 500_000L)))
        // Once the sample arrives at 1_000_000 us: HIDE renders too.
        assertFalse(nonTransparentCount(renderBitmap(hideLayout, timeline, timeUs = 1_000_000L)) == 0)
    }
}
