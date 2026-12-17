package dev.tvsopen.trip

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import dev.tvsopen.nav.maps.OsmTileStore
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK])
class HudMiniMapRendererTest {
    private val tempDir: File = Files.createTempDirectory("minimap-test").toFile()

    @After
    fun cleanUp() {
        tempDir.deleteRecursively()
    }

    private fun sampleGpsTimeline(): TripTimeline {
        val header = JournalHeader("ronin_u368", "", 0, monoStartNs = 0L, wallStartMs = 0L)
        val records = listOf(
            LinkRecord(0L, false),
            GpsRecord(1_000_000L, 19.4320, -99.1332, speedMps = 8.0f, bearingDeg = 0f),
            GpsRecord(2_000_000L, 19.4326, -99.1332, speedMps = 18.0f, bearingDeg = 45f),
            GpsRecord(3_000_000L, 19.4332, -99.1325, speedMps = 28.0f, bearingDeg = 90f),
            GpsRecord(4_000_000L, 19.4332, -99.1318, speedMps = 0.1f, bearingDeg = 235f), // Stopped: heading locked!
            EndRecord(5_000_000L),
        )
        return TripTimeline.build(Journal(header, records, complete = true, skippedLines = 0), catalog = null)
    }

    @Test
    fun `gpsTrack interpolates 60fps intermediate poses and stabilizes heading when stationary`() {
        val timeline = sampleGpsTimeline()
        val track = timeline.gpsTrack
        assertEquals(4, track.size)
        assertEquals(4, timeline.sampleCount(PhoneGpsSignals.GPS_MINIMAP_ID))

        assertNull("before first fix", track.poseAt(500_000L))

        val mid = requireNotNull(track.poseAt(1_500_000L))
        assertEquals(0, mid.activeIndex)
        assertEquals(0.5f, mid.segmentFraction, 1e-4f)
        assertEquals(19.4323, mid.latitude, 1e-5)
        assertEquals(22.5f, mid.headingDeg, 0.5f)

        // At t=4.0s speed dropped to 0.1 m/s with noisy 235 deg bearing -> preserves prior ~90 deg East heading!
        val stopped = requireNotNull(track.poseAt(4_000_000L))
        assertEquals(90f, stopped.headingDeg, 2f)

        // After 10s without fixes (t=15.0s) -> pose expires to null.
        assertNull(track.poseAt(15_000_000L))
    }

    @Test
    fun `vector mini-map renders distinctly between follow heading-up and full-track views on vanished background`() {
        val timeline = sampleGpsTimeline()
        val hudRenderer = HudCanvasRenderer()
        val baseLayout = HudLayout().addWidget(PhoneGpsSignals.gpsMiniMap, isPortrait = false, id = "map")
        val followVector = baseLayout.updateWidget("map") {
            it.copy(
                centerX = 0.5f,
                centerY = 0.5f,
                width = 0.45f,
                height = 0.65f,
                backgroundOpacity = 0f,
                miniMapStyle = MiniMapStyle.VECTOR,
                miniMapCamera = MiniMapCameraMode.FOLLOW_HEADING_UP,
                miniMapTrailColor = MiniMapTrailColor.SPEED_HEATMAP,
            )
        }
        val fullVector = followVector.updateWidget("map") {
            it.copy(miniMapCamera = MiniMapCameraMode.FULL_TRACK, miniMapShowAhead = false)
        }

        val followBmp = render(hudRenderer, followVector, timeline, 2_500_000L)
        val fullBmp = render(hudRenderer, fullVector, timeline, 2_500_000L)
        assertTrue(nonTransparentCount(followBmp) > 400)
        assertTrue(nonTransparentCount(fullBmp) > 400)
        assertFalse(bitmapsEqual(followBmp, fullBmp))
    }

    @Test
    fun `street-tile mini-map prefetches osm tiles applies dark filter and round-trips codec fields`() =
        runBlocking {
            val timeline = sampleGpsTimeline()
            val tilePng = createSolidPng(Color.rgb(240, 238, 230))
            val tileStore = OsmTileStore(cacheRoot = tempDir, fetcher = { _, _ -> tilePng })
            val hudRenderer = HudCanvasRenderer(tileStore = tileStore)

            val darkTilesLayout = HudLayout()
                .addWidget(PhoneGpsSignals.gpsMiniMap, isPortrait = false, id = "map")
                .updateWidget("map") {
                    it.copy(
                        centerX = 0.5f,
                        centerY = 0.5f,
                        width = 0.45f,
                        height = 0.65f,
                        backgroundOpacity = 1f,
                        miniMapStyle = MiniMapStyle.STREET_TILES,
                        miniMapDarkTiles = true,
                    )
                }
            val requiredKeys = timeline.gpsTrack.collectRequiredOsmTiles(darkTilesLayout)
            assertTrue(requiredKeys.isNotEmpty())
            assertEquals(requiredKeys.size, tileStore.prefetch(requiredKeys))

            val darkStreetBmp = render(hudRenderer, darkTilesLayout, timeline, 2_500_000L)
            val lightStreetBmp = render(
                hudRenderer,
                darkTilesLayout.updateWidget("map") { it.copy(miniMapDarkTiles = false) },
                timeline,
                2_500_000L,
            )
            val darkBgPx = darkStreetBmp.getPixel(240, 140)
            val lightBgPx = lightStreetBmp.getPixel(240, 140)
            assertNotNull(darkBgPx)
            assertTrue(Color.red(darkBgPx) < 80 && Color.red(lightBgPx) > 200)

            val roundTripped = requireNotNull(HudLayoutCodec.decode(HudLayoutCodec.encode(darkTilesLayout)))
            assertEquals(darkTilesLayout, roundTripped)
        }

