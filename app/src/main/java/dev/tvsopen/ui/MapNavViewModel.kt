// The in-app navigation engine behind MapNavScreen: GPS, search, routing,
// the off-route/reroute policy, HUD publishing, spoken guidance and recents.
//
// It lives in a ViewModel so a configuration change the manifest does not
// handle (dark/light switch, font scale, density, locale) recreates the
// activity without ending the ride. Only a deliberate exit (back, Close)
// or the ViewModel being cleared calls close(), which is what the old
// composable's onDispose did on every recreation.
//
// Every Android dependency sits behind a small seam (LocationSource,
// HudSink, Announcer, RecentsStore, NavRepository's HttpGet) so the policy
// runs on the JVM; see MapNavViewModelTest.

package dev.tvsopen.ui

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.tvsopen.nav.maps.LatLon
import dev.tvsopen.nav.maps.NAV_USER_AGENT
import dev.tvsopen.nav.maps.NO_ROUTES_MESSAGE
import dev.tvsopen.nav.maps.NavProgress
import dev.tvsopen.nav.maps.NavRepository
import dev.tvsopen.nav.maps.PlaceResult
import dev.tvsopen.nav.maps.RouteData
import dev.tvsopen.nav.maps.UrlConnectionHttpGet
import dev.tvsopen.nav.maps.VoiceGuide
import dev.tvsopen.nav.maps.progressAt
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.session.HudState
import dev.tvsopen.session.Session
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.CoroutineContext

/** Provider tag published into Session HUD for in-app navigation. */
internal const val IN_APP_PROVIDER = "in-app"

/** Label given to a destination picked by tapping the map. Never stored in recents. */
internal const val DROPPED_PIN = "Dropped pin"

internal fun fmtDistance(m: Double): String =
    if (m < 1000) "${m.toInt()} m" else String.format(Locale.US, "%.1f km", m / 1000)

internal fun fmtClockEta(
    etaMinutes: Int,
    nowMs: Long = System.currentTimeMillis(),
    timeZone: TimeZone = TimeZone.getDefault(),
): String {
    val at = nowMs + etaMinutes * 60_000L
    return SimpleDateFormat("h:mm a", Locale.US).apply { this.timeZone = timeZone }.format(Date(at))
}

/**
 * The status line. [text] is exactly what the screen shows; the type is
 * what the screen decides on (the old code matched on the strings).
 */
internal sealed class NavStatus(val text: String) {
    /** Shown while navigating too, not only before: something changed. */
    open val isAlert: Boolean get() = false

    data object WaitingForGps : NavStatus("Waiting for GPS fix — turn Location on if this stays")
    data object Ready : NavStatus("Search a destination to start")
    data object LocationPermissionNeeded : NavStatus("Location permission needed for in-app navigation")
    data class LocationUnavailable(val message: String?) : NavStatus("Location unavailable: $message")
    data object Searching : NavStatus("Searching…")
    data object PlaceNotFound : NavStatus("Place not found")
    data object TapAResult : NavStatus("Tap a result")
    data class SearchFailed(val message: String?) : NavStatus("Search failed: $message") {
        override val isAlert get() = true
    }
    data class Found(val label: String) : NavStatus("Found: $label")
    data object Routing : NavStatus("Routing…")
    data class RoutingFailed(val message: String?) : NavStatus("Routing failed: $message") {
        override val isAlert get() = true
    }
    data class Navigating(val label: String) : NavStatus("Navigating to $label")
    data object Rerouting : NavStatus("Rerouting…") {
        override val isAlert get() = true
    }
    data class RerouteFailed(val message: String?) : NavStatus("Reroute failed: $message") {
        override val isAlert get() = true
    }
    data object Stopped : NavStatus("Stopped")
}

internal data class MapNavUiState(
    val status: NavStatus = NavStatus.WaitingForGps,
    val destination: LatLon? = null,
    val destLabel: String = "",
    val searchResults: List<PlaceResult> = emptyList(),
    val recents: List<String> = emptyList(),
    val searchOpen: Boolean = false,
    val routes: List<RouteData> = emptyList(),
    val routeIdx: Int = 0,
    val myLoc: LatLon? = null,
    val speedKmh: Float = 0f,
    val bearingDeg: Float? = null,
    val navigating: Boolean = false,
    val progress: NavProgress? = null,
) {
    val route: RouteData? get() = routes.getOrNull(routeIdx)

    /**
     * Status chip: always before navigating (search/routing feedback);
     * while navigating only for an alert, since "Navigating to X"
     * duplicates the destination pill.
     */
    val showStatus: Boolean get() = (!navigating || status.isAlert) && status.text.isNotBlank()
}

