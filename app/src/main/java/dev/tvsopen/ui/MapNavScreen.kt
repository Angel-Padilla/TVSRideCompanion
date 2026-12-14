// In-app navigation: OpenStreetMap view + OSRM route + our own maneuver
// engine feeding the same Session HUD the provider-notification path uses.
// No Google account, no API key: tiles/search/routing hit the fixed public
// OSM/OSRM/Nominatim hosts from dev.tvsopen.nav.maps.NavRepository.
//
// This file renders MapNavViewModel's state and forwards events to it; the
// engine (GPS, routing, reroute, HUD, voice, recents) lives there so a
// configuration change does not end the ride.
//
// Layout is deliberately overlay-based: the map is full-bleed and every
// control floats over it (search pill, maneuver banner, primary action,
// remaining pill, zoom/recenter rail, overflow menu). Stacking panels in a
// column squeezed the map to a strip, especially in landscape.

package dev.tvsopen.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.tvsopen.nav.NavShortCodes
import dev.tvsopen.nav.maps.LatLon
import dev.tvsopen.nav.maps.RouteData
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polyline

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * The overlays of one MapView, kept across updates so a tick moves a
 * marker instead of rebuilding every overlay (and re-projecting the whole
 * route polyline) once a second.
 */
private class MapOverlays {
    var events: MapEventsOverlay? = null
    var routeLine: Polyline? = null
    var lineRoute: RouteData? = null
    var destMarker: Marker? = null
    var destAt: LatLon? = null
    var meMarker: Marker? = null
    var meAt: LatLon? = null

    fun all(): List<Overlay> = listOfNotNull(events, routeLine, destMarker, meMarker)
}

