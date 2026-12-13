// Network calls for in-app navigation: Nominatim place search and OSRM
// routing. This is the ONLY package in the app that opens connections,
// which is what the INTERNET permission in the manifest is for. Hosts are
// fixed (no user-supplied endpoints, no API keys, no TVS contact).
//
// Callers run these on Dispatchers.IO; every function here blocks.

package dev.tvsopen.nav.maps

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** A place-search result. */
data class PlaceResult(val label: String, val at: LatLon)

private fun httpGet(url: String, userAgent: String): String {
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
        check(code in 200..299) { "HTTP $code from ${URL(url).host}" }
        return body
    } finally {
        conn.disconnect()
    }
}

/** Search OpenStreetMap Nominatim for [query]; first result or null. */
fun searchPlace(query: String, userAgent: String): PlaceResult? {
    val q = URLEncoder.encode(query.trim(), "UTF-8")
    val url = "https://nominatim.openstreetmap.org/search?format=json&limit=1&q=$q"
    val arr = JSONArray(httpGet(url, userAgent))
    if (arr.length() == 0) return null
    val hit = arr.getJSONObject(0)
    val lat = hit.optString("lat").toDoubleOrNull() ?: return null
    val lon = hit.optString("lon").toDoubleOrNull() ?: return null
    val label = hit.optString("display_name", query).substringBefore(",")
    return PlaceResult(label, LatLon(lat, lon))
}

/** Driving route with steps from the public OSRM demo server. */
fun fetchRoute(from: LatLon, to: LatLon, userAgent: String): RouteData {
    val coords = "${from.lon},${from.lat};${to.lon},${to.lat}"
    val url = "https://router.project-osrm.org/route/v1/driving/$coords" +
        "?overview=full&geometries=geojson&steps=true"
    return parseRouteJson(httpGet(url, userAgent))
}
