package dev.tvsopen.nav.maps

import android.graphics.Bitmap
import android.graphics.Color
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK])
class OsmTileStoreTest {
    private val tempDir: File = Files.createTempDirectory("osm-tile-test").toFile()

    @After
    fun cleanUp() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `web mercator maps coordinates to expected slippy tile indices and round-trips latitude`() {
        val origin = WebMercator.tileKeyAt(0.0, 0.0, zoom = 16)
        assertEquals(OsmTileKey(16, 32768, 32768), origin)

        // Mexico City Zocalo (19.4326, -99.1332) at zoom 16 -> x=14721, y=29160
        val key = WebMercator.tileKeyAt(19.4326, -99.1332, zoom = 16)
        assertEquals(16, key.z)
        assertEquals(14721, key.x)
        assertEquals(29160, key.y)
        assertEquals("https://tile.openstreetmap.org/16/14721/29160.png", key.url())

        val pt = WebMercator.project(19.4326, -99.1332, zoom = 16)
        assertEquals(19.4326, WebMercator.unprojectLat(pt.tileY, zoom = 16), 1e-5)

        val mpp = WebMercator.metersPerPixel(19.4326, zoom = 16)
        assertTrue("expected ~2.25 m/px at lat 19.4 zoom 16, got $mpp", mpp in 2.1..2.4)
    }

    @Test
    fun `tile store persists downloaded png tiles to disk and serves fresh store instances without network`() =
        runBlocking {
            val samplePng = createPngBytes(Color.rgb(42, 88, 140))
            val calls = AtomicInteger(0)
            var seenUrl = ""
            var seenAgent = ""
            val fakeFetcher = TileByteFetcher { url, agent ->
                calls.incrementAndGet()
                seenUrl = url
                seenAgent = agent
                samplePng
            }

            val key = OsmTileKey(16, 14722, 29166)
            val storeA = OsmTileStore(cacheRoot = tempDir, fetcher = fakeFetcher)
            assertEquals(1, storeA.prefetch(listOf(key, key)))
            assertEquals(1, calls.get())
            assertEquals("https://tile.openstreetmap.org/16/14722/29166.png", seenUrl)
            assertEquals(NAV_USER_AGENT, seenAgent)
            assertNotNull(storeA.getOrRequestAsync(key))
            assertTrue(storeA.tileFile(key).isFile)

            // A brand-new store instance pointing at the same disk cache loads offline with 0 HTTP calls!
            val offlineStore = OsmTileStore(
                cacheRoot = tempDir,
                fetcher = { _, _ -> error("network should not be called on disk cache hit") },
            )
            assertEquals(1, offlineStore.prefetch(listOf(key)))
            val bmp = requireNotNull(offlineStore.getOrRequestAsync(key))
            assertEquals(64, bmp.width)
            assertEquals(64, bmp.height)
        }

    private fun createPngBytes(argb: Int): ByteArray {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(argb)
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }
}