    @Test
    fun `path ahead consolidates jitter crumbs smooths lateral wobble and hides cleanly when toggled off`() {
        val header = JournalHeader("ronin_u368", "", 0, monoStartNs = 0L, wallStartMs = 0L)
        // Stationary stoplight cluster (3 crumbs within <1.5 m) + northbound straight with +/-1.5 m lateral GPS wobble.
        val records = listOf(
            GpsRecord(1_000_000L, 19.43000, -99.13320, speedMps = 0f, bearingDeg = 0f),
            GpsRecord(2_000_000L, 19.43001, -99.13321, speedMps = 0f, bearingDeg = 0f),
            GpsRecord(3_000_000L, 19.43000, -99.13319, speedMps = 0f, bearingDeg = 0f),
            GpsRecord(4_000_000L, 19.43015, -99.13318, speedMps = 14f, bearingDeg = 0f),
            GpsRecord(5_000_000L, 19.43030, -99.13322, speedMps = 14f, bearingDeg = 0f),
            GpsRecord(6_000_000L, 19.43045, -99.13318, speedMps = 14f, bearingDeg = 0f),
            GpsRecord(7_000_000L, 19.43060, -99.13320, speedMps = 14f, bearingDeg = 0f),
        )
        val timeline = TripTimeline.build(Journal(header, records, complete = true, skippedLines = 0), catalog = null)
        val track = timeline.gpsTrack

        // 7 raw fixes collapse to 5 spaced waypoints, and lateral East-West oscillation is damped by smoothing.
        assertEquals(7, track.size)
        assertEquals(5, track.smoothedWaypoints.size)
        val rawMidDeviationM = abs(track.nodes[4].eastM - track.nodes.first().eastM)
        val smoothMidDeviationM = abs(track.smoothedWaypoints[2].eastM - track.smoothedWaypoints.first().eastM)
        assertTrue(
            "expected smoothed lateral wobble ($smoothMidDeviationM m) < raw ($rawMidDeviationM m)",
            smoothMidDeviationM < rawMidDeviationM * 0.6f,
        )

        val hudRenderer = HudCanvasRenderer()
        val shownLayout = HudLayout()
            .addWidget(PhoneGpsSignals.gpsMiniMap, isPortrait = false, id = "map")
            .updateWidget("map") {
                it.copy(
                    centerX = 0.5f,
                    centerY = 0.5f,
                    width = 0.45f,
                    height = 0.65f,
                    backgroundOpacity = 0f,
                    miniMapStyle = MiniMapStyle.VECTOR,
                    miniMapCamera = MiniMapCameraMode.FOLLOW_HEADING_UP,
                    miniMapZoom = MiniMapZoom.CLOSE,
                    miniMapShowAhead = true,
                )
            }
        val hiddenLayout = shownLayout.updateWidget("map") { it.copy(miniMapShowAhead = false) }

        // Mid-ride AND paused at t=0 before the first fix: hiding path ahead removes future route pixels.
        val midShown = render(hudRenderer, shownLayout, timeline, 3_500_000L)
        val midHidden = render(hudRenderer, hiddenLayout, timeline, 3_500_000L)
        val midShownPx = nonTransparentCount(midShown)
        val midHiddenPx = nonTransparentCount(midHidden)
        assertTrue("expected midShown ($midShownPx) > midHidden ($midHiddenPx)", midShownPx > midHiddenPx + 50)

        val preFixShown = render(hudRenderer, shownLayout, timeline, 200_000L)
        val preFixHidden = render(hudRenderer, hiddenLayout, timeline, 200_000L)
        val preShownPx = nonTransparentCount(preFixShown)
        val preHiddenPx = nonTransparentCount(preFixHidden)
        assertTrue("expected preShown ($preShownPx) > preHidden ($preHiddenPx)", preShownPx > preHiddenPx + 50)
    }

    private fun render(renderer: HudCanvasRenderer, layout: HudLayout, timeline: TripTimeline, tUs: Long): Bitmap {
        val bmp = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        renderer.render(Canvas(bmp), bmp.width, bmp.height, HudFrame(null, layout, timeline, tUs))
        return bmp
    }

    private fun nonTransparentCount(bmp: Bitmap): Int {
        var count = 0
        for (y in 0 until bmp.height) {
            for (x in 0 until bmp.width) {
                if (Color.alpha(bmp.getPixel(x, y)) > 0) count++
            }
        }
        return count
    }

    private fun bitmapsEqual(a: Bitmap, b: Bitmap): Boolean {
        val pa = IntArray(a.width * a.height)
        val pb = IntArray(b.width * b.height)
        a.getPixels(pa, 0, a.width, 0, 0, a.width, a.height)
        b.getPixels(pb, 0, b.width, 0, 0, b.width, b.height)
        return pa.contentEquals(pb)
    }

    private fun createSolidPng(argb: Int): ByteArray {
        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(argb)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }
}