/** One GPS fix. [speedMps] / [bearingDeg] are null when the fix has none. */
internal data class LocationFix(val at: LatLon, val speedMps: Float?, val bearingDeg: Float?)

/** Where fixes come from. Production: [AndroidLocationSource]. */
internal interface LocationSource {
    /** Begin delivering fixes. Throws SecurityException without permission. */
    fun start(onFix: (LocationFix) -> Unit)

    fun stop()

    /** Last cached position, or null. May throw SecurityException. */
    fun lastKnown(): LatLon?
}

/** The process-wide HUD the cluster bridge mirrors. Production: [Session]. */
internal interface HudSink {
    val provider: String?
    fun update(change: (HudState) -> HudState)
}

/** Spoken guidance. Production: [VoiceGuide]. */
internal interface Announcer {
    fun maybeAnnounce(p: NavProgress)
    fun shutdown()
}

/** Recent destinations, `label|lat,lon` newest first. Production: [RidePrefs]. */
internal interface RecentsStore {
    fun load(): List<String>
    fun add(entry: String)
}

/** Camera to restore after a recreated MapView. */
internal data class MapCamera(val center: LatLon, val zoom: Double)

/**
 * Off-route timer: a reroute is due once the rider has been more than
 * [thresholdM] off the route for longer than [holdMs].
 */
internal class OffRouteTimer(
    private val thresholdM: Double = 60.0,
    private val holdMs: Long = 10_000,
) {
    private var sinceMs: Long? = null

    fun reset() {
        sinceMs = null
    }

    /** Feed one engine tick; true when a reroute should start now (and the timer re-arms). */
    fun shouldReroute(offRouteM: Double, nowMs: Long): Boolean {
        val since = sinceMs
        val due = offRouteM > thresholdM && since != null && nowMs - since > holdMs
        sinceMs = when {
            offRouteM <= thresholdM -> null // back on route: disarm
            since == null -> nowMs // just left the route: start timing
            due -> null // firing re-arms
            else -> since
        }
        return due
    }
}

/** `label|lat,lon` → destination, or null when the entry is malformed. */
internal fun parseRecent(entry: String): Pair<String, LatLon>? {
    val label = entry.substringBefore("|")
    val parts = entry.substringAfter("|").split(",")
    val lat = parts.getOrNull(0)?.toDoubleOrNull()
    val lon = parts.getOrNull(1)?.toDoubleOrNull()
    return if (lat != null && lon != null) label to LatLon(lat, lon) else null
}

