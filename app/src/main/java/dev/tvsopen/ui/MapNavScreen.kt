// In-app navigation: OpenStreetMap view + OSRM route + our own maneuver
// engine feeding the same Session HUD the provider-notification path uses.
// No Google account, no API key: tiles/search/routing hit the fixed public
// OSM/OSRM/Nominatim hosts from dev.tvsopen.nav.maps.NavRepository.
//
// Layout is deliberately overlay-based: the map is full-bleed and every
// control floats over it (search pill, maneuver banner, primary action,
// remaining pill, zoom/recenter rail, overflow menu). Stacking panels in a
// column squeezed the map to a strip, especially in landscape.

package dev.tvsopen.ui

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.tvsopen.nav.NavShortCodes
import dev.tvsopen.nav.maps.LatLon
import dev.tvsopen.nav.maps.NAV_USER_AGENT
import dev.tvsopen.nav.maps.NavRepository
import dev.tvsopen.nav.maps.NavProgress
import dev.tvsopen.nav.maps.PlaceResult
import dev.tvsopen.nav.maps.RouteData
import dev.tvsopen.nav.maps.UrlConnectionHttpGet
import dev.tvsopen.nav.maps.VoiceGuide
import dev.tvsopen.nav.maps.progressAt
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.session.Session
import dev.tvsopen.ui.theme.ThemeMode
import dev.tvsopen.ui.theme.ThemePrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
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

