package dev.tvsopen.trip

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.RoninU368Signals
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK])
class HudDesignPackTest {
    private val tempDir: File = Files.createTempDirectory("hud-pack-test").toFile()

    @After
    fun cleanUp() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `sample template zip round-trips through store and cascades all four layout modes`() {
        val zipBytes = ByteArrayOutputStream().also(HudDesignPackTemplate::writeSampleZip).toByteArray()
        assertTrue(zipBytes.size > 1_000)

        val store = HudDesignPackStore(tempDir)
        val summary = store.importZip(ByteArrayInputStream(zipBytes))
        assertEquals("rally-cyber-sample", summary.id)
        assertEquals("Rally Cyber Sample", summary.name)
        assertEquals(listOf(summary), store.listSummaries())
        assertEquals(3, store.layoutPresets(isPortrait = false).single().widgets.size)

        val pack = requireNotNull(store.getPack("rally-cyber-sample"))
        val catalog = RoninU368Signals.catalog
        val speedStyle = pack.resolveStyle(requireNotNull(catalog.signal("u368.10.speed")), Presentation.VALUE)
        assertEquals(HudInnerLayoutMode.PERCENTAGE, speedStyle.layout?.mode)
        assertNotNull(speedStyle.icon)
        assertTrue(speedStyle.typefaces.label.uppercase)
        assertTrue(speedStyle.typefaces.value.syntheticItalicSkew != 0f)

        val rpmStyle = pack.resolveStyle(requireNotNull(catalog.signal("u368.10.rpm")), Presentation.VALUE)
        assertEquals(HudInnerLayoutMode.INLINE, rpmStyle.layout?.mode)
        assertEquals(HudSvgTintMode.PRESERVE, rpmStyle.icon?.tintMode)

        val tempStyle = pack.resolveStyle(requireNotNull(catalog.signal("u368.18.engine_temp")), Presentation.VALUE)
        assertEquals(HudInnerLayoutMode.TWO_COLUMN, tempStyle.layout?.mode)

        val gearStyle = pack.resolveStyle(requireNotNull(catalog.signal("u368.11.gear")), Presentation.VALUE)
        assertEquals(HudInnerLayoutMode.COLUMN, gearStyle.layout?.mode)

        val shiftStyle = pack.resolveStyle(
            requireNotNull(catalog.signal("u368.11.shift_indication")),
            Presentation.THRESHOLD,
        )
        assertNotNull(shiftStyle.iconOn)
        assertNotNull(shiftStyle.iconLow)
    }

