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
    fun `value gauge bar and icon widgets render within their placed region`() {
        val layout = HudLayout(
            widgets = listOf(
                HudWidget("v", "u368.10.speed", Presentation.VALUE, 0.20f, 0.25f, 0.30f, 0.30f, layerOrder = 0),
                HudWidget("g", "u368.10.rpm", Presentation.GAUGE, 0.20f, 0.72f, 0.30f, 0.40f, layerOrder = 1),
                HudWidget("i", "u368.11.neutral", Presentation.ICON, 0.78f, 0.25f, 0.30f, 0.24f, layerOrder = 2),
                HudWidget("b", "u368.10.throttle", Presentation.BAR, 0.78f, 0.52f, 0.30f, 0.18f, layerOrder = 3),
            ),
        )
        val bmp = renderBitmap(layout, sampleTimeline(speedKmh = 68), timeUs = 1_500_000L)

        // All four placed regions have painted pixels; unoccupied bottom-right corner stays transparent.
        assertTrue(nonTransparentCount(bmp, 20, 20, 230, 140) > 1_000)
        assertTrue(nonTransparentCount(bmp, 20, 190, 230, 340) > 1_000)
        assertTrue(nonTransparentCount(bmp, 400, 20, 610, 130) > 500)
        assertTrue(nonTransparentCount(bmp, 400, 155, 610, 220) > 500)
        assertEquals(0, nonTransparentCount(bmp, 420, 260, 635, 355))
    }

    @Test
    fun `zero background opacity vanishes card background while keeping foreground text and icon intact`() {
        val withBg = HudLayout(
            widgets = listOf(
                HudWidget(
                    id = "w",
                    signalId = "u368.10.speed",
                    presentation = Presentation.VALUE,
                    centerX = 0.5f,
                    centerY = 0.5f,
                    width = 0.4f,
                    height = 0.4f,
                    opacity = 1f,
                    backgroundOpacity = 1f,
                ),
            ),
        )
        val noBg = withBg.updateWidget("w") { it.copy(backgroundOpacity = 0f) }
        val timeline = sampleTimeline(speedKmh = 88)

        val bgBmp = renderBitmap(withBg, timeline, timeUs = 1_500_000L)
        val noBgBmp = renderBitmap(noBg, timeline, timeUs = 1_500_000L)

        // Inner card corner pixel (208, 124) has dark card fill when backgroundOpacity=1, transparent when 0.
        assertTrue(Color.alpha(bgBmp.getPixel(208, 124)) > 150)
        assertEquals(0, Color.alpha(noBgBmp.getPixel(208, 124)))
        // Foreground text/value pixels still render crisply at full 255 alpha!
        var fullOpaqueForeground = 0
        for (y in 110 until 250) {
            for (x in 190 until 450) {
                if (Color.alpha(noBgBmp.getPixel(x, y)) == 255) fullOpaqueForeground++
            }
        }
        assertTrue("foreground text stays 100% opaque ($fullOpaqueForeground px)", fullOpaqueForeground > 200)
    }

    @Test
    fun `boolean icon switches between off and on colors and ephemeral fades in and out in on color`() {
        val header = JournalHeader("ronin_u368", catalog.id, catalog.revision, monoStartNs = 0L, wallStartMs = 0L)
        fun turnFrame(on: Boolean) = U368Fixture.status.copyOf().also {
            val mask = 1 shl 1 // left_turn
            it[13] = if (on) ((it[13].toInt() or mask).toByte()) else ((it[13].toInt() and mask.inv()).toByte())
            Checksum.apply(it)
        }
        val journal = Journal(
            header = header,
            records = listOf(
                LinkRecord(0, true),
                FrameRecord(500_000, turnFrame(false)),
                FrameRecord(1_000_000, turnFrame(true)),
                FrameRecord(2_000_000, turnFrame(false)),
                EndRecord(3_000_000),
            ),
            complete = true,
            skippedLines = 0,
        )
        val timeline = TripTimeline.build(journal, catalog)

        val customOn = HudBooleanIcons.COLOR_ON_CYAN
        val customOff = HudBooleanIcons.COLOR_ON_RED
        val iconLayout = HudLayout(
            widgets = listOf(
                HudWidget(
                    id = "turn-icon",
                    signalId = "u368.11.left_turn",
                    presentation = Presentation.ICON,
                    centerX = 0.5f,
                    centerY = 0.5f,
                    width = 0.3f,
                    height = 0.3f,
                    backgroundOpacity = 0f,
                    onColorArgb = customOn,
                    offColorArgb = customOff,
                ),
            ),
        )
        val offPixel = renderBitmap(iconLayout, timeline, timeUs = 700_000L).getPixel(320, 180)
        val onPixel = renderBitmap(iconLayout, timeline, timeUs = 1_500_000L).getPixel(320, 180)
        assertTrue("OFF state uses custom red (R > B)", Color.red(offPixel) > Color.blue(offPixel))
        assertTrue("ON state uses custom cyan (B > R)", Color.blue(onPixel) > Color.red(onPixel))

        val ephLayout = iconLayout.updateWidget("turn-icon") {
            it.copy(presentation = Presentation.EPHEMERAL, onColorArgb = null, offColorArgb = null)
        }
        // Steady OFF -> completely invisible (0 painted pixels)
        assertEquals(0, nonTransparentCount(renderBitmap(ephLayout, timeline, timeUs = 700_000L)))
        // Mid fade-in at 1.1s -> partially transparent green pixels
        val midAlpha = Color.alpha(renderBitmap(ephLayout, timeline, timeUs = 1_100_000L).getPixel(320, 180))
        val fullPixel = renderBitmap(ephLayout, timeline, timeUs = 1_500_000L).getPixel(320, 180)
        assertTrue("midAlpha=$midAlpha in 30..225", midAlpha in 30..225)
        assertEquals(255, Color.alpha(fullPixel))
        assertTrue("Auto ON color for left_turn is green", Color.green(fullPixel) > Color.red(fullPixel))
        // After fade-out completes at 2.25s -> completely invisible again
        assertEquals(0, nonTransparentCount(renderBitmap(ephLayout, timeline, timeUs = 2_250_000L)))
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

    @Test
    fun `lost-frame corner warning mark renders even on vanished background and respects global toggle`() {
        val timeline = sampleTimeline(speedKmh = 64) // single sample at 1_000_000 us
        // Centered 256x144 widget at (192..448, 108..252) on 640x360 canvas, with 0% background opacity.
        val layoutOn = HudLayout(
            showLostFrameWarning = true,
            widgets = listOf(
                HudWidget(
                    id = "w",
                    signalId = "u368.10.speed",
                    presentation = Presentation.VALUE,
                    centerX = 0.5f,
                    centerY = 0.5f,
                    width = 0.4f,
                    height = 0.4f,
                    backgroundOpacity = 0f,
                ),
            ),
        )
        val layoutOff = layoutOn.withShowLostFrameWarning(false)

        // Fresh at 1.5s: top-right corner region (410..446, 110..146) has 0 pixels because BG is vanished.
        val freshBmp = renderBitmap(layoutOn, timeline, timeUs = 1_500_000L)
        assertEquals(0, nonTransparentCount(freshBmp, left = 410, top = 110, right = 446, bottom = 146))

        // Overdue at 5.0s (> 3.0s since last packet): value stays held AND amber corner mark appears!
        val staleBmpOn = renderBitmap(layoutOn, timeline, timeUs = 5_000_000L)
        val cornerPixels = nonTransparentCount(staleBmpOn, left = 410, top = 110, right = 446, bottom = 146)
        assertTrue("amber warning mark drawn in corner ($cornerPixels px)", cornerPixels > 40)

        // Flipping the single layout switch OFF hides the corner mark across elements while keeping the held value.
        val staleBmpOff = renderBitmap(layoutOff, timeline, timeUs = 5_000_000L)
        assertEquals(0, nonTransparentCount(staleBmpOff, left = 410, top = 110, right = 446, bottom = 146))
        assertTrue(nonTransparentCount(staleBmpOff, left = 192, top = 108, right = 448, bottom = 252) > 200)
    }

    @Test
    fun `boolean icon respects independent on and off opacities and invertBoolean flips on and off states`() {
        val header = JournalHeader("ronin_u368", catalog.id, catalog.revision, monoStartNs = 0L, wallStartMs = 0L)
        fun killFrame(bitHigh: Boolean) = U368Fixture.status.copyOf().also {
            val mask = 1 // byte 6 bit 0 is kill_switch (1 = run, 0 = kill)
            it[6] = if (bitHigh) ((it[6].toInt() or mask).toByte()) else ((it[6].toInt() and mask.inv()).toByte())
            Checksum.apply(it)
        }
        val journal = Journal(
            header = header,
            records = listOf(
                LinkRecord(0, true),
                FrameRecord(500_000, killFrame(true)), // normal RUN bit=1 -> inverted means OFF
                FrameRecord(1_500_000, killFrame(false)), // KILL bit=0 -> inverted means ON
                EndRecord(3_000_000),
            ),
            complete = true,
            skippedLines = 0,
        )
        val timeline = TripTimeline.build(journal, catalog)

        val invertedIconLayout = HudLayout(
            widgets = listOf(
                HudWidget(
                    id = "kill-icon",
                    signalId = "u368.11.kill_switch",
                    presentation = Presentation.ICON,
                    centerX = 0.5f,
                    centerY = 0.5f,
                    width = 0.3f,
                    height = 0.3f,
                    backgroundOpacity = 0f,
                    iconOnOpacity = 1f,
                    iconOffOpacity = 0.25f,
                    invertBoolean = true,
                    onColorArgb = HudBooleanIcons.COLOR_ON_RED,
                    offColorArgb = HudBooleanIcons.DEFAULT_OFF_ARGB,
                ),
            ),
        )
        // At 1.0s (bit=1, inverted -> OFF): drawn with Slate OFF color scaled to ~25% alpha (~64).
        val offBmp = renderBitmap(invertedIconLayout, timeline, timeUs = 1_000_000L)
        val maxOffAlpha = maxAlphaIn(offBmp)
        assertTrue("expected ~64 alpha in OFF state, got $maxOffAlpha", maxOffAlpha in 55..72)

        // At 2.0s (bit=0, inverted -> ON): drawn with full 100% alpha (255) in RED ON color.
        val onBmp = renderBitmap(invertedIconLayout, timeline, timeUs = 2_000_000L)
        assertEquals(255, maxAlphaIn(onBmp))

        // Setting iconOffOpacity = 0f completely hides the OFF icon while keeping ON at 100%.
        val ghostOffLayout = invertedIconLayout.updateWidget("kill-icon") { it.copy(iconOffOpacity = 0f) }
        assertEquals(0, nonTransparentCount(renderBitmap(ghostOffLayout, timeline, timeUs = 1_000_000L)))
        assertTrue(nonTransparentCount(renderBitmap(ghostOffLayout, timeline, timeUs = 2_000_000L)) > 400)
    }

    @Test
    fun `text and value colors and opacities apply independently across value gauge and bar widgets`() {
        val timeline = sampleTimeline(speedKmh = 88)
        val baseValueWidget = HudWidget(
            id = "spd",
            signalId = "u368.10.speed",
            presentation = Presentation.VALUE,
            centerX = 0.5f,
            centerY = 0.5f,
            width = 0.4f,
            height = 0.4f,
            backgroundOpacity = 0f,
            textColorArgb = HudBooleanIcons.COLOR_ON_GREEN,
            valueColorArgb = HudBooleanIcons.COLOR_ON_RED,
        )
        val bothVisible = renderBitmap(HudLayout(widgets = listOf(baseValueWidget)), timeline, timeUs = 1_500_000L)
        // Top half of centered card (y in 108..170) holds green label text; bottom half (y in 175..252) holds red value
        assertTrue(countMatching(bothVisible, top = 108, bottom = 170) { Color.green(it) - Color.red(it) > 80 } > 40)
        assertTrue(countMatching(bothVisible, top = 175, bottom = 252) { Color.red(it) - Color.green(it) > 80 } > 80)

        // Hiding text (textOpacity = 0f) removes top label & unit while keeping red value opaque!
        val valueOnly = renderBitmap(
            HudLayout(widgets = listOf(baseValueWidget.copy(textOpacity = 0f))),
            timeline,
            timeUs = 1_500_000L,
        )
        assertEquals(0, nonTransparentCount(valueOnly, left = 192, top = 108, right = 448, bottom = 165))
        assertTrue(countMatching(valueOnly, top = 175, bottom = 252) { Color.alpha(it) == 255 } > 80)

        // Hiding value (valueOpacity = 0f) keeps green top label while drawing zero red value pixels!
        val labelOnly = renderBitmap(
            HudLayout(widgets = listOf(baseValueWidget.copy(valueOpacity = 0f))),
            timeline,
            timeUs = 1_500_000L,
        )
        assertTrue(countMatching(labelOnly, top = 108, bottom = 170) { Color.green(it) - Color.red(it) > 80 } > 40)
        assertEquals(0, countMatching(labelOnly, top = 175, bottom = 252) { Color.red(it) - Color.green(it) > 80 })

        // Gauge and Bar widgets also honor custom valueColorArgb (e.g. Amber) and textOpacity = 0f.
        for (pres in listOf(Presentation.GAUGE, Presentation.BAR)) {
            val styled = baseValueWidget.copy(
                presentation = pres,
                textOpacity = 0f,
                valueColorArgb = HudBooleanIcons.COLOR_ON_AMBER,
                valueOpacity = 1f,
            )
            val bmp = renderBitmap(HudLayout(widgets = listOf(styled)), timeline, timeUs = 1_500_000L)
            assertTrue(
                "$pres should render amber value readout",
                countMatching(bmp, top = 108, bottom = 252) {
                    Color.red(it) > 200 && Color.green(it) in 120..190 && Color.blue(it) < 60
                } > 30,
            )
        }
    }

    @Test
    fun `gps speed widget renders even without a vehicle catalog`() {
        val header = JournalHeader("unknown", "", 0, monoStartNs = 0L, wallStartMs = 0L)
        val journal = Journal(
            header = header,
            records = listOf(
                LinkRecord(0, false),
                GpsRecord(1_000_000L, latitude = 19.4326, longitude = -99.1332, speedMps = 25.0f), // 90.0 km/h
                EndRecord(3_000_000L),
            ),
            complete = true,
            skippedLines = 0,
        )
        val timeline = TripTimeline.build(journal, catalog = null)
        val layout = HudLayout().addWidget(PhoneGpsSignals.gpsSpeed, isPortrait = false, id = "gps-spd")
        val bmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        renderer.render(
            canvas = Canvas(bmp),
            width = bmp.width,
            height = bmp.height,
            frame = HudFrame(catalog = null, layout = layout, timeline = timeline, journalTimeUs = 1_500_000L),
        )
        assertTrue(nonTransparentCount(bmp) > 1_000)
    }

    private fun maxAlphaIn(bmp: Bitmap): Int {
        var maxA = 0
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                val a = Color.alpha(bmp.getPixel(x, y))
                if (a > maxA) maxA = a
            }
        }
        return maxA
    }

    private fun countMatching(bmp: Bitmap, top: Int, bottom: Int, predicate: (Int) -> Boolean): Int {
        var matches = 0
        for (y in top until bottom) {
            for (x in 0 until bmp.width) {
                val px = bmp.getPixel(x, y)
                if (Color.alpha(px) > 0 && predicate(px)) matches++
            }
        }
        return matches
    }
}
