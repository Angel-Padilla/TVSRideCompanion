package dev.tvsopen.trip

import android.content.Context
import android.graphics.Typeface
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Persistent registry and `.hudpack` / `.zip` importer for custom HUD Design Packs.
 *
 * Packs live under `<filesDir>/hud_packs/<packId>/` with `manifest.json`, `icons/<name>.svg`,
 * `fonts/<name>.ttf|.otf`, and optional `layouts/<name>.json` widget arrangements. Thread-safe for concurrent access from UI previews and
 * background Media3 MP4 export jobs.
 */
@Suppress("TooManyFunctions") // cohesive disk store, safe ZIP importer, and pack resolver
class HudDesignPackStore(private val rootDir: File) {
    private val cache = ConcurrentHashMap<String, HudDesignPack>()
    private val generationCounter = AtomicInteger(0)

    /** Monotonic counter bumped whenever a pack is imported or deleted. */
    val generation: Int get() = generationCounter.get()

    fun listSummaries(): List<HudDesignPackSummary> {
        if (!rootDir.isDirectory) return emptyList()
        return rootDir.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.startsWith(".") && File(it, MANIFEST_FILE).isFile }
            .mapNotNull { dir -> getPack(dir.name)?.summary }
            .sortedBy { it.name.lowercase() }
    }

    /** Widget arrangements bundled by installed packs that fit the video orientation, in pack order. */
    fun layoutPresets(isPortrait: Boolean): List<HudPreset> = listSummaries().flatMap { summary ->
        getPack(summary.id)?.loadedLayouts.orEmpty()
            .filter { it.orientation.fits(isPortrait) }
            .map { it.preset }
    }

    fun getPack(packId: String?): HudDesignPack? {
        val cleanId = packId?.trim()?.takeIf {
            it.isNotEmpty() && !it.equals(HudLayout.DEFAULT_PACK_ID, ignoreCase = true)
        } ?: return null
        return cache[cleanId] ?: runCatching {
            val dir = File(rootDir, cleanId)
            if (dir.isDirectory) {
                loadPackFromDir(dir, forceId = cleanId).also { cache[cleanId] = it }
            } else {
                null
            }
        }.getOrNull()
    }

    /**
     * Resolve the effective [HudDesignPack] for one widget, honoring both layout-wide
     * pack selection and per-element pack overrides (including `"default"` to opt out
     * a single element back to the built-in Default style).
     */
    fun resolvePack(layoutPackId: String?, widgetPackId: String?): HudDesignPack? {
        val overrideId = widgetPackId?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            overrideId == null -> getPack(layoutPackId)
            overrideId.equals(HudLayout.DEFAULT_PACK_ID, ignoreCase = true) -> null
            else -> getPack(overrideId) ?: getPack(layoutPackId)
        }
    }

    @Throws(IOException::class)
    fun importZip(input: InputStream): HudDesignPackSummary {
        if (!rootDir.exists() && !rootDir.mkdirs()) {
            throw IOException("Cannot create design packs folder")
        }
        val staging = File(rootDir, ".staging-${Random.nextLong( Long.MAX_VALUE )}")
        try {
            extractZipSafely(input, staging)
            val contentRoot = locatePackContentRoot(staging)
            val validated = loadPackFromDir(contentRoot, forceId = null)
            val packId = validated.id
            val targetDir = File(rootDir, packId)
            val backupDir = File(rootDir, ".backup-$packId")
            backupDir.deleteRecursively()
            if (targetDir.exists() && !targetDir.renameTo(backupDir)) {
                targetDir.deleteRecursively()
            }
            if (!contentRoot.renameTo(targetDir)) {
                contentRoot.copyRecursively(targetDir, overwrite = true)
            }
            backupDir.deleteRecursively()
            val installed = loadPackFromDir(targetDir, forceId = packId)
            cache[packId] = installed
            generationCounter.incrementAndGet()
            return installed.summary
        } catch (e: IllegalArgumentException) {
            throw IOException(e.message ?: "Invalid .hudpack manifest", e)
        } finally {
            staging.deleteRecursively()
        }
    }

    suspend fun importFromUri(context: Context, uri: Uri): Result<HudDesignPackSummary> =
        withContext(Dispatchers.IO) {
            runCatching {
                val stream = context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to open selected pack file")
                stream.use(::importZip)
            }
        }

    fun deletePack(packId: String): Boolean {
        val cleanId = packId.trim()
        if (cleanId.isEmpty() || cleanId.startsWith(".")) return false
        cache.remove(cleanId)
        val dir = File(rootDir, cleanId)
        val deleted = dir.exists() && dir.deleteRecursively()
        if (deleted) generationCounter.incrementAndGet()
        return deleted
    }

    private fun extractZipSafely(input: InputStream, destDir: File) {
        requireIo(destDir.mkdirs() || destDir.isDirectory) { "Cannot create staging directory" }
        val canonicalDest = destDir.canonicalPath + File.separator
        var entryCount = 0
        var totalBytes = 0L
        val buffer = ByteArray(IO_BUFFER_BYTES)

        ZipInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!shouldSkipEntry(entry.name)) {
                    entryCount++
                    totalBytes += extractSingleEntry(zis, entry, destDir, canonicalDest, entryCount, totalBytes, buffer)
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        requireIo(entryCount > 0) { "Selected archive is empty" }
    }

    @Suppress("LongParameterList") // internal zip-extraction loop helper passing preallocated buffer
    private fun extractSingleEntry(
        zis: ZipInputStream,
        entry: ZipEntry,
        destDir: File,
        canonicalDest: String,
        entryCount: Int,
        totalBytesSoFar: Long,
        buffer: ByteArray,
    ): Long {
        requireIo(entryCount <= MAX_ARCHIVE_ENTRIES) {
            "Pack archive contains too many files (max $MAX_ARCHIVE_ENTRIES)"
        }
        val outFile = File(destDir, entry.name)
        requireIo(outFile.canonicalPath.startsWith(canonicalDest)) {
            "Refusing archive entry outside pack root: ${entry.name}"
        }
        if (entry.isDirectory) {
            outFile.mkdirs()
            return 0L
        }
        outFile.parentFile?.mkdirs()
        return copyBoundedEntry(zis, outFile, buffer, MAX_UNPACKED_BYTES - totalBytesSoFar)
    }

    private fun shouldSkipEntry(name: String): Boolean =
        name.startsWith("__MACOSX/") || name.endsWith(".DS_Store")

    private fun copyBoundedEntry(zis: ZipInputStream, outFile: File, buffer: ByteArray, remainingBudget: Long): Long {
        var written = 0L
        FileOutputStream(outFile).use { fos ->
            while (true) {
                val read = zis.read(buffer)
                if (read < 0) break
                written += read
                if (written > remainingBudget) {
                    throw IOException("Pack archive exceeds ${MAX_UNPACKED_BYTES / BYTES_PER_MIB} MiB unpacked limit")
                }
                fos.write(buffer, 0, read)
            }
        }
        return written
    }

    private fun locatePackContentRoot(staging: File): File {
        if (File(staging, MANIFEST_FILE).isFile) return staging
        val subdirs = staging.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }
        val singleNested = subdirs.singleOrNull { File(it, MANIFEST_FILE).isFile }
        return singleNested ?: throw IOException("Pack archive does not contain manifest.json")
    }

    private fun loadPackFromDir(dir: File, forceId: String?): HudDesignPack {
        val canonicalRoot = dir.canonicalPath + File.separator
        val manifestFile = File(dir, MANIFEST_FILE)
        requireIo(manifestFile.isFile) { "Missing $MANIFEST_FILE" }
        val parsed = HudDesignPackManifestParser.parse(manifestFile.readText(StandardCharsets.UTF_8))
        val effectiveManifest = if (forceId != null && forceId != parsed.summary.id) {
            parsed.copy(summary = parsed.summary.copy(id = forceId))
        } else {
            parsed
        }

        val loadedIcons = LinkedHashMap<String, HudResolvedPackIcon>()
        for ((alias, entry) in effectiveManifest.icons) {
            val iconFile = resolveChildInside(dir, canonicalRoot, entry.relativePath)
            requireIo(iconFile.isFile) { "Icon '$alias' file not found: ${entry.relativePath}" }
            val svg = HudSvgParser.parse(iconFile.readText(StandardCharsets.UTF_8))
            requireIo(svg != null) { "Icon '$alias' is not a valid SVG: ${entry.relativePath}" }
            loadedIcons[alias] = HudResolvedPackIcon(checkNotNull(svg), entry.tintMode)
        }

        val loadedFonts = LinkedHashMap<String, Typeface>()
        for ((alias, relPath) in effectiveManifest.fonts) {
            val fontFile = resolveChildInside(dir, canonicalRoot, relPath)
            if (fontFile.isFile) {
                runCatching { Typeface.createFromFile(fontFile) }.getOrNull()?.let { tf ->
                    loadedFonts[alias] = tf
                }
            }
        }
        val loadedLayouts = loadLayouts(dir, canonicalRoot, effectiveManifest)
        return HudDesignPack(effectiveManifest, loadedFonts, loadedIcons, loadedLayouts)
    }

    private fun loadLayouts(dir: File, canonicalRoot: String, manifest: HudDesignPackManifest): List<HudPackLayout> =
        manifest.layouts.mapIndexed { index, entry ->
            val file = resolveChildInside(dir, canonicalRoot, entry.relativePath)
            requireIo(file.isFile) { "Layout '${entry.name}' file not found: ${entry.relativePath}" }
            val widgets = HudPackLayouts.decodeWidgets(file.readText(StandardCharsets.UTF_8))
            requireIo(widgets != null) { "Layout '${entry.name}' is not a valid layout: ${entry.relativePath}" }
            HudPackLayout(
                orientation = entry.orientation,
                preset = HudPreset(
                    id = "pack:${manifest.summary.id}:$index",
                    name = "${manifest.summary.name}: ${entry.name}",
                    widgets = checkNotNull(widgets),
                    builtIn = true,
                    designPackId = manifest.summary.id,
                ),
            )
        }

    private fun requireIo(condition: Boolean, lazyMessage: () -> String) {
        if (!condition) throw IOException(lazyMessage())
    }

    private fun resolveChildInside(root: File, canonicalRoot: String, relativePath: String): File {
        val candidate = File(root, relativePath)
        if (!candidate.canonicalPath.startsWith(canonicalRoot)) {
            throw IOException("Asset path escapes pack directory: $relativePath")
        }
        return candidate
    }

    companion object {
        const val MANIFEST_FILE = "manifest.json"
        private const val IO_BUFFER_BYTES = 8 * 1024
        private const val BYTES_PER_MIB = 1024L * 1024L
        private const val MAX_ARCHIVE_ENTRIES = 128
        private const val MAX_UNPACKED_BYTES = 20L * BYTES_PER_MIB

        @Volatile
        private var sharedInstance: HudDesignPackStore? = null

        fun shared(context: Context): HudDesignPackStore {
            sharedInstance?.let { return it }
            return synchronized(this) {
                sharedInstance ?: HudDesignPackStore(
                    File(context.applicationContext.filesDir, "hud_packs"),
                ).also { sharedInstance = it }
            }
        }
    }
}

