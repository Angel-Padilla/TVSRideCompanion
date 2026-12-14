// On-device data export.
//
// The app keeps everything locally (rides, settings, parked spot) and has no
// account or cloud. Exporting produces a single JSON file the rider can keep or
// move to another device. Nothing is uploaded anywhere.

package dev.tvsopen.data

import android.content.Context
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.session.Session
import dev.tvsopen.ui.theme.ThemePrefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DataExport {

    const val FORMAT = "tvsride-export"
    const val VERSION = 1

    /** Build the export document as a JSON string. */
    fun buildJson(context: Context): String {
        val prefs = RidePrefs.load(context)
        val rides = Session.rides.value
        val parked = Session.parked.value

        val root = JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("exportedAt", System.currentTimeMillis())

        val ridesArr = JSONArray()
        rides.forEach { r ->
            val o = JSONObject()
                .put("startedAt", r.startedAt)
                .put("distanceKm", r.distanceKm)
            if (r.endedAt != null) o.put("endedAt", r.endedAt) else o.put("endedAt", JSONObject.NULL)
            ridesArr.put(o)
        }
        root.put("rides", ridesArr)
            .put("rideTotalCount", Session.totalRides.value)
            .put("rideTotalDistanceKm", Session.totalRideDistanceKm.value)

        if (parked != null) {
            root.put(
                "parked",
                // The label is the raw parked latitude/longitude. An export is
                // shareable, so coordinates are deliberately left out.
                JSONObject()
                    .put("atMillis", parked.atMillis),
            )
        } else {
            root.put("parked", JSONObject.NULL)
        }

        root.put(
            "prefs",
            JSONObject()
                // The rider name is personal data: keep it on the device and
                // out of a file that is meant to be shared.
                .put("navigationMirroring", prefs.navigationMirroring)
                .put("mirrorPhoneCalls", prefs.mirrorPhoneCalls)
                .put("mirrorMessages", prefs.mirrorMessages)
                .put("rideMode", prefs.rideMode)
                .put("theme", ThemePrefs.mode.name),
        )

        return root.toString(2)
    }

    /**
     * Subdirectory of `cacheDir` that holds exports. It is the only directory
     * the FileProvider exposes (`res/xml/file_paths.xml` must name the same
     * path), so nothing else in the cache can be shared by URI.
     */
    const val EXPORT_DIR = "export"

    /** MIME type of the exported document. */
    const val MIME_TYPE = "application/json"

    /** FileProvider authority, as declared in the manifest. */
    fun fileProviderAuthority(packageName: String): String = "$packageName.fileprovider"

    /** File name for an export taken at [at], e.g. `tvsride-export-20261214-093000.json`. */
    fun fileName(at: Date): String =
        "tvsride-export-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(at)}.json"

    /**
     * Write the export to a file in the app's cache and return it, ready to
     * share. The caller owns presenting the share/send intent. Shared as a
     * file rather than inline text: an intent extra travels through a Binder
     * transaction, which fails outright once the document passes ~1 MB.
     */
    fun writeFile(context: Context): File {
        val dir = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }
        val file = File(dir, fileName(Date()))
        file.writeText(buildJson(context))
        return file
    }
}