/** Status shown until the first GPS fix; replaced once a fix arrives. */
private const val WAITING_FOR_GPS = "Waiting for GPS fix — turn Location on if this stays"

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
    var status by remember { mutableStateOf(WAITING_FOR_GPS) }
    var destination by remember { mutableStateOf<LatLon?>(null) }
    var destLabel by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<PlaceResult>>(emptyList()) }
    var recents by remember {
        // Older builds recorded dropped pins as recents; don't show those.
        mutableStateOf(prefs.recentDestinations.filter { !it.startsWith("Dropped pin|") })
    }
    var searchOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var showSteps by remember { mutableStateOf(false) }
    var routes by remember { mutableStateOf<List<RouteData>>(emptyList()) }
    var routeIdx by remember { mutableStateOf(0) }
    val route = routes.getOrNull(routeIdx)
    var myLoc by remember { mutableStateOf<LatLon?>(null) }
    var speedKmh by remember { mutableStateOf(0f) }
    var bearingDeg by remember { mutableStateOf<Float?>(null) }
    var navigating by remember { mutableStateOf(false) }
    var follow by rememberSaveable { mutableStateOf(true) }
    var progress by remember { mutableStateOf<NavProgress?>(null) }
    // Last along-route position for THIS route object: feeds the hinted
    // projection so parallel/looping geometry cannot snap progress across
    // the route. Resets automatically on reroute/alternative switch.
    var lastAlongM by remember(route) { mutableStateOf<Double?>(null) }
    var offSinceMs by remember { mutableStateOf<Long?>(null) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    val voice = remember { VoiceGuide(ctx) }
    val navRepo = remember { NavRepository(UrlConnectionHttpGet, NAV_USER_AGENT) }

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

    // Last time a genuine single-finger pan passed touch slop (set by the
    // MapView touch listener, cleared whenever follow is (re)enabled).
    // onScroll cancels follow ONLY when this is set: programmatic centring
    // also fires onScroll, and the initial factory/LaunchedEffect centres
    // can be dispatched asynchronously >500 ms later (observed on device:
    // Follow switched itself Off before anyone touched the map), which a
    // pure timestamp guard cannot tell from a user pan.
    val userPanningRef = remember { LongArray(1) }
    fun centerProgrammatic(map: MapView, at: LatLon) {
        lastProgrammaticRef[0] = System.currentTimeMillis()
        map.controller.setCenter(GeoPoint(at.lat, at.lon))
    }

    fun setDestination(label: String, at: LatLon) {
        destination = at
        destLabel = label
        searchResults = emptyList()
        searchOpen = false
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
                if (status == WAITING_FOR_GPS) {
                    status = "Search a destination to start"
                }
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
            if (status == WAITING_FOR_GPS) {
                status = "Search a destination to start"
            }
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
    //
    // The 1 s tick matters: the effect below is keyed on myLoc, and a fix
    // equal to the previous one (rider stationary, provider repeating a
    // fix) does not relaunch it — so the off-route timer would never fire
    // for a rider stopped off-route. Ticking on time as well as on fixes
    // keeps reroute (and the ETA clock) alive regardless of the fix stream.
    var engineTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(navigating, route) {
        while (navigating && route != null) {
            kotlinx.coroutines.delay(1_000)
            engineTick++
        }
    }
    LaunchedEffect(myLoc, route, navigating, engineTick) {
        val r = route
        val at = myLoc
        if (navigating && r != null && at != null) {
            val p = progressAt(r, at, lastAlongM)
            lastAlongM = p.alongM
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
                            val rs = navRepo.fetchRoutes(at, dest)
                            // The rider may have pressed Stop while the
                            // reroute was in flight; don't resurrect a route
                            // (or lie in the status line) they just stopped.
                            if (!navigating) return@launch
                            routes = rs
                            routeIdx = 0
                            status = "Navigating to $destLabel"
                        } catch (e: CancellationException) {
                            throw e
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

    // Shared by the Search button and the keyboard's search action — the
    // on-screen button alone meant the IME "search" key did nothing.
    fun runSearch() {
        if (query.isBlank()) return
        status = "Searching…"
        scope.launch {
            try {
                val hits = navRepo.searchPlaces(query)
                if (hits.isEmpty()) {
                    searchResults = emptyList()
                    status = "Place not found"
                } else {
                    searchResults = hits
                    status = "Tap a result"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Search failed: ${e.message}"
            }
        }
    }

    fun startNavigation() {
        val from = myLoc ?: return
        val to = destination ?: return
        status = "Routing…"
        scope.launch {
            try {
                val rs = navRepo.fetchRoutes(from, to)
                routes = rs
                routeIdx = 0
                navigating = true
                searchOpen = false
                userPanningRef[0] = 0
                offSinceMs = null
                status = "Navigating to $destLabel"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Routing failed: ${e.message}"
            }
        }
    }

    // ---- Full-bleed map with floating overlays ---------------------------
    // Everything except the map itself is a small pill/card anchored to an
    // edge, so the map keeps the whole screen in portrait AND landscape.
    Box(Modifier.fillMaxSize()) {
        // NOTE: CARTO dark tiles now require an API key (watermarked
        // "API KEY REQUIRED" tiles in testing), so both themes use the
        // standard keyless OSM tiles; only the app chrome goes dark.
        key(darkTiles) {
            AndroidView(
                // Clip: heading rotation draws the map outside its
                // layout bounds, which would cover the overlays.
                modifier = Modifier.fillMaxSize().clipToBounds(),
                factory = { context ->
                    Configuration.getInstance().userAgentValue = context.packageName
                    MapView(context).apply {
                        // Pinch-to-zoom is OFF by default in osmdroid:
                        // setMultiTouchControls(true) creates the
                        // MultiTouchController that handles it.
                        setMultiTouchControls(true)
                        // Record genuine pans: a single-finger drag past
                        // touch slop. Pinch (2 pointers) and taps don't
                        // count — zooming must not cancel follow. Returning
                        // false leaves the event for osmdroid's own handling.
                        val touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop
                        var downX = 0f
                        var downY = 0f
                        setOnTouchListener { _, ev ->
                            when (ev.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    downX = ev.x
                                    downY = ev.y
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    if (ev.pointerCount == 1 &&
                                        kotlin.math.hypot(ev.x - downX, ev.y - downY) > touchSlopPx
                                    ) {
                                        userPanningRef[0] = System.currentTimeMillis()
                                    }
                                }
                            }
                            false
                        }
                        // Panning stops follow mode (like Google Maps):
                        // without this the camera yanked the user back to
                        // their position on every GPS tick, making the map
                        // impossible to explore. Zoom does not cancel follow.
                        addMapListener(object : org.osmdroid.events.MapAdapter() {
                            override fun onScroll(event: org.osmdroid.events.ScrollEvent): Boolean {
                                // Cancel follow only for a genuine user pan:
                                // a pan was recorded AND this scroll is not
                                // the echo of our own recent centring. The
                                // pan flag is cleared whenever follow is
                                // re-enabled, so echoes of the recenter jump
                                // itself can't re-cancel it.
                                val now = System.currentTimeMillis()
                                if (userPanningRef[0] > 0 &&
                                    now - lastProgrammaticRef[0] > 500
                                ) {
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
                        } else {
                            // Follow off (or not navigating): north-up for
                            // exploring. Without this the map kept the last
                            // heading-up rotation forever after a pan
                            // cancelled follow.
                            map.setMapOrientation(0f)
                        }
                    }
                    map.invalidate()
                },
            )
        }

        // Top edge: Close / destination-or-search / Menu, then (when
        // relevant) the search card, the status chip and the maneuver banner.
        Column(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Surface(tonalElevation = 4.dp) {
                    TextButton(onClick = { stopNav(); onClose() }) { Text("Close") }
                }
                if (!navigating) {
                    Surface(tonalElevation = 4.dp) {
                        TextButton(onClick = { searchOpen = !searchOpen }) {
                            Text(if (searchOpen) "Hide search" else "Search destination")
                        }
                    }
                } else {
                    Surface(tonalElevation = 4.dp) {
                        Text(
                            "To: $destLabel",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        )
                    }
                }
                Box {
                    Surface(tonalElevation = 4.dp) {
                        TextButton(onClick = { menuOpen = true }) { Text("Menu") }
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(if (follow) "Follow: On" else "Follow: Off") },
                            onClick = {
                                follow = !follow
                                if (follow) userPanningRef[0] = 0
                                menuOpen = false
                            },
                        )
                        if (route != null) {
                            DropdownMenuItem(
                                text = { Text("Steps") },
                                onClick = {
                                    showSteps = true
                                    menuOpen = false
                                },
                            )
                        }
                        routes.forEachIndexed { i, r ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "Route ${i + 1} · ${fmtDistance(r.totalDistanceM)} · " +
                                            "${(r.totalDurationS / 60).toInt()} min" +
                                            (if (i == routeIdx) " ✓" else "")
                                    )
                                },
                                onClick = {
                                    routeIdx = i
                                    // Off-route timer was running against the
                                    // old route; don't let it fire a reroute
                                    // on this one.
                                    offSinceMs = null
                                    menuOpen = false
                                },
                            )
                        }
                        if (navigating) {
                            DropdownMenuItem(
                                text = { Text("Stop navigation") },
                                onClick = {
                                    stopNav()
                                    status = "Stopped"
                                    menuOpen = false
                                },
                            )
                        }
                    }
                }
            }

            if (!navigating && searchOpen) {
                Surface(tonalElevation = 4.dp, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(8.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                label = { Text("Destination") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                                modifier = Modifier.weight(1f),
                            )
                            Button(onClick = { runSearch() }) { Text("Search") }
                        }
                        if (searchResults.isNotEmpty()) {
                            Column(
                                Modifier.heightIn(max = 240.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                searchResults.forEach { hit ->
                                    TextButton(onClick = { setDestination(hit.label, hit.at) }) {
                                        Text(hit.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
                                            if (lat != null && lon != null) {
                                                setDestination(label, LatLon(lat, lon))
                                            }
                                        },
                                        label = { Text("Recent: $label") },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Status chip: always visible before navigating (search/routing
            // feedback); while navigating only when something changed
            // (rerouting / failure), since "Navigating to X" duplicates the
            // destination pill.
            val showStatus = !navigating ||
                status.startsWith("Rerout") ||
                status.contains("failed", ignoreCase = true)
            if (showStatus && status.isNotBlank()) {
                Surface(tonalElevation = 4.dp) {
                    Text(
                        status,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            // Maneuver banner: the one big element worth its space while
            // riding — compact, one line each for distance and instruction.
            progress?.takeIf { navigating }?.let { p ->
                Surface(
                    tonalElevation = 4.dp,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            NavShortCodes.uiArrow(p.pictogram),
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                fmtDistance(p.distanceMeters.toDouble()),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                p.instruction,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        // Right edge: zoom + recenter rail, thumb-reachable mid-map.
        Column(
            Modifier.align(Alignment.CenterEnd).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            OutlinedButton(onClick = { mapViewRef?.controller?.zoomIn() }) { Text("+") }
            OutlinedButton(onClick = { mapViewRef?.controller?.zoomOut() }) { Text("−") }
            OutlinedButton(
                onClick = {
                    follow = true
                    userPanningRef[0] = 0
                    val at = myLoc
                    val map = mapViewRef
                    if (at != null && map != null) centerProgrammatic(map, at)
                },
            ) { Text("◎") }
        }

        // Bottom-left: the primary action, one tap, out of the map's way.
        Box(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
            if (!navigating) {
                Button(
                    enabled = myLoc != null && destination != null,
                    onClick = { startNavigation() },
                ) { Text("Start") }
            } else {
                OutlinedButton(onClick = { stopNav(); status = "Stopped" }) { Text("Stop") }
            }
        }

        // Bottom-center: remaining / ETA / speed, one compact pill.
        if (navigating) {
            val p = progress
            Surface(
                tonalElevation = 4.dp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
            ) {
                Text(
                    "Remaining ${fmtDistance(p?.remainingMeters ?: 0.0)} · ETA " +
                        "${fmtClockEta(p?.etaMinutes ?: 0)} · ${speedKmh.toInt()} km/h",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }

    // Steps live in a dialog now, not a permanent strip under the map.
    if (showSteps) {
        route?.let { r ->
            AlertDialog(
                onDismissRequest = { showSteps = false },
                title = { Text("Steps") },
                text = {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                        items(r.steps) { step ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    step.instruction,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    fmtDistance(step.distanceM),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showSteps = false }) { Text("Close") }
                },
            )
        }
    }
}