/**
 * Exports a ready-to-customize `.hudpack` starter ZIP archive demonstrating custom SVGs,
 * fonts, typography decorations, Gauge/Bar theming, all 4 intra-element layout modes, and
 * a bundled widget layout.
 */
object HudDesignPackTemplate {
    const val SUGGESTED_FILE_NAME = "sample-rally-template.hudpack"
    private const val MAX_SYSTEM_FONT_BYTES = 1_500_000L

    private val SYSTEM_MONO_CANDIDATES = listOf(
        "/system/fonts/DroidSansMono.ttf",
        "/system/fonts/CutiveMono.ttf",
    )

    suspend fun exportSampleToUri(context: Context, uri: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val out = context.contentResolver.openOutputStream(uri)
                    ?: throw IOException("Unable to open destination file")
                out.use(::writeSampleZip)
            }
        }

    @Throws(IOException::class)
    fun writeSampleZip(output: OutputStream) {
        val bundledSystemFont = SYSTEM_MONO_CANDIDATES
            .map(::File)
            .firstOrNull { it.isFile && it.canRead() && it.length() in 1..MAX_SYSTEM_FONT_BYTES }

        ZipOutputStream(output).use { zos ->
            putUtf8Entry(zos, "manifest.json", buildSampleManifestJson(includeFontFile = bundledSystemFont != null))
            putUtf8Entry(zos, "layouts/landscape.json", SAMPLE_LAYOUT)
            for ((path, svg) in SAMPLE_SVGS) {
                putUtf8Entry(zos, path, svg)
            }
            if (bundledSystemFont != null) {
                zos.putNextEntry(ZipEntry("fonts/RallyMono.ttf"))
                bundledSystemFont.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
            putUtf8Entry(zos, "fonts/README.txt", FONTS_README)
        }
    }

    private fun putUtf8Entry(zos: ZipOutputStream, name: String, text: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(text.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
    }

    private fun buildSampleManifestJson(includeFontFile: Boolean): String {
        val displayFontRef = if (includeFontFile) "fonts/RallyMono.ttf" else "monospace"
        return SAMPLE_MANIFEST_TEMPLATE.replace(DISPLAY_FONT_TOKEN, displayFontRef)
    }

    private const val DISPLAY_FONT_TOKEN = "__DISPLAY_FONT__"

    private val SAMPLE_MANIFEST_TEMPLATE = """
{
  "formatVersion": 1,
  "id": "rally-cyber-sample",
  "name": "Rally Cyber Sample",
  "author": "TVS Ride Companion",
  "version": "1.0.0",
  "fonts": {
    "display": "$DISPLAY_FONT_TOKEN",
    "label": "sans-serif"
  },
  "icons": {
    "speed_bolt": { "file": "icons/speed_bolt.svg", "tint": "state" },
    "rpm_flame":  { "file": "icons/rpm_flame.svg",  "tint": "preserve" },
    "temp_icon":  { "file": "icons/temp_gauge.svg", "tint": "state" },
    "turn_left":  { "file": "icons/turn_left.svg",  "tint": "state" },
    "turn_right": { "file": "icons/turn_right.svg", "tint": "state" },
    "shift_up":   { "file": "icons/shift_up.svg",   "tint": "state" },
    "shift_down": { "file": "icons/shift_down.svg", "tint": "state" }
  },
  "layouts": [
    { "name": "Landscape", "orientation": "landscape", "file": "layouts/landscape.json" }
  ],
  "defaults": {
    "card": {
      "fillColor": "#D9101622",
      "borderColor": "#5500E5FF",
      "borderWidthPct": 1.3,
      "cornerRadiusPct": 14.0,
      "paddingPct": { "left": 8.0, "top": 10.0, "right": 8.0, "bottom": 10.0 }
    },
    "typography": {
      "label": {
        "font": "label",
        "sizePct": 20.0,
        "color": "#FF9FB3C8",
        "bold": true,
        "italic": false,
        "scratched": false,
        "underline": false,
        "uppercase": true,
        "letterSpacingEm": 0.08
      },
      "value": {
        "font": "display",
        "sizePct": 48.0,
        "color": "#FFFFFFFF",
        "bold": true,
        "italic": true,
        "scratched": false
      },
      "unit": {
        "font": "label",
        "sizePct": 20.0,
        "color": "#FF00E5FF",
        "bold": true
      }
    },
    "gauge": {
      "trackColor": "#338FA8C8",
      "accentColor": "#FF00E5FF",
      "redlineColor": "#FFFF3B5C",
      "needleColor": "#FFFFD60A",
      "redlineFraction": 0.82
    },
    "bar": {
      "direction": "left_to_right",
      "trackColor": "#338FA8C8",
      "accentColor": "#FF00E5FF",
      "redlineColor": "#FFFF3B5C",
      "redlineFraction": 0.82,
      "segmentCount": 18
    },
    "layout": {
      "mode": "column",
      "gapPct": 4.0,
      "align": "left"
    }
  },
  "elements": {
    "u368.10.speed": {
      "icon": "speed_bolt",
      "layout": {
        "mode": "percentage",
        "slots": {
          "icon": {
            "xPct": 13.0, "yPct": 26.0, "wPct": 16.0, "hPct": 32.0, "anchor": "center"
          },
          "label": {
            "xPct": 25.0, "yPct": 26.0, "maxWidthPct": 68.0,
            "sizePct": 19.0, "align": "left", "anchor": "center_left"
          },
          "value": {
            "xPct": 76.0, "yPct": 68.0, "maxWidthPct": 70.0,
            "sizePct": 54.0, "align": "right", "anchor": "center_right"
          },
          "unit": {
            "xPct": 93.0, "yPct": 82.0, "maxWidthPct": 22.0,
            "sizePct": 18.0, "align": "right", "anchor": "bottom_right"
          }
        }
      }
    },
    "u368.10.rpm": {
      "icon": "rpm_flame",
      "layout": {
        "mode": "inline",
        "gapPct": 3.5,
        "order": ["icon", "label", "value", "unit"],
        "verticalAlign": "baseline"
      }
    },
    "u368.18.engine_temp": {
      "icon": "temp_icon",
      "layout": {
        "mode": "two_column",
        "splitPct": 46.0,
        "gapPct": 4.0,
        "left":  { "slots": ["icon", "label"], "align": "left" },
        "right": { "slots": ["value", "unit"], "align": "right" }
      }
    },
    "u368.11.left_turn": {
      "iconOn": "turn_left",
      "iconOff": "turn_left",
      "onColor": "#FF00E676",
      "offColor": "#336B7A90"
    },
    "u368.11.right_turn": {
      "iconOn": "turn_right",
      "iconOff": "turn_right",
      "onColor": "#FF00E676",
      "offColor": "#336B7A90"
    },
    "u368.11.shift_indication": {
      "iconOn": "shift_up",
      "iconLow": "shift_down",
      "iconOff": "shift_up",
      "onColor": "#FF00E676",
      "lowColor": "#FFFF3B5C"
    }
  }
}
    """.trimIndent() + "\n"

    private val SAMPLE_LAYOUT = """
{
  "widgets": [
    {
      "signalId": "u368.10.speed", "presentation": "VALUE",
      "centerX": 0.16, "centerY": 0.86, "width": 0.24, "height": 0.18
    },
    {
      "signalId": "u368.10.rpm", "presentation": "BAR", "barStyle": "segmented",
      "centerX": 0.50, "centerY": 0.10, "width": 0.40, "height": 0.14
    },
    {
      "signalId": "u368.11.gear", "presentation": "VALUE",
      "centerX": 0.86, "centerY": 0.86, "width": 0.18, "height": 0.18
    }
  ]
}
    """.trimIndent() + "\n"

    private val FONTS_README = """
Drop any .ttf or .otf font files in this fonts/ folder and map them in manifest.json:

  "fonts": {
    "display": "fonts/YourDisplayFont.ttf",
    "label":   "fonts/YourLabelFont.otf"
  }

Built-in font aliases ("sans-serif", "monospace", "serif") also work without bundling a file.
Re-zip the folder (or its contents) as .hudpack or .zip and import it in Trip Review -> Design packs.
    """.trimIndent() + "\n"

    private val SAMPLE_SVGS = mapOf(
        "icons/speed_bolt.svg" to """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
              <path d="M 13.5 2 L 4.5 13.5 H 11.5 L 10.2 22 L 19.5 10.5 H 12.5 Z"/>
            </svg>
        """.trimIndent(),
        "icons/rpm_flame.svg" to """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
              <path fill="#FF6B00" d="M 12.5 2.5 C 15.8 6.4 19 9.5 19 14.2 A 7 7 0 1 1 5 14.2
                C 5 10.5 7.2 7.8 9.2 6.2 C 8.9 8.4 10.2 9.8 11.4 10.4 C 10.8 7.5 11.3 4.8 12.5 2.5 Z"/>
              <path fill="#FFD60A" d="M 12.2 11.2 C 14 13 15.2 14.4 15.2 16.4
                A 3.2 3.2 0 1 1 8.8 16.4 C 8.8 14.6 10.2 12.8 12.2 11.2 Z"/>
            </svg>
        """.trimIndent(),
        "icons/temp_gauge.svg" to """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
              <path fill-rule="evenodd" d="M 10 4 A 2 2 0 1 1 14 4 V 13.2 A 4.5 4.5 0 1 1 10 13.2 Z
                M 11.2 6.5 H 12.8 V 14.2 A 2.2 2.2 0 1 1 11.2 14.2 Z"/>
            </svg>
        """.trimIndent(),
        "icons/turn_left.svg" to """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
              <polygon points="2.5,12 11,4.5 11,9 21.5,9 21.5,15 11,15 11,19.5"/>
            </svg>
        """.trimIndent(),
        "icons/turn_right.svg" to """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
              <polygon points="21.5,12 13,4.5 13,9 2.5,9 2.5,15 13,15 13,19.5"/>
            </svg>
        """.trimIndent(),
        "icons/shift_up.svg" to """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
              <polygon points="12,3 21,11.5 18.2,14.2 12,8.4 5.8,14.2 3,11.5"/>
              <polygon points="12,10.8 21,19.3 18.2,22 12,16.2 5.8,22 3,19.3"/>
            </svg>
        """.trimIndent(),
        "icons/shift_down.svg" to """
            <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24">
              <polygon points="12,13.2 21,4.7 18.2,2 12,7.8 5.8,2 3,4.7"/>
              <polygon points="12,21 21,12.5 18.2,9.8 12,15.6 5.8,9.8 3,12.5"/>
            </svg>
        """.trimIndent(),
    )
}
