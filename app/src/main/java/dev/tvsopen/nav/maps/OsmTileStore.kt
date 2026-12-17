// Raster OpenStreetMap tile loader and two-tier (LRU memory + disk) cache for
// the Trip Review and MP4 Export HUD mini-map. Lives in dev.tvsopen.nav.maps so
// every network socket in the app stays inside this package against the fixed
// public OpenStreetMap tile host with NAV_USER_AGENT.

package dev.tvsopen.nav.maps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.PI
import kotlin.math.sinh
import kotlin.math.tan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/** Slippy-map Web Mercator tile address at zoom `z` (`0..19`). */
data class OsmTileKey(val z: Int, val x: Int, val y: Int) {
    fun url(): String = "$OSM_TILE_BASE_URL/$z/$x/$y.png"

    companion object {
        const val OSM_TILE_BASE_URL = "https://tile.openstreetmap.org"
    }
}

/** Fractional tile-space coordinates (`[0, 2^z)`) for sub-pixel positioning inside 256px tiles. */
data class WebMercatorPoint(val tileX: Double, val tileY: Double)

/** Pure Web Mercator (`EPSG:3857`) projection helpers shared by tile lookup and Canvas transforms. */
object WebMercator {
    const val TILE_SIZE_PX = 256
    const val MIN_ZOOM = 12
    const val MAX_ZOOM = 18
    private const val MAX_MERCATOR_LAT = 85.05112878
    private const val EQUATOR_CIRCUMFERENCE_M = 40_075_016.686
    private const val FULL_CIRCLE_DEG = 360.0
    private const val HALF_CIRCLE_DEG = 180.0
    private const val HALF = 0.5

    fun project(lat: Double, lon: Double, zoom: Int): WebMercatorPoint {
        val clampedZoom = zoom.coerceIn(0, MAX_ZOOM)
        val n = (1 shl clampedZoom).toDouble()
        val safeLat = lat.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT)
        val latRad = Math.toRadians(safeLat)
        val x = ((lon + HALF_CIRCLE_DEG) / FULL_CIRCLE_DEG) * n
        val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) * HALF * n
        return WebMercatorPoint(tileX = x, tileY = y)
    }

    fun tileKeyAt(lat: Double, lon: Double, zoom: Int): OsmTileKey {
        val clampedZoom = zoom.coerceIn(0, MAX_ZOOM)
        val n = 1 shl clampedZoom
        val pt = project(lat, lon, clampedZoom)
        val tx = Math.floorMod(floor(pt.tileX).toInt(), n)
        val ty = floor(pt.tileY).toInt().coerceIn(0, n - 1)
        return OsmTileKey(clampedZoom, tx, ty)
    }

    fun unprojectLat(tileY: Double, zoom: Int): Double {
        val n = (1 shl zoom.coerceIn(0, MAX_ZOOM)).toDouble()
        val rad = atan(sinh(PI * (1.0 - 2.0 * tileY / n)))
        return Math.toDegrees(rad)
    }

    /** Ground resolution in meters per 256px tile pixel at [lat] and [zoom]. */
    fun metersPerPixel(lat: Double, zoom: Int): Double {
        val safeLat = lat.coerceIn(-MAX_MERCATOR_LAT, MAX_MERCATOR_LAT)
        return EQUATOR_CIRCUMFERENCE_M * cos(Math.toRadians(safeLat)) /
            (TILE_SIZE_PX.toDouble() * (1 shl zoom.coerceIn(0, MAX_ZOOM)).toDouble())
    }
}

/** Blocking binary GET seam for PNG map tiles, kept injectable for deterministic unit tests. */
fun interface TileByteFetcher {
    @Throws(IOException::class)
    fun fetchBytes(url: String, userAgent: String): ByteArray
}

/** Production binary tile fetcher over `HttpURLConnection` against `tile.openstreetmap.org`. */
object UrlConnectionTileFetcher : TileByteFetcher {
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 12_000
    private const val HTTP_OK_MIN = 200
    private const val HTTP_OK_MAX = 299
    private const val MAX_TILE_BYTES = 512 * 1024

    override fun fetchBytes(url: String, userAgent: String): ByteArray {
        val parsed = URL(url)
        require(parsed.protocol == "https" && parsed.host == ALLOWED_TILE_HOST) {
            "Refusing non-OSM tile host: ${parsed.host}"
        }
        val conn = (parsed.openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "image/png,image/*")
        }
        try {
            val code = conn.responseCode
            if (code !in HTTP_OK_MIN..HTTP_OK_MAX) {
                throw HttpStatusException(code, parsed.host, "")
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.isEmpty() || bytes.size > MAX_TILE_BYTES) {
                throw IOException("Invalid tile payload size: ${bytes.size}")
            }
            return bytes
        } finally {
            conn.disconnect()
        }
    }

    private const val ALLOWED_TILE_HOST = "tile.openstreetmap.org"
}

