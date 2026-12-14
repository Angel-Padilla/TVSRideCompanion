// Place search (Nominatim) and routing (OSRM) for in-app navigation, as
// suspend functions over the HttpGet seam. URLs and query parameters are
// pinned byte-for-byte by NavRepositoryTest.

package dev.tvsopen.nav.maps

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/**
 * Why a search or a route fetch failed. `message` is what the UI appends
 * to "Search failed: " / "Routing failed: " / "Reroute failed: ".
 */
sealed class NavException(message: String?, cause: Throwable?) : Exception(message, cause) {

    /**
     * The request did not produce a usable HTTP answer. [statusCode] is the
     * HTTP status for a non-2xx answer, null for a transport failure (no
     * connectivity, DNS, timeout).
     */
    class Network(val statusCode: Int?, message: String?, cause: Throwable) :
        NavException(message, cause)

    /**
     * OSRM answered, with a `code` other than `Ok` (e.g. `NoRoute`,
     * `NoSegment`). [osrmMessage] is OSRM's own `message`, "" when absent.
     * [statusCode] is the HTTP status when OSRM sent the error with a
     * non-2xx status (its usual behaviour), null otherwise.
     *
     * The UI-facing message is the existing "no route" wording.
     */
    class Osrm(val code: String, val osrmMessage: String, val statusCode: Int? = null) :
        NavException(NO_ROUTES_MESSAGE, null)

    /** The body was not the JSON shape expected. */
    class Malformed(message: String?, cause: Throwable) : NavException(message, cause)
}

class NavRepository(
    private val http: HttpGet,
    private val userAgent: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    /** Search OpenStreetMap Nominatim for [query]; up to [limit] hits, possibly none. */
    suspend fun searchPlaces(query: String, limit: Int = 5): List<PlaceResult> {
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "https://nominatim.openstreetmap.org/search?format=json&limit=$limit&q=$q"
        return call(url) { body -> parsePlacesJson(body, query) }
    }

    /**
     * Driving route alternatives from the public OSRM demo server, fastest
     * first as OSRM returns them. Never empty: a response with no routes is
     * a failure, not an empty list.
     */
    suspend fun fetchRoutes(from: LatLon, to: LatLon): List<RouteData> {
        val coords = "${from.lon},${from.lat};${to.lon},${to.lat}"
        val url = "https://router.project-osrm.org/route/v1/driving/$coords" +
            "?overview=full&geometries=geojson&steps=true&alternatives=true"
        return try {
            call(url, ::parseRoutesJson)
        } catch (e: NavException.Network) {
            // OSRM reports NoRoute and friends with HTTP 400 and a JSON
            // body; prefer what it said over the bare status.
            val body = (e.cause as? HttpStatusException)?.body
            throw body?.let { osrmErrorIn(it, e.statusCode) } ?: e
        }
    }

    /**
     * GET [url] and [parse] the body on [io], mapping failures to
     * [NavException].
     *
     * Cancelling the caller interrupts the blocked thread. Whether the
     * socket call notices the interrupt is up to the platform, so the
     * request may run on until its timeout; what is guaranteed is that
     * the caller sees CancellationException and never the late result.
     */
    private suspend fun <T> call(url: String, parse: (String) -> T): T {
        val result = try {
            runInterruptible(io) { parse(http.get(url, userAgent)) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NavException) {
            fail(e)
        } catch (e: HttpStatusException) {
            fail(NavException.Network(e.status, e.message, e))
        } catch (e: IOException) {
            fail(NavException.Network(null, e.message, e))
        } catch (e: JSONException) {
            fail(NavException.Malformed(e.message, e))
        } catch (e: IllegalArgumentException) {
            fail(NavException.Malformed(e.message, e))
        }
        currentCoroutineContext().ensureActive()
        return result
    }

    /**
     * Throw [e], unless the failure is really our own cancellation: an
     * interrupted socket surfaces as an IOException, and the caller should
     * see the cancellation instead.
     */
    private suspend fun fail(e: NavException): Nothing {
        currentCoroutineContext().ensureActive()
        throw e
    }
}

/** Nominatim search body → hits. Entries without numeric lat/lon are skipped. */
internal fun parsePlacesJson(body: String, query: String): List<PlaceResult> {
    val arr = JSONArray(body)
    return (0 until arr.length()).mapNotNull { i ->
        val hit = arr.optJSONObject(i) ?: return@mapNotNull null
        val lat = hit.optString("lat").toDoubleOrNull() ?: return@mapNotNull null
        val lon = hit.optString("lon").toDoubleOrNull() ?: return@mapNotNull null
        val label = hit.optString("display_name", query).substringBefore(",")
        PlaceResult(label, LatLon(lat, lon))
    }
}

/** The OSRM error in [body], or null when it is not a JSON object carrying one. */
private fun osrmErrorIn(body: String, statusCode: Int?): NavException.Osrm? {
    val root = runCatching { JSONObject(body) }.getOrNull() ?: return null
    return osrmErrorOrNull(root, statusCode)
}

/**
 * OSRM's own error for a response whose `code` is present and not `Ok`,
 * or null. A response with no `code` at all is not treated as an error.
 */
internal fun osrmErrorOrNull(root: JSONObject, statusCode: Int? = null): NavException.Osrm? {
    val code = root.optString("code", "Ok")
    if (code == "Ok") return null
    return NavException.Osrm(code, root.optString("message", ""), statusCode)
}
