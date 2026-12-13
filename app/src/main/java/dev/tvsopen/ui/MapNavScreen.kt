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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.tvsopen.nav.NavShortCodes
import dev.tvsopen.nav.maps.LatLon
import dev.tvsopen.nav.maps.NavProgress
import dev.tvsopen.nav.maps.PlaceResult
import dev.tvsopen.nav.maps.RouteData
import dev.tvsopen.nav.maps.VoiceGuide
import dev.tvsopen.nav.maps.fetchRoutes
import dev.tvsopen.nav.maps.progressAt
import dev.tvsopen.nav.maps.searchPlaces
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.session.Session
import dev.tvsopen.ui.theme.ThemeMode
import dev.tvsopen.ui.theme.ThemePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Provider tag published into Session HUD for in-app navigation. */
private const val IN_APP_PROVIDER = "in-app"

private fun fmtDistance(m: Double): String =
    if (m < 1000) "${m.toInt()} m" else String.format(Locale.US, "%.1f km", m / 1000)

private fun fmtClockEta(etaMinutes: Int): String {
    val at = System.currentTimeMillis() + etaMinutes * 60_000L
    return SimpleDateFormat("h:mm a", Locale.US).format(Date(at))
}

@SuppressLint("MissingPermission")
@Composable
fun MapNavScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { RidePrefs.load(ctx) }
    var query by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("Search a destination to start") }
    var destination by remember { mutableStateOf<LatLon?>(null) }
    var destLabel by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<PlaceResult>>(emptyList()) }
    var recents by remember {
        // Older builds recorded dropped pins as recents; don't show those.
        mutableStateOf(prefs.recentDestinations.filter { !it.startsWith("Dropped pin|") })
    }
    var routes by remember { mutableStateOf<List<RouteData>>(emptyList()) }
    var routeIdx by remember { mutableStateOf(0) }
    val route = routes.getOrNull(routeIdx)
    var myLoc by remember { mutableStateOf<LatLon?>(null) }
    var speedKmh by remember { mutableStateOf(0f) }
    var bearingDeg by remember { mutableStateOf<Float?>(null) }
    var navigating by remember { mutableStateOf(false) }
    var follow by rememberSaveable { mutableStateOf(true) }
    var progress by remember { mutableStateOf<NavProgress?>(null) }
    var offSinceMs by remember { mutableStateOf<Long?>(null) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    val voice = remember { VoiceGuide(ctx) }

    val darkTiles = when (ThemePrefs.mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.AUTO -> isSystemInDarkTheme()
    }

    fun stopNav(clearHud: Boolean = true) {
        navigating = false
        routes = emptyList()
        routeIdx = 0
        progress = null
        offSinceMs = null
        if (clearHud && Session.hud.value.provider == IN_APP_PROVIDER) {
            Session.onHud { it.copy(active = false) }
        }
    }

    // Last programmatic camera centre, used to tell our own setCenter calls
    // apart from user pans in the MapListener (both fire onScroll).
    // Initialised to now so the factory's first setCenter (which also
    // fires onScroll) is treated as programmatic, not a user pan.
    val lastProgrammaticRef = remember { longArrayOf(System.currentTimeMillis()) }
    fun centerProgrammatic(map: MapView, at: LatLon) {
        lastProgrammaticRef[0] = System.currentTimeMillis()
        map.controller.setCenter(GeoPoint(at.lat, at.lon))
    }

    fun setDestination(label: String, at: LatLon) {
        destination = at
        destLabel = label
        searchResults = emptyList()
        status = "Found: $label"
        // Dropped pins are exploratory taps, not places worth recalling:
        // recording each one flooded Recents with identical labels.
        if (label != "Dropped pin") {
            prefs.addRecentDestination("$label|${at.lat},${at.lon}")
            recents = prefs.recentDestinations
        }
    }

    BackHandler { stopNav(); onClose() }
    DisposableEffect(Unit) {
        onDispose { stopNav(); voice.shutdown() }
    }

    // Osmdroid asks hosts to forward resume/pause to the MapView.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(mapViewRef, lifecycleOwner) {
        val map = mapViewRef
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> map?.onResume()
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> map?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // GPS follow (mock locations arrive through the same providers).
    DisposableEffect(Unit) {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                myLoc = LatLon(location.latitude, location.longitude)
                if (location.hasSpeed()) speedKmh = location.speed * 3.6f
                if (location.hasBearing() && location.speed > 1f) {
                    bearingDeg = location.bearing
                }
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

    // Center on GPS once when the first fix arrives; after that, only the
    // recenter button (or follow-while-navigating) moves the camera.
    var centeredInitially by remember { mutableStateOf(false) }
    LaunchedEffect(myLoc) {
        val at = myLoc
        if (at != null && !centeredInitially) {
            mapViewRef?.let { centerProgrammatic(it, at) }
            centeredInitially = true
        }
    }

    // Engine tick: publish the current instruction into Session HUD, which
    // NavigationBridge mirrors to the cluster exactly like a provider post.
    // Also speaks thresholds and reroutes when well off the route.
    LaunchedEffect(myLoc, route, navigating) {
        val r = route
        val at = myLoc
        if (navigating && r != null && at != null) {
            val p = progressAt(r, at)
            progress = p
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
            voice.maybeAnnounce(p)
            val dest = destination
            if (p.offRouteM > 60.0 && dest != null) {
                val now = System.currentTimeMillis()
                val since = offSinceMs
                if (since == null) {
                    offSinceMs = now
                } else if (now - since > 10_000) {
                    offSinceMs = null
                    status = "Rerouting…"
                    scope.launch {
                        try {
                            val rs = withContext(Dispatchers.IO) {
                                fetchRoutes(at, dest, ctx.packageName)
                            }
                            routes = rs
                            routeIdx = 0
                            status = "Navigating to $destLabel"
                        } catch (e: Exception) {
                            status = "Reroute failed: ${e.message}"
                        }
                    }
                }
            } else {
                offSinceMs = null
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("In-app navigation", style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = { stopNav(); onClose() }) { Text("Close") }
        }
        // Search block collapses once navigation starts: the map and the
        // maneuver banner get the space, and the destination stays named.
        if (!navigating) {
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
                            val hits = withContext(Dispatchers.IO) {
                                searchPlaces(query, ctx.packageName)
                            }
                            if (hits.isEmpty()) {
                                searchResults = emptyList()
                                status = "Place not found"
                            } else {
                                searchResults = hits
                                status = "Tap a result"
                            }
                        } catch (e: Exception) {
                            status = "Search failed: ${e.message}"
                        }
                    }
                },
            ) { Text("Search") }
        }
        if (searchResults.isNotEmpty()) {
            Column {
                searchResults.forEach { hit ->
                    TextButton(onClick = { setDestination(hit.label, hit.at) }) {
                        Text(hit.label)
                    }
                }
            }
        } else if (query.isBlank() && recents.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(recents) { entry ->
                    val label = entry.substringBefore("|")
                    FilterChip(
                        selected = false,
                        onClick = {
                            val parts = entry.substringAfter("|").split(",")
                            val lat = parts.getOrNull(0)?.toDoubleOrNull()
                            val lon = parts.getOrNull(1)?.toDoubleOrNull()
                            if (lat != null && lon != null) setDestination(label, LatLon(lat, lon))
                        },
                        label = { Text("Recent: $label") },
                    )
                }
            }
        }
        } else {
            Text("To: $destLabel", style = MaterialTheme.typography.bodyMedium)
        }
        Text(status, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = myLoc != null && destination != null && !navigating,
                onClick = {
                    val from = myLoc ?: return@Button
                    val to = destination ?: return@Button
                    status = "Routing…"
                    scope.launch {
                        try {
                            val rs = withContext(Dispatchers.IO) {
                                fetchRoutes(from, to, ctx.packageName)
                            }
                            routes = rs
                            routeIdx = 0
                            navigating = true
                            offSinceMs = null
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
            OutlinedButton(onClick = { follow = !follow }) {
                Text(if (follow) "Follow: On" else "Follow: Off")
            }
        }
        if (routes.size > 1) {
            Spacer(Modifier.height(4.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(routes) { i, r ->
                    FilterChip(
                        selected = i == routeIdx,
                        onClick = { routeIdx = i },
                        label = {
                            Text(
                                "Route ${i + 1} · ${fmtDistance(r.totalDistanceM)} · " +
                                    "${(r.totalDurationS / 60).toInt()} min",
                            )
                        },
                    )
                }
            }
        }
        progress?.takeIf { navigating }?.let { p ->
            Spacer(Modifier.height(8.dp))
            Surface(
                tonalElevation = 4.dp,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        NavShortCodes.uiArrow(p.pictogram),
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.weight(0.02f))
                    Column(Modifier.weight(1f)) {
                        Text(
                            fmtDistance(p.distanceMeters.toDouble()),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(p.instruction, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            // NOTE: CARTO dark tiles now require an API key (watermarked
            // "API KEY REQUIRED" tiles in testing), so both themes use the
            // standard keyless OSM tiles; only the app chrome goes dark.
            key(darkTiles) {
                AndroidView(
                    // Clip: heading rotation draws the map outside its
                    // layout bounds, which would cover the banner/buttons.
                    modifier = Modifier.fillMaxSize().clipToBounds(),
                    factory = { context ->
                        Configuration.getInstance().userAgentValue = context.packageName
                        MapView(context).apply {
                            // Pinch-to-zoom is OFF by default in osmdroid:
                            // setMultiTouchControls(true) creates the
                            // MultiTouchController that handles it.
                            setMultiTouchControls(true)
                            // Panning stops follow mode (like Google Maps):
                            // without this the camera yanked the user back
                            // to their position on every GPS tick, making
                            // the map impossible to explore. Zoom does not
                            // cancel follow.
                            addMapListener(object : org.osmdroid.events.MapAdapter() {
                                override fun onScroll(event: org.osmdroid.events.ScrollEvent): Boolean {
                                    // Ignore the scroll events our own
                                    // programmatic centering causes; only a
                                    // genuine user pan cancels follow.
                                    if (System.currentTimeMillis() - lastProgrammaticRef[0] > 500) {
                                        follow = false
                                    }
                                    return false
                                }
                            })
                            setTileSource(TileSourceFactory.MAPNIK)
                            controller.setZoom(15.0)
                            controller.setCenter(GeoPoint(11.25, 75.78))
                            mapViewRef = this
                        }
                    },
                    update = { map ->
                        map.overlays.clear()
                        map.overlays.add(0, MapEventsOverlay(object : MapEventsReceiver {
                            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                                if (navigating) return false
                                setDestination("Dropped pin", LatLon(p.latitude, p.longitude))
                                return true
                            }
                            override fun longPressHelper(p: GeoPoint): Boolean = false
                        }))
                        route?.let { r ->
                            map.overlays.add(Polyline(map).apply {
                                setPoints(r.points.map { GeoPoint(it.lat, it.lon) })
                            })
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
                            // Follow only drives the camera while navigating;
                            // before that the rider explores freely (the
                            // recenter button jumps back to GPS position).
                            if (follow && navigating) {
                                centerProgrammatic(map, at)
                                val b = bearingDeg
                                map.setMapOrientation(if (b != null) -b else 0f)
                            }
                        }
                        map.invalidate()
                    },
                )
            }
            Column(
                Modifier.align(Alignment.TopEnd).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(onClick = { mapViewRef?.controller?.zoomIn() }) { Text("+") }
                OutlinedButton(onClick = { mapViewRef?.controller?.zoomOut() }) { Text("−") }
                OutlinedButton(
                    onClick = {
                        follow = true
                        val at = myLoc
                        val map = mapViewRef
                        if (at != null && map != null) centerProgrammatic(map, at)
                    },
                ) { Text("◎") }
            }
        }
        if (navigating) {
            val p = progress
            Text(
                "Remaining ${fmtDistance(p?.remainingMeters ?: 0.0)} · ETA " +
                    "${fmtClockEta(p?.etaMinutes ?: 0)} · ${speedKmh.toInt()} km/h",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        route?.let { r ->
            Spacer(Modifier.height(4.dp))
            Text("Steps", style = MaterialTheme.typography.titleSmall)
            LazyColumn(Modifier.height(130.dp)) {
                items(r.steps) { step ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(step.instruction, style = MaterialTheme.typography.bodySmall)
                        Text(fmtDistance(step.distanceM), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