/**
 * Thread-safe two-tier (in-memory [LruCache] + on-disk PNG directory) OpenStreetMap
 * tile store for HUD mini-map preview and MP4 export pre-warming.
 */
class OsmTileStore(
    private val cacheRoot: File,
    private val fetcher: TileByteFetcher = UrlConnectionTileFetcher,
    private val userAgent: String = NAV_USER_AGENT,
) {
    private val memoryCache = object : LruCache<OsmTileKey, Bitmap>(MEMORY_CACHE_TILES) {}
    private val inFlight = Collections.newSetFromMap(ConcurrentHashMap<OsmTileKey, Boolean>())
    private val failedKeys = Collections.newSetFromMap(ConcurrentHashMap<OsmTileKey, Boolean>())
    private val prefetchGate = Semaphore(MAX_CONCURRENT_DOWNLOADS)

    /**
     * Non-blocking lookup for Canvas rendering: returns the decoded [Bitmap] immediately
     * if already in memory; otherwise kicks off an asynchronous disk/network load and
     * invokes [onLoaded] when a new tile becomes available.
     */
    fun getOrRequestAsync(key: OsmTileKey, onLoaded: (() -> Unit)? = null): Bitmap? {
        val cached = synchronized(memoryCache) { memoryCache.get(key) }
        if (cached != null) return cached
        if (key !in failedKeys && inFlight.add(key)) {
            bgExecutor.execute {
                try {
                    val bmp = loadFromDiskOrNetwork(key)
                    if (bmp != null) {
                        synchronized(memoryCache) { memoryCache.put(key, bmp) }
                        onLoaded?.invoke()
                    }
                } finally {
                    inFlight.remove(key)
                }
            }
        }
        return null
    }

    /** Blocking/suspending pre-warm for a bounded set of [keys] prior to MP4 video export. */
    suspend fun prefetch(keys: Collection<OsmTileKey>, maxTiles: Int = MAX_EXPORT_PREFETCH_TILES): Int =
        withContext(Dispatchers.IO) {
            var ready = 0
            for (key in keys.distinct().take(maxTiles)) {
                val already = synchronized(memoryCache) { memoryCache.get(key) }
                if (already != null) {
                    ready++
                } else {
                    val loaded = prefetchGate.withPermit { loadFromDiskOrNetwork(key) }
                    if (loaded != null) {
                        synchronized(memoryCache) { memoryCache.put(key, loaded) }
                        ready++
                    }
                }
            }
            ready
        }

    internal fun loadFromDiskOrNetwork(key: OsmTileKey): Bitmap? {
        val file = tileFile(key)
        val fromDisk = decodeFileIfValid(file)
        return fromDisk ?: fetchAndPersist(key, file)
    }

    private fun decodeFileIfValid(file: File): Bitmap? =
        if (!file.isFile || file.length() == 0L) {
            null
        } else {
            runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        }

    private fun fetchAndPersist(key: OsmTileKey, targetFile: File): Bitmap? = runCatching {
        val bytes = fetcher.fetchBytes(key.url(), userAgent)
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw IOException("Tile bytes did not decode as PNG")
        writeTileAtomic(targetFile, bytes)
        decoded
    }.onFailure {
        failedKeys.add(key)
    }.getOrNull()

    private fun writeTileAtomic(target: File, bytes: ByteArray) {
        val dir = target.parentFile ?: return
        if (!dir.exists() && !dir.mkdirs()) return
        val tmp = File(dir, "${target.name}.tmp")
        runCatching {
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) tmp.delete()
        }
    }

    internal fun tileFile(key: OsmTileKey): File =
        File(cacheRoot, "${key.z}/${key.x}/${key.y}.png")

    companion object {
        private const val CACHE_SUBDIR = "osm_hud_tiles"
        private const val MEMORY_CACHE_TILES = 96
        private const val MAX_CONCURRENT_DOWNLOADS = 2
        const val MAX_EXPORT_PREFETCH_TILES = 96

        private val bgExecutor = Executors.newFixedThreadPool(MAX_CONCURRENT_DOWNLOADS) { r ->
            Thread(r, "osm-hud-tile").apply { isDaemon = true }
        }

        @Volatile
        private var sharedInstance: OsmTileStore? = null

        fun shared(context: Context): OsmTileStore =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: OsmTileStore(
                    cacheRoot = File(context.applicationContext.cacheDir, CACHE_SUBDIR),
                ).also { sharedInstance = it }
            }
    }
}