// Every collaborator is injected so the engine runs in a JVM test with fakes
// and virtual time; the factory below supplies the real ones.
@Suppress("LongParameterList")
internal class MapNavViewModel(
    private val repo: NavRepository,
    private val location: LocationSource,
    private val recentsStore: RecentsStore,
    private val hud: HudSink,
    private val newAnnouncer: () -> Announcer,
    context: CoroutineContext = Dispatchers.Main.immediate,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Waits between engine ticks; tests replace it and call [onTick]. */
    private val tickDelay: suspend () -> Unit = { delay(TICK_INTERVAL_MS) },
) : ViewModel() {

    private val scope = CoroutineScope(SupervisorJob() + context)

    private val _state = MutableStateFlow(MapNavUiState())
    val state: StateFlow<MapNavUiState> = _state.asStateFlow()

    /** True between [onScreenShown] and [close]: GPS and TTS are live. */
    private var active = false
    private var voice: Announcer? = null

    private val offRoute = OffRouteTimer()

    // Last along-route position for THIS route object: feeds the hinted
    // projection so parallel/looping geometry cannot snap progress across
    // the route. Reset when the route object changes (reroute/alternative).
    private var hintRoute: RouteData? = null
    private var lastAlongM: Double? = null

    private var searchJob: Job? = null
    private var startJob: Job? = null
    private var rerouteJob: Job? = null
    private var tickJob: Job? = null

    /**
     * Map camera across a MapView recreation (configuration change). Not
     * UI state: written by the screen when its MapView is released, read
     * when the next one is built.
     */
    var camera: MapCamera? = null

    /** Whether the map was centred on the first fix of this screen visit. */
    var centeredInitially = false

    /**
     * The screen became visible. Idempotent: a recreated screen after a
     * configuration change finds everything already running.
     */
    fun onScreenShown() {
        if (active) return
        active = true
        _state.value = MapNavUiState(
            // Older builds recorded dropped pins as recents; don't show those.
            recents = recentsStore.load().filter { !it.startsWith("$DROPPED_PIN|") }.distinct(),
        )
        voice = newAnnouncer()
        try {
            location.start(::onFix)
        } catch (e: SecurityException) {
            setStatus(NavStatus.LocationPermissionNeeded)
        } catch (e: Exception) {
            setStatus(NavStatus.LocationUnavailable(e.message))
        }
        val last = try {
            location.lastKnown()
        } catch (e: SecurityException) {
            null
        }
        if (last != null) {
            _state.update {
                if (it.myLoc != null) it else it.copy(myLoc = last, status = readyIfWaiting(it.status))
            }
        }
    }

    /**
     * The rider left the screen (back, Close, or the activity finishing):
     * stop navigation, TTS and GPS, and forget the visit. Idempotent.
     */
    fun close() {
        if (!active) return
        active = false
        stopNav()
        searchJob?.cancel()
        voice?.shutdown()
        voice = null
        location.stop()
        camera = null
        centeredInitially = false
        _state.value = MapNavUiState()
    }

    override fun onCleared() {
        close()
        scope.cancel()
    }

    // ---- GPS ---------------------------------------------------------------

    private fun onFix(fix: LocationFix) {
        _state.update {
            val speed = fix.speedMps
            it.copy(
                myLoc = fix.at,
                status = readyIfWaiting(it.status),
                speedKmh = if (speed != null) speed * 3.6f else it.speedKmh,
                bearingDeg = if (fix.bearingDeg != null && (speed ?: 0f) > 1f) fix.bearingDeg else it.bearingDeg,
            )
        }
        runEngine()
    }

    private fun readyIfWaiting(s: NavStatus) = if (s == NavStatus.WaitingForGps) NavStatus.Ready else s

    // ---- Engine ------------------------------------------------------------

    /** One engine tick, as the 1 s ticker runs it. */
    internal fun onTick() = runEngine()

    /**
     * Publish the current instruction into the HUD (which NavigationBridge
     * mirrors to the cluster exactly like a provider post), speak
     * thresholds, and reroute when well off the route.
     */
    private fun runEngine() {
        val s = _state.value
        val r = s.route
        val at = s.myLoc
        if (r == null || at == null || !s.navigating) return
        if (r !== hintRoute) {
            hintRoute = r
            lastAlongM = null
        }
        val p = progressAt(r, at, lastAlongM)
        lastAlongM = p.alongM
        _state.update { it.copy(progress = p) }
        hud.update {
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
        voice?.maybeAnnounce(p)
        // One reroute at a time: while one is in flight the timer is not
        // fed, so a slow fetch cannot start a second one 10 s later.
        if (rerouteJob?.isActive != true) checkReroute(at, s.destination, p.offRouteM)
    }

    private fun checkReroute(at: LatLon, dest: LatLon?, offRouteM: Double) {
        when {
            dest == null -> offRoute.reset()
            offRoute.shouldReroute(offRouteM, clock()) -> reroute(at, dest)
        }
    }

    private fun reroute(from: LatLon, to: LatLon) {
        setStatus(NavStatus.Rerouting)
        rerouteJob = scope.launch {
            try {
                val rs = repo.fetchRoutes(from, to)
                // The rider may have pressed Stop while the reroute was in
                // flight; don't resurrect a route they just stopped.
                if (!_state.value.navigating) return@launch
                if (rs.isEmpty()) {
                    setStatus(NavStatus.RerouteFailed(NO_ROUTES_MESSAGE))
                    return@launch
                }
                offRoute.reset()
                _state.update {
                    it.copy(routes = rs, routeIdx = 0, status = NavStatus.Navigating(it.destLabel))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setStatus(NavStatus.RerouteFailed(e.message))
                return@launch
            }
            // This job is done for the engine's purposes: let the tick on
            // the new route start its off-route timer.
            if (rerouteJob === coroutineContext[Job]) rerouteJob = null
            runEngine()
        }
    }

    private fun startTicker() {
        tickJob?.cancel()
        tickJob = scope.launch {
            // Ticking on time as well as on fixes keeps reroute (and the ETA
            // clock) alive for a rider stopped off-route, whose provider
            // may repeat an identical fix or send none.
            while (true) {
                tickDelay()
                runEngine()
            }
        }
    }

    private fun stopNav() {
        startJob?.cancel()
        rerouteJob?.cancel()
        tickJob?.cancel()
        offRoute.reset()
        _state.update { it.copy(navigating = false, routes = emptyList(), routeIdx = 0, progress = null) }
        if (hud.provider == IN_APP_PROVIDER) {
            hud.update { it.copy(active = false) }
        }
    }

    private fun setStatus(s: NavStatus) = _state.update { it.copy(status = s) }

    // ---- User actions ------------------------------------------------------

    fun toggleSearch() = _state.update { it.copy(searchOpen = !it.searchOpen) }

    /** Shared by the Search button and the keyboard's search action. */
    fun runSearch(query: String) {
        if (query.isBlank()) return
        setStatus(NavStatus.Searching)
        searchJob?.cancel()
        searchJob = scope.launch {
            try {
                val hits = repo.searchPlaces(query)
                _state.update {
                    if (hits.isEmpty()) {
                        it.copy(searchResults = emptyList(), status = NavStatus.PlaceNotFound)
                    } else {
                        it.copy(searchResults = hits, status = NavStatus.TapAResult)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setStatus(NavStatus.SearchFailed(e.message))
            }
        }
    }

    fun pickResult(hit: PlaceResult) = setDestination(hit.label, hit.at)

    fun pickRecent(entry: String) {
        val (label, at) = parseRecent(entry) ?: return
        setDestination(label, at)
    }

    /** A map tap drops a pin, except while navigating. Returns whether it was consumed. */
    fun onMapTap(at: LatLon): Boolean {
        if (_state.value.navigating) return false
        setDestination(DROPPED_PIN, at)
        return true
    }

    private fun setDestination(label: String, at: LatLon) {
        _state.update {
            it.copy(
                destination = at,
                destLabel = label,
                searchResults = emptyList(),
                searchOpen = false,
                status = NavStatus.Found(label),
            )
        }
        // Dropped pins are exploratory taps, not places worth recalling:
        // recording each one flooded Recents with identical labels.
        if (label != DROPPED_PIN) {
            recentsStore.add("$label|${at.lat},${at.lon}")
            val recents = recentsStore.load().distinct()
            _state.update { it.copy(recents = recents) }
        }
    }

    fun startNavigation() {
        val s = _state.value
        val from = s.myLoc
        val to = s.destination
        if (from == null || to == null) return
        if (s.navigating || startJob?.isActive == true) return
        setStatus(NavStatus.Routing)
        startJob = scope.launch {
            try {
                val rs = repo.fetchRoutes(from, to)
                // NavRepository never returns an empty list (it throws
                // instead); guard anyway so navigating can't start routeless.
                if (rs.isEmpty()) {
                    setStatus(NavStatus.RoutingFailed(NO_ROUTES_MESSAGE))
                    return@launch
                }
                offRoute.reset()
                _state.update {
                    it.copy(
                        routes = rs,
                        routeIdx = 0,
                        navigating = true,
                        searchOpen = false,
                        status = NavStatus.Navigating(it.destLabel),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setStatus(NavStatus.RoutingFailed(e.message))
                return@launch
            }
            startTicker()
            runEngine()
        }
    }

    fun selectRoute(index: Int) {
        if (index !in _state.value.routes.indices) return
        _state.update { it.copy(routeIdx = index) }
        // The off-route timer was running against the old route; don't let
        // it fire a reroute on this one.
        offRoute.reset()
        runEngine()
    }

    /** The Stop button and the menu's "Stop navigation". */
    fun stop() {
        stopNav()
        setStatus(NavStatus.Stopped)
    }

    companion object {
        /** One engine tick per second, matching the GPS fix interval. */
        const val TICK_INTERVAL_MS = 1_000L

        fun factory(app: Application): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val prefs = RidePrefs.load(app)
                MapNavViewModel(
                    repo = NavRepository(UrlConnectionHttpGet, NAV_USER_AGENT),
                    location = AndroidLocationSource(app),
                    recentsStore = object : RecentsStore {
                        override fun load() = prefs.recentDestinations
                        override fun add(entry: String) = prefs.addRecentDestination(entry)
                    },
                    hud = object : HudSink {
                        override val provider get() = Session.hud.value.provider
                        override fun update(change: (HudState) -> HudState) = Session.onHud(change)
                    },
                    newAnnouncer = {
                        val guide = VoiceGuide(app)
                        object : Announcer {
                            override fun maybeAnnounce(p: NavProgress) = guide.maybeAnnounce(p)
                            override fun shutdown() = guide.shutdown()
                        }
                    },
                )
            }
        }
    }
}
