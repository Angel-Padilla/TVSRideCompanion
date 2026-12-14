// The HTTP seam for in-app navigation, and its one production
// implementation. This is the ONLY package in the app that opens
// connections, which is what the INTERNET permission in the manifest is
// for. Hosts are fixed (no user-supplied endpoints, no API keys, no TVS
// contact); the URLs are built in NavRepository.
//
// UrlConnectionHttpGet blocks. NavRepository is the caller and moves it
// off the main thread.

package dev.tvsopen.nav.maps

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A place-search result. */
data class PlaceResult(val label: String, val at: LatLon)

/**
 * User-Agent sent to Nominatim and OSRM. Same value the app has always
 * sent: its application id.
 */
const val NAV_USER_AGENT = "dev.tvsopen"

/**
 * One blocking HTTP GET returning the response body.
 *
 * Contract: a non-2xx answer throws [HttpStatusException] (which keeps the
 * error body); a transport failure throws [IOException].
 */
fun interface HttpGet {
    fun get(url: String, userAgent: String): String
}

/** A non-2xx HTTP answer. [body] is the error body, "" when there is none. */
class HttpStatusException(val status: Int, val host: String, val body: String) :
    IOException("HTTP $status from $host")

/** Production [HttpGet]: plain `HttpURLConnection`, no client library. */
object UrlConnectionHttpGet : HttpGet {
    override fun get(url: String, userAgent: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw HttpStatusException(code, URL(url).host, body)
            return body
        } finally {
            // Runs on success, on failure, and when the calling thread was
            // interrupted and the blocking call noticed.
            conn.disconnect()
        }
    }
}
