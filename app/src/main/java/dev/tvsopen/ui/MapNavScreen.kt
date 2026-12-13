// In-app navigation: OpenStreetMap view + OSRM route + our own maneuver
// engine feeding the same Session HUD the provider-notification path uses.
// No Google account, no API key: tiles/search/routing hit the fixed public
// OSM/OSRM/Nominatim hosts from dev.tvsopen.nav.maps.MapNetwork.

package dev.tvsopen.ui

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.tvsopen.nav.maps.LatLon
import dev.tvsopen.nav.maps.RouteData
import dev.tvsopen.nav.maps.fetchRoute
import dev.tvsopen.nav.maps.progressAt
import dev.tvsopen.nav.maps.searchPlace
import dev.tvsopen.session.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline

/** Provider tag published into Session HUD for in-app navigation. */
private const val IN_APP_PROVIDER = "in-app"

@SuppressLint("MissingPermission")
@Composable
fun MapNavScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Search a destination to start") }
    var destination by remember { mutableStateOf<LatLon?>(null) }
    var destLabel by remember { mutableStateOf("") }
    var route by remember { mutableStateOf<RouteData?>(null) }
    var myLoc by remember { mutableStateOf<LatLon?>(null) }
    var navigating by remember { mutableStateOf(false) }

    fun stopNav(clearHud: Boolean = true) {
        navigating = false
        route = null
        if (clearHud && Session.hud.value.provider == IN_APP_PROVIDER) {
            Session.onHud { it.copy(active = false) }
        }
    }

    BackHandler { stopNav(); onClose() }
    DisposableEffect(Unit) {
        onDispose { stopNav() }
    }

    // GPS follow (mock locations arrive through the same providers).
    DisposableEffect(Unit) {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                myLoc = LatLon(location.latitude, location.longitude)
            }
        }
        try {
            lm?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 1f, listener)
        } catch (e: SecurityException) {
            status = "Location permission needed for in-app navigation"
        } catch (e: Exception) {
            status = "Location unavailable: ${e.message}"
        }
        val last = try {
            lm?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm?.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        } catch (e: SecurityException) {
            null
        }
        if (last != null && myLoc == null) {
            myLoc = LatLon(last.latitude, last.longitude)
        }
        onDispose { runCatching { lm?.removeUpdates(listener) } }
    }

    // Engine tick: publish the current instruction into Session HUD, which
    // NavigationBridge mirrors to the cluster exactly like a provider post.
    LaunchedEffect(myLoc, route, navigating) {
        val r = route
        val at = myLoc
        if (navigating && r != null && at != null) {
            val p = progressAt(r, r.alongM(at))
            Session.onHud {
                it.copy(
                    active = true,
                    instructionTitle = p.instruction,
                    street = p.street,
                    distanceMeters = p.distanceMeters,
                    etaMinutes = p.etaMinutes,
                    pictogramId = p.pictogram,
                    provider = IN_APP_PROVIDER,
                )
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("In-app navigation", style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { stopNav(); onClose() }) { Text("Close") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Destination") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    if (query.isBlank()) return@Button
                    status = "Searching…"
                    scope.launch {
                        try {
                            val hit = withContext(Dispatchers.IO) {
                                searchPlace(query, ctx.packageName)
                            }
                            if (hit == null) {
                                status = "Place not found"
                            } else {
                                destination = hit.at
                                destLabel = hit.label
                                status = "Found: ${hit.label}"
                            }
                        } catch (e: Exception) {
                            status = "Search failed: ${e.message}"
                        }
                    }
                },
            ) { Text("Search") }
        }
        Text(status, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = myLoc != null && destination != null && !navigating,
                onClick = {
                    val from = myLoc ?: return@Button
                    val to = destination ?: return@Button
                    status = "Routing…"
                    scope.launch {
                        try {
                            val r = withContext(Dispatchers.IO) {
                                fetchRoute(from, to, ctx.packageName)
                            }
                            route = r
                            navigating = true
                            status = "Navigating to $destLabel"
                        } catch (e: Exception) {
                            status = "Routing failed: ${e.message}"
                        }
                    }
                },
            ) { Text("Start") }
            OutlinedButton(enabled = navigating, onClick = { stopNav(); status = "Stopped" }) {
                Text("Stop")
            }
        }
        Spacer(Modifier.height(8.dp))
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                Configuration.getInstance().userAgentValue = context.packageName
                MapView(context).apply {
                    setTileSource(TileSourceFactory.MAPNIK)
                    controller.setZoom(15.0)
                    controller.setCenter(GeoPoint(11.25, 75.78))
                }
            },
            update = { map ->
                map.overlays.clear()
                route?.let { r ->
                    val line = Polyline(map).apply {
                        setPoints(r.points.map { GeoPoint(it.lat, it.lon) })
                    }
                    map.overlays.add(line)
                }
                destination?.let { d ->
                    map.overlays.add(Marker(map).apply {
                        position = GeoPoint(d.lat, d.lon)
                        title = destLabel
                    })
                }
                myLoc?.let { at ->
                    map.overlays.add(Marker(map).apply {
                        position = GeoPoint(at.lat, at.lon)
                        title = "You"
                    })
                    if (navigating) map.controller.setCenter(GeoPoint(at.lat, at.lon))
                }
                map.invalidate()
            },
        )
    }
}