    @Test
    fun `importer accepts folder-wrapped zip and rejects zip-slip path traversal`() {
        val store = HudDesignPackStore(tempDir)
        val wrappedZip = buildZip(
            "my-folder/manifest.json" to """
                {
                  "id": "scratched-pack",
                  "name": "Scratched Pack",
                  "icons": { "dot": "icons/dot.svg" },
                  "defaults": {
                    "typography": {
                      "value": { "bold": true, "italic": true, "scratched": true, "underline": true }
                    }
                  },
                  "elements": {
                    "u368.11.*_turn": { "iconOn": "dot", "onColor": "#00FFAA" }
                  }
                }
            """.trimIndent(),
            "my-folder/icons/dot.svg" to """<svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="8"/></svg>""",
        )
        val imported = store.importZip(ByteArrayInputStream(wrappedZip))
        assertEquals("scratched-pack", imported.id)

        val pack = requireNotNull(store.getPack("scratched-pack"))
        val leftTurn = requireNotNull(RoninU368Signals.catalog.signal("u368.11.left_turn"))
        val resolved = pack.resolveStyle(leftTurn, Presentation.ICON)
        assertNotNull(resolved.iconOn)
        assertTrue(resolved.typefaces.value.scratched)
        assertTrue(resolved.typefaces.value.underline)

        val evilZip = buildZip("../../escape.txt" to "nope")
        try {
            store.importZip(ByteArrayInputStream(evilZip))
            fail("Expected Zip-Slip archive to throw IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().contains("outside pack root"))
        }
    }

    @Test
    fun `pack granularity mixes layout pack per-widget pack override and default opt-out across presentations`() {
        val store = HudDesignPackStore(tempDir)
        val sampleBytes = ByteArrayOutputStream().also(HudDesignPackTemplate::writeSampleZip).toByteArray()
        store.importZip(ByteArrayInputStream(sampleBytes))

        val altZip = buildZip(
            "manifest.json" to """
                {
                  "id": "amber-alt",
                  "name": "Amber Alt",
                  "defaults": {
                    "card": { "fillColor": "#EB2A1400", "borderColor": "#FFFF9F0A" },
                    "typography": { "value": { "color": "#FFFF9F0A", "scratched": true } },
                    "gauge": { "accentColor": "#FFFF9F0A" },
                    "bar": { "accentColor": "#FFFF9F0A", "segmentCount": 10 }
                  }
                }
            """.trimIndent(),
        )
        store.importZip(ByteArrayInputStream(altZip))

        assertEquals("rally-cyber-sample", store.resolvePack("rally-cyber-sample", null)?.id)
        assertNull(store.resolvePack("rally-cyber-sample", "default"))
        assertEquals("amber-alt", store.resolvePack("rally-cyber-sample", "amber-alt")?.id)

        val catalog = RoninU368Signals.catalog
        val timeline = sampleTelemetryTimeline()
        val renderer = HudCanvasRenderer(designPackStore = store)

        val defaultLayout = buildMultiPresentationLayout(catalog)
        val packedLayout = defaultLayout.withDesignPack("rally-cyber-sample")
        val mixedLayout = packedLayout
            .updateWidget("w-speed") { it.copy(designPackId = "default") }
            .updateWidget("w-rpm-gauge") { it.copy(designPackId = "amber-alt") }

        val defaultBmp = render(renderer, defaultLayout, timeline)
        val packedBmp = render(renderer, packedLayout, timeline)
        val mixedBmp = render(renderer, mixedLayout, timeline)
        assertFalse(bitmapsEqual(defaultBmp, packedBmp))
        assertFalse(bitmapsEqual(packedBmp, mixedBmp))

        val roundTripped = requireNotNull(HudLayoutCodec.decode(HudLayoutCodec.encode(mixedLayout)))
        assertEquals(mixedLayout, roundTripped)
    }

    @Test
    fun `directional bars render distinctly across all four directions and three bar styles`() {
        val catalog = RoninU368Signals.catalog
        val timeline = sampleTelemetryTimeline()
        val renderer = HudCanvasRenderer()
        val engineTemp = requireNotNull(catalog.signal("u368.18.engine_temp"))

        for (style in BarStyle.entries) {
            val bitmaps = BarDirection.entries.map { dir ->
                val layout = HudLayout()
                    .addWidget(engineTemp, isPortrait = false, presentation = Presentation.BAR, id = "bar")
                    .updateWidget("bar") {
                        it.copy(
                            centerX = 0.5f,
                            centerY = 0.5f,
                            width = 0.36f,
                            height = 0.36f,
                            barStyle = style,
                            barDirection = dir,
                        )
                    }
                dir to render(renderer, layout, timeline)
            }
            for (i in bitmaps.indices) {
                for (j in (i + 1) until bitmaps.size) {
                    assertFalse(
                        "expected ${style.id} ${bitmaps[i].first} != ${bitmaps[j].first}",
                        bitmapsEqual(bitmaps[i].second, bitmaps[j].second),
                    )
                }
            }
        }
    }

    @Test
    fun `bundled layouts become presets for the matching orientation and select their pack`() {
        val store = HudDesignPackStore(tempDir)
        store.importZip(
            ByteArrayInputStream(
                layoutPack(
                    """
                    { "name": "Wide", "orientation": "landscape", "file": "layouts/a.json" },
                    { "name": "Tall", "orientation": "portrait", "file": "layouts/a.json" },
                    { "file": "layouts/a.json" },
                    { "name": "No file" }
                    """,
                ),
            ),
        )

        val landscape = store.layoutPresets(isPortrait = false)
        assertEquals(listOf("Layout Pack: Wide", "Layout Pack: Layout 3"), landscape.map { it.name })
        assertEquals(
            listOf("Layout Pack: Tall", "Layout Pack: Layout 3"),
            store.layoutPresets(isPortrait = true).map { it.name },
        )

        val applied = HudLayout(hudDelayMs = 250L).applyPreset(landscape.first())
        assertEquals("layout-pack", applied.designPackId)
        assertEquals(250L, applied.hudDelayMs)
        val (speed, gear) = applied.orderedWidgets()
        assertEquals("u368.10.speed", speed.signalId)
        assertEquals("another pack is not assumed to be installed", null, speed.designPackId)
        assertEquals(HudLayout.DEFAULT_PACK_ID, gear.designPackId)

        assertTrue(store.deletePack("layout-pack"))
        assertTrue(store.layoutPresets(isPortrait = false).isEmpty())
    }

    @Test
    fun `import rejects a missing, malformed, empty or escaping layout file`() {
        val store = HudDesignPackStore(tempDir)
        val missing = layoutPack("""{ "name": "X", "file": "layouts/none.json" }""")
        val escaping = layoutPack("""{ "name": "X", "file": "../../a.json" }""")
        val bad = listOf("not json", """{ "widgets": [] }""", """{ "widgets": [{ "signalId": "u368.10.speed" }] }""")
            .map { layoutPack("""{ "name": "X", "file": "layouts/a.json" }""", it) }
        for (zip in bad + missing + escaping) {
            try {
                store.importZip(ByteArrayInputStream(zip))
                fail("Expected the layout to be rejected")
            } catch (expected: IOException) {
                assertTrue(store.listSummaries().isEmpty())
            }
        }
    }

    @Test
    fun `importing a pack places its layout only over an empty or untouched starter layout`() {
        val catalog = RoninU368Signals.catalog
        val store = HudDesignPackStore(tempDir)
        store.importZip(ByteArrayInputStream(layoutPack("""{ "name": "Wide", "file": "layouts/a.json" }""")))
        val presets = store.layoutPresets(isPortrait = false)
        fun HudLayout.imported(from: List<HudPreset> = presets) =
            withImportedPack("layout-pack", from, catalog, isPortrait = false)

        val starter = HudLayout().applyPreset(HudPresets.starter(catalog, isPortrait = false))
        for (untouched in listOf(HudLayout(), starter)) {
            assertEquals(presets.single().id, untouched.imported().presetId)
            assertEquals(2, untouched.imported().widgets.size)
        }

        val edited = starter.updateWidget(starter.widgets.first().id) { it.copy(centerX = 0.4f) }
        for (kept in listOf(edited.imported(), edited.imported(emptyList()))) {
            assertEquals(edited.widgets, kept.widgets)
            assertEquals("layout-pack", kept.designPackId)
        }
        assertEquals(starter.widgets, starter.imported(emptyList()).widgets)
    }

    private fun layoutPack(layoutEntries: String, layoutJson: String = LAYOUT_JSON): ByteArray = buildZip(
        "manifest.json" to """{ "id": "layout-pack", "name": "Layout Pack", "layouts": [ $layoutEntries ] }""",
        "layouts/a.json" to layoutJson,
    )

    private fun buildMultiPresentationLayout(catalog: dev.tvsopen.protocol.SignalCatalog): HudLayout {
        val speed = requireNotNull(catalog.signal("u368.10.speed"))
        val rpm = requireNotNull(catalog.signal("u368.10.rpm"))
        val temp = requireNotNull(catalog.signal("u368.18.engine_temp"))
        val turn = requireNotNull(catalog.signal("u368.11.left_turn"))
        val shift = requireNotNull(catalog.signal("u368.11.shift_indication"))
        return HudLayout()
            .addWidget(speed, isPortrait = false, presentation = Presentation.VALUE, id = "w-speed")
            .addWidget(rpm, isPortrait = false, presentation = Presentation.VALUE, id = "w-rpm-inline")
            .addWidget(temp, isPortrait = false, presentation = Presentation.VALUE, id = "w-temp-2col")
            .addWidget(rpm, isPortrait = false, presentation = Presentation.GAUGE, id = "w-rpm-gauge")
            .addWidget(speed, isPortrait = false, presentation = Presentation.BAR, id = "w-speed-bar")
            .addWidget(turn, isPortrait = false, presentation = Presentation.ICON, id = "w-turn")
            .addWidget(shift, isPortrait = false, presentation = Presentation.THRESHOLD, id = "w-shift")
    }

    private fun sampleTelemetryTimeline(): TripTimeline {
        val catalog = RoninU368Signals.catalog
        val header = JournalHeader("ronin_u368", catalog.id, catalog.revision, 0L, 0L)
        val records = listOf(
            FrameRecord(500_000L, U368Fixture.speed),
            FrameRecord(600_000L, U368Fixture.status),
            FrameRecord(700_000L, U368Fixture.engine),
            EndRecord(2_000_000L),
        )
        return TripTimeline.build(Journal(header, records, complete = true, skippedLines = 0), catalog)
    }

    private fun render(renderer: HudCanvasRenderer, layout: HudLayout, timeline: TripTimeline): Bitmap {
        val bmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        val frame = HudFrame(RoninU368Signals.catalog, layout, timeline, 1_000_000L)
        renderer.render(Canvas(bmp), bmp.width, bmp.height, frame)
        return bmp
    }

    private fun bitmapsEqual(a: Bitmap, b: Bitmap): Boolean {
        val pa = IntArray(a.width * a.height)
        val pb = IntArray(b.width * b.height)
        a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        return pa.contentEquals(pb)
    }

    private fun buildZip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, body) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(body.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private companion object {
        const val LAYOUT_JSON = """
            { "widgets": [
              { "signalId": "u368.10.speed", "presentation": "VALUE", "designPackId": "some-other-pack",
                "centerX": 0.2, "centerY": 0.8, "width": 0.24, "height": 0.18 },
              { "signalId": "u368.11.gear", "presentation": "VALUE", "designPackId": "default",
                "centerX": 0.8, "centerY": 0.8, "width": 0.2, "height": 0.18 }
            ] }
        """
    }
}