@Composable
fun MapNavScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val vm: MapNavViewModel = viewModel(
        factory = remember { MapNavViewModel.factory(ctx.applicationContext as Application) },
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val route = state.route
    val navigating = state.navigating
    var query by rememberSaveable { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var showSteps by remember { mutableStateOf(false) }
    var follow by rememberSaveable { mutableStateOf(true) }
    var mapViewRef by remember { mutableStateOf<MapView?>(null) }
    val overlays = remember { MapOverlays() }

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

    fun leave() {
        vm.close()
        onClose()
    }

    BackHandler { leave() }
    // GPS and TTS start with the screen and stop when the rider leaves it.
    // A configuration change recreates the activity and disposes this
    // composition, but the ViewModel (and the ride) carries on.
    DisposableEffect(vm) {
        vm.onScreenShown()
        onDispose {
            if (ctx.findActivity()?.isChangingConfigurations != true) vm.close()
        }
    }

    // A started navigation is a fresh follow session: forget any pan
    // recorded before it.
    LaunchedEffect(navigating) {
        if (navigating) userPanningRef[0] = 0
    }

    // Osmdroid asks hosts to forward resume/pause to the MapView; the
    // matching pause and detach on removal are in the AndroidView's onRelease.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(mapViewRef, lifecycleOwner) {
        val map = mapViewRef
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> map?.onResume()
                Lifecycle.Event.ON_PAUSE -> map?.onPause()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Center on GPS once when the first fix arrives; after that, only the
    // recenter button (or follow-while-navigating) moves the camera.
    LaunchedEffect(state.myLoc, mapViewRef) {
        val at = state.myLoc
        val map = mapViewRef
        if (at != null && map != null && !vm.centeredInitially) {
            centerProgrammatic(map, at)
            vm.centeredInitially = true
        }
    }

    // ---- Full-bleed map with floating overlays ---------------------------
    // Everything except the map itself is a small pill/card anchored to an
    // edge, so the map keeps the whole screen in portrait AND landscape.
    Box(Modifier.fillMaxSize()) {
        // CARTO dark tiles now require an API key (watermarked "API KEY
        // REQUIRED" tiles in testing), so both themes use the standard
        // keyless OSM tiles; only the app chrome goes dark. The MapView is
        // therefore not keyed on the theme.
        AndroidView(
            // Clip: heading rotation draws the map outside its
            // layout bounds, which would cover the overlays.
            modifier = Modifier.fillMaxSize().clipToBounds(),
            factory = { context ->
                Configuration.getInstance().userAgentValue = context.packageName
                MapView(context).apply {
                    // Detach is explicit, in onRelease below, rather than
                    // implied by every detach from the window.
                    setDestroyMode(false)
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
                    // A MapView rebuilt after a configuration change picks
                    // up where the last one was; a fresh visit starts here.
                    val cam = vm.camera
                    controller.setZoom(cam?.zoom ?: 15.0)
                    controller.setCenter(GeoPoint(cam?.center?.lat ?: 11.25, cam?.center?.lon ?: 75.78))
                    mapViewRef = this
                }
            },
            update = { map ->
                val events = overlays.events ?: MapEventsOverlay(object : MapEventsReceiver {
                    override fun singleTapConfirmedHelper(p: GeoPoint): Boolean =
                        vm.onMapTap(LatLon(p.latitude, p.longitude))

                    override fun longPressHelper(p: GeoPoint): Boolean = false
                }).also { overlays.events = it }

                // Route line: one Polyline, re-pointed only when the route
                // object changes (start, reroute, alternative).
                if (route == null) {
                    overlays.lineRoute = null
                } else if (route !== overlays.lineRoute) {
                    val line = overlays.routeLine ?: Polyline(map).also { overlays.routeLine = it }
                    line.setPoints(route.points.map { GeoPoint(it.lat, it.lon) })
                    overlays.lineRoute = route
                }

                val dest = state.destination
                val destMarker = dest?.let { d ->
                    val m = overlays.destMarker ?: Marker(map).also { overlays.destMarker = it }
                    if (d != overlays.destAt) {
                        m.position = GeoPoint(d.lat, d.lon)
                        overlays.destAt = d
                    }
                    if (m.title != state.destLabel) m.title = state.destLabel
                    m
                }

                val at = state.myLoc
                val meMarker = at?.let { a ->
                    val m = overlays.meMarker ?: Marker(map).also {
                        it.title = "You"
                        overlays.meMarker = it
                    }
                    if (a != overlays.meAt) {
                        m.position = GeoPoint(a.lat, a.lon)
                        overlays.meAt = a
                    }
                    m
                }

                // Same z-order as ever: taps, route, destination, you.
                val wanted = listOfNotNull(
                    events,
                    overlays.routeLine?.takeIf { route != null },
                    destMarker,
                    meMarker,
                )
                if (map.overlays.toList() != wanted) {
                    map.overlays.clear()
                    map.overlays.addAll(wanted)
                }

                if (at != null) {
                    // Follow only drives the camera while navigating;
                    // before that the rider explores freely (the
                    // recenter button jumps back to GPS position).
                    if (follow && navigating) {
                        centerProgrammatic(map, at)
                        val b = state.bearingDeg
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
            onRelease = { map ->
                // Keep the camera only for the MapView that replaces this
                // one after a configuration change.
                if (ctx.findActivity()?.isChangingConfigurations == true) {
                    val c = map.mapCenter
                    vm.camera = MapCamera(LatLon(c.latitude, c.longitude), map.zoomLevelDouble)
                }
                if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    map.onPause()
                }
                // Overlays not on the map at this moment would miss the
                // detach the map gives its own.
                val onMap = map.overlays.toList()
                overlays.all().filter { o -> onMap.none { it === o } }.forEach { it.onDetach(map) }
                map.onDetach()
                if (mapViewRef === map) mapViewRef = null
            },
        )

        // Top edge: Close / destination-or-search / Menu, then (when
        // relevant) the search card, the status chip and the maneuver banner.
        Column(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Surface(tonalElevation = 4.dp) {
                    TextButton(onClick = { leave() }) { Text("Close") }
                }
                if (!navigating) {
                    Surface(tonalElevation = 4.dp) {
                        TextButton(onClick = { vm.toggleSearch() }) {
                            Text(if (state.searchOpen) "Hide search" else "Search destination")
                        }
                    }
                } else {
                    Surface(tonalElevation = 4.dp) {
                        Text(
                            "To: ${state.destLabel}",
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
                        state.routes.forEachIndexed { i, r ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        "Route ${i + 1} · ${fmtDistance(r.totalDistanceM)} · " +
                                            "${(r.totalDurationS / 60).toInt()} min" +
                                            (if (i == state.routeIdx) " ✓" else "")
                                    )
                                },
                                onClick = {
                                    vm.selectRoute(i)
                                    menuOpen = false
                                },
                            )
                        }
                        if (navigating) {
                            DropdownMenuItem(
                                text = { Text("Stop navigation") },
                                onClick = {
                                    vm.stop()
                                    menuOpen = false
                                },
                            )
                        }
                    }
                }
            }

            if (!navigating && state.searchOpen) {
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
                                keyboardActions = KeyboardActions(onSearch = { vm.runSearch(query) }),
                                modifier = Modifier.weight(1f),
                            )
                            Button(onClick = { vm.runSearch(query) }) { Text("Search") }
                        }
                        if (state.searchResults.isNotEmpty()) {
                            Column(
                                Modifier.heightIn(max = 240.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                state.searchResults.forEach { hit ->
                                    TextButton(onClick = { vm.pickResult(hit) }) {
                                        Text(hit.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        } else if (query.isBlank() && state.recents.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                // Entries are distinct (the ViewModel dedupes them).
                                items(state.recents, key = { it }) { entry ->
                                    val label = entry.substringBefore("|")
                                    FilterChip(
                                        selected = false,
                                        onClick = { vm.pickRecent(entry) },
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
            if (state.showStatus) {
                Surface(tonalElevation = 4.dp) {
                    Text(
                        state.status.text,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }

            // Maneuver banner: the one big element worth its space while
            // riding — compact, one line each for distance and instruction.
            state.progress?.takeIf { navigating }?.let { p ->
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
                    val at = state.myLoc
                    val map = mapViewRef
                    if (at != null && map != null) centerProgrammatic(map, at)
                },
            ) { Text("◎") }
        }

        // Bottom-left: the primary action, one tap, out of the map's way.
        Box(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
            if (!navigating) {
                Button(
                    enabled = state.myLoc != null && state.destination != null,
                    onClick = { vm.startNavigation() },
                ) { Text("Start") }
            } else {
                OutlinedButton(onClick = { vm.stop() }) { Text("Stop") }
            }
        }

        // Bottom-center: remaining / ETA / speed, one compact pill.
        if (navigating) {
            val p = state.progress
            Surface(
                tonalElevation = 4.dp,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
            ) {
                Text(
                    "Remaining ${fmtDistance(p?.remainingMeters ?: 0.0)} · ETA " +
                        "${fmtClockEta(p?.etaMinutes ?: 0)} · ${state.speedKmh.toInt()} km/h",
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
                        // Position plus start along the route: unique
                        // within a route.
                        itemsIndexed(r.steps, key = { i, step -> "$i@${step.startAlongM}" }) { _, step ->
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
