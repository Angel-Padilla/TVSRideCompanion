package dev.tvsopen.data

import java.io.File
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Naming and FileProvider wiring for the shared export file. The share sheet
 * itself needs a device; what can break silently on the JVM is the name, the
 * authority string and the provider path drifting away from [DataExport.EXPORT_DIR].
 */
class DataExportFileTest {

    @Test
    fun fileNameIsTimestampedJson() {
        val tz = TimeZone.getDefault()
        val at = Calendar.getInstance(tz).apply {
            clear()
            set(2026, Calendar.DECEMBER, 14, 9, 5, 7)
        }.time
        assertEquals("tvsride-export-20261214-090507.json", DataExport.fileName(at))
    }

    @Test
    fun authorityMatchesManifestPlaceholder() {
        assertEquals("dev.tvsopen.fileprovider", DataExport.fileProviderAuthority("dev.tvsopen"))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:authorities=\"\${applicationId}.fileprovider\""))
    }

    @Test
    fun providerExposesOnlyTheExportDirectory() {
        val paths = File("src/main/res/xml/file_paths.xml").readText()
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        val roots = Regex("<([a-z-]+-path)\\b([^>]*)/>").findAll(paths).toList()
        assertEquals("exactly one root", 1, roots.size)
        assertEquals("cache-path", roots[0].groupValues[1])
        assertTrue(roots[0].groupValues[2].contains("path=\"${DataExport.EXPORT_DIR}/\""))
    }
}
