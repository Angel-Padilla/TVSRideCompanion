// MapNavViewModel on the JVM: fake GPS, fake HTTP, a hand-driven clock and
// a manual IO dispatcher, so "the fetch is still in flight" is a queued
// runnable rather than a sleep.

package dev.tvsopen.ui

import dev.tvsopen.nav.maps.HttpGet
import dev.tvsopen.nav.maps.LatLon
import dev.tvsopen.nav.maps.NavProgress
import dev.tvsopen.nav.maps.NavRepository
import dev.tvsopen.nav.maps.PlaceResult
import dev.tvsopen.session.HudState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.CoroutineContext

class MapNavViewModelTest {

    /** Runs nothing until told to: each queued runnable is one blocked request. */
    private class ManualDispatcher : CoroutineDispatcher() {
        val queue = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queue.addLast(block)
        }

        fun runAll() {
            while (queue.isNotEmpty()) queue.removeFirst().run()
        }
    }

    private class FakeLocation : LocationSource {
        var onFix: ((LocationFix) -> Unit)? = null
        var starts = 0
        var stops = 0
        var last: LatLon? = null
        var startError: Exception? = null

        override fun start(onFix: (LocationFix) -> Unit) {
            startError?.let { throw it }
            starts++
            this.onFix = onFix
        }

        override fun stop() {
            stops++
            onFix = null
        }

        override fun lastKnown(): LatLon? = last

        fun emit(at: LatLon, speedMps: Float? = null, bearingDeg: Float? = null) {
            onFix!!(LocationFix(at, speedMps, bearingDeg))
        }
    }

    private class FakeHud : HudSink {
        var state = HudState()
        override val provider: String? get() = state.provider
        override fun update(change: (HudState) -> HudState) {
            state = change(state)
        }
    }

    private class FakeAnnouncer : Announcer {
        val announced = ArrayList<NavProgress>()
        var shutDown = false
        override fun maybeAnnounce(p: NavProgress) {
            announced.add(p)
        }

        override fun shutdown() {
            shutDown = true
        }
    }

    private class FakeRecents(initial: List<String> = emptyList()) : RecentsStore {
        val entries = ArrayList(initial)
        override fun load(): List<String> = entries.toList()
        override fun add(entry: String) {
            entries.remove(entry)
            entries.add(0, entry)
        }
    }

    /** OSRM / Nominatim stand-in: answers are queued per host, URLs recorded. */
    private class FakeHttp : HttpGet {
        val routeAnswers = ArrayDeque<() -> String>()
        val searchAnswers = ArrayDeque<() -> String>()
        val routeUrls = ArrayList<String>()
        override fun get(url: String, userAgent: String): String =
            if ("router.project-osrm.org" in url) {
                routeUrls.add(url)
                routeAnswers.removeFirst()()
            } else {
                searchAnswers.removeFirst()()
            }
    }

    // East ~1092 m along lat 11.0, then north ~1113 m: depart, turn right, arrive.
    private val routeObject = """
        {
          "distance":2226.0,"duration":600.0,
          "geometry":{"type":"LineString","coordinates":[[75.0,11.0],[75.01,11.0],[75.01,11.01]]},
          "legs":[{"distance":2226.0,"duration":600.0,"steps":[
            {"distance":1113.0,"name":"First St","maneuver":{"type":"depart","modifier":"straight"}},
            {"distance":1113.0,"name":"Second St","maneuver":{"type":"turn","modifier":"right"}},
            {"distance":0.0,"name":"Second St","maneuver":{"type":"arrive","modifier":""}}
          ]}]
        }
    """.trimIndent()
    private val okRoute = """{"code":"Ok","routes":[$routeObject]}"""
    private val twoRoutes = """{"code":"Ok","routes":[$routeObject,$routeObject]}"""

    private val start = LatLon(11.0, 75.0)
    private val dest = PlaceResult("Dest", LatLon(11.01, 75.01))
    private val farOff = LatLon(11.02, 75.0) // ~2 km north of the first leg

    private val io = ManualDispatcher()
    private val location = FakeLocation()
    private val http = FakeHttp()
    private val hud = FakeHud()
    private val announcers = ArrayList<FakeAnnouncer>()
    private val recents = FakeRecents()
    private var now = 1_000_000L

    private val vm = MapNavViewModel(
        repo = NavRepository(http, "test-agent/1", io),
        location = location,
        recentsStore = recents,
        hud = hud,
        newAnnouncer = { FakeAnnouncer().also { announcers.add(it) } },
        context = Dispatchers.Unconfined,
        clock = { now },
        tickDelay = { awaitCancellation() },
    )

    private val state get() = vm.state.value

    @After
    fun tearDown() {
        vm.close()
    }

    /** Screen open, first fix at [start], destination picked, route fetched. */
    private fun navigating() {
        vm.onScreenShown()
        location.emit(start)
        vm.pickResult(dest)
        http.routeAnswers.addLast { okRoute }
        vm.startNavigation()
        io.runAll()
        assertTrue(state.navigating)
    }

    // ---- GPS and status -----------------------------------------------------

    @Test
    fun `status waits for gps then asks for a destination`() {
        vm.onScreenShown()
        assertEquals("Waiting for GPS fix — turn Location on if this stays", state.status.text)
        location.emit(start, speedMps = 10f, bearingDeg = 90f)
        assertEquals("Search a destination to start", state.status.text)
        assertEquals(start, state.myLoc)
        assertEquals(36f, state.speedKmh, 0.001f)
        assertEquals(90f, state.bearingDeg)
    }

    @Test
    fun `bearing is ignored at walking pace and speed kept when a fix has none`() {
        vm.onScreenShown()
        location.emit(start, speedMps = 5f, bearingDeg = 10f)
        location.emit(start, speedMps = null, bearingDeg = 200f)
        assertEquals(18f, state.speedKmh, 0.001f)
        assertEquals(10f, state.bearingDeg)
        location.emit(start, speedMps = 0.5f, bearingDeg = 300f)
        assertEquals(10f, state.bearingDeg)
    }

    @Test
    fun `last known location counts as a fix`() {
        location.last = start
        vm.onScreenShown()
        assertEquals(start, state.myLoc)
        assertEquals("Search a destination to start", state.status.text)
    }

    @Test
    fun `missing permission and other failures have their own status`() {
        location.startError = SecurityException("no")
        vm.onScreenShown()
        assertEquals("Location permission needed for in-app navigation", state.status.text)
        vm.close()

        location.startError = IllegalArgumentException("provider doesn't exist: gps")
        vm.onScreenShown()
        assertEquals("Location unavailable: provider doesn't exist: gps", state.status.text)
    }

    @Test
    fun `showing the screen again is a no-op, as after a configuration change`() {
        vm.onScreenShown()
        location.emit(start)
        vm.pickResult(dest)
        vm.onScreenShown()
        assertEquals(1, location.starts)
        assertEquals(1, announcers.size)
        assertEquals(dest.at, state.destination)
    }

    // ---- Search and destinations -----------------------------------------------

    @Test
    fun `search results, not found and failure`() {
        vm.onScreenShown()
        http.searchAnswers.addLast {
            """[{"lat":"11.01","lon":"75.01","display_name":"Dest, Somewhere"}]"""
        }
        vm.runSearch("dest")
        assertEquals("Searching…", state.status.text)
        io.runAll()
        assertEquals("Tap a result", state.status.text)
        assertEquals(listOf(dest), state.searchResults)

        http.searchAnswers.addLast { "[]" }
        vm.runSearch("nothing")
        io.runAll()
        assertEquals("Place not found", state.status.text)
        assertTrue(state.searchResults.isEmpty())

        http.searchAnswers.addLast { throw IOException("offline") }
        vm.runSearch("x")
        io.runAll()
        assertEquals("Search failed: offline", state.status.text)
    }

    @Test
    fun `blank search does nothing`() {
        vm.onScreenShown()
        vm.runSearch("   ")
        assertTrue(io.queue.isEmpty())
        assertEquals("Waiting for GPS fix — turn Location on if this stays", state.status.text)
    }

    @Test
    fun `picking a result records it as a recent and closes search`() {
        vm.onScreenShown()
        vm.toggleSearch()
        assertTrue(state.searchOpen)
        vm.pickResult(dest)
        assertEquals("Found: Dest", state.status.text)
        assertFalse(state.searchOpen)
        assertEquals(listOf("Dest|11.01,75.01"), state.recents)
        assertEquals(listOf("Dest|11.01,75.01"), recents.entries)
    }

    @Test
    fun `dropped pins are not recents, and old ones are hidden`() {
        recents.entries.addAll(listOf("Dropped pin|1.0,2.0", "Home|3.0,4.0", "Home|3.0,4.0"))
        vm.onScreenShown()
        assertEquals(listOf("Home|3.0,4.0"), state.recents)
        assertTrue(vm.onMapTap(LatLon(5.0, 6.0)))
        assertEquals("Found: Dropped pin", state.status.text)
        assertEquals(3, recents.entries.size)
    }

    @Test
    fun `recent entries parse, malformed ones are ignored`() {
        vm.onScreenShown()
        vm.pickRecent("Home|3.5,4.25")
        assertEquals(LatLon(3.5, 4.25), state.destination)
        assertEquals("Home", state.destLabel)
        vm.pickRecent("Broken|x,4")
        assertEquals("Home", state.destLabel)
        assertNull(parseRecent("no-coordinates"))
    }

    // ---- Starting ---------------------------------------------------------------

    @Test
    fun `start navigation shows the first instruction and publishes it`() {
        navigating()
        assertEquals("Navigating to Dest", state.status.text)
        assertFalse(state.showStatus)
        assertEquals(1, state.routes.size)
        val p = state.progress!!
        assertEquals("Turn right onto Second St", p.instruction)
        assertEquals(1113, p.distanceMeters)
        assertTrue(hud.state.active)
        assertEquals(IN_APP_PROVIDER, hud.state.provider)
        assertEquals("Turn right onto Second St", hud.state.instructionTitle)
        assertEquals("Second St", hud.state.street)
        assertEquals(listOf(p), announcers.single().announced)
        assertEquals(
            "https://router.project-osrm.org/route/v1/driving/75.0,11.0;75.01,11.01" +
                "?overview=full&geometries=geojson&steps=true&alternatives=true",
            http.routeUrls.single(),
        )
    }

    @Test
    fun `start needs a fix and a destination`() {
        vm.onScreenShown()
        vm.pickResult(dest)
        vm.startNavigation()
        assertTrue(io.queue.isEmpty())
        assertEquals("Found: Dest", state.status.text)
    }

    @Test
    fun `a second start tap while routing does not fetch twice`() {
        vm.onScreenShown()
        location.emit(start)
        vm.pickResult(dest)
        http.routeAnswers.addLast { okRoute }
        vm.startNavigation()
        vm.startNavigation()
        assertEquals("Routing…", state.status.text)
        assertEquals(1, io.queue.size)
        io.runAll()
        assertEquals(1, http.routeUrls.size)
    }

    @Test
    fun `empty route list keeps navigation off with the routing failure text`() {
        vm.onScreenShown()
        location.emit(start)
        vm.pickResult(dest)
        http.routeAnswers.addLast { """{"code":"Ok","routes":[]}""" }
        vm.startNavigation()
        io.runAll()
        assertFalse(state.navigating)
        assertTrue(state.routes.isEmpty())
        assertNull(state.progress)
        assertEquals("Routing failed: no routes in response", state.status.text)
        assertTrue(state.showStatus)
        assertFalse(hud.state.active)
    }

    @Test
    fun `osrm NoRoute and network failures keep navigation off`() {
        vm.onScreenShown()
        location.emit(start)
        vm.pickResult(dest)
        http.routeAnswers.addLast { """{"code":"NoRoute","message":"Impossible route"}""" }
        vm.startNavigation()
        io.runAll()
        assertFalse(state.navigating)
        assertEquals("Routing failed: no routes in response", state.status.text)

        http.routeAnswers.addLast { throw IOException("timeout") }
        vm.startNavigation()
        io.runAll()
        assertFalse(state.navigating)
        assertEquals("Routing failed: timeout", state.status.text)
    }

    // ---- Following the route -------------------------------------------------------

    @Test
    fun `location updates advance through the steps`() {
        navigating()
        location.emit(LatLon(11.0, 75.005))
        val mid = state.progress!!
        assertEquals("Turn right onto Second St", mid.instruction)
        assertTrue("distance shrinks: ${mid.distanceMeters}", mid.distanceMeters in 500..620)

        location.emit(LatLon(11.0, 75.01))
        location.emit(LatLon(11.005, 75.01))
        val last = state.progress!!
        assertEquals("Arrive at destination", last.instruction)
        assertEquals("Arrive at destination", hud.state.instructionTitle)
        assertTrue(last.remainingMeters < 700)
    }

    @Test
    fun `stationary rider is still evaluated on each tick`() {
        navigating()
        val before = announcers.single().announced.size
        vm.onTick()
        vm.onTick()
        assertEquals(before + 2, announcers.single().announced.size)
    }

    // ---- Off-route and reroute -------------------------------------------------------

    @Test
    fun `off route for longer than the hold time triggers exactly one reroute while it is slow`() {
        navigating()
        location.emit(farOff) // timer starts
        now += 10_000
        vm.onTick() // not yet: the hold is strictly longer than 10 s
        assertEquals("Navigating to Dest", state.status.text)
        assertTrue(io.queue.isEmpty())

        now += 1
        http.routeAnswers.addLast { okRoute }
        vm.onTick()
        assertEquals("Rerouting…", state.status.text)
        assertTrue(state.showStatus)
        assertEquals(1, io.queue.size)

        // The fetch hangs while the rider stays off-route for another 30 s.
        repeat(30) {
            now += 1_000
            vm.onTick()
            location.emit(farOff)
        }
        assertEquals(1, io.queue.size)
        assertEquals("Rerouting…", state.status.text)

        io.runAll()
        assertEquals(2, http.routeUrls.size)
        assertTrue(
            http.routeUrls[1].startsWith("https://router.project-osrm.org/route/v1/driving/75.0,11.02;75.01,11.01"),
        )
        assertEquals("Navigating to Dest", state.status.text)
        assertTrue(state.navigating)
    }

    @Test
    fun `the timer restarts after a reroute lands`() {
        navigating()
        location.emit(farOff)
        now += 10_001
        http.routeAnswers.addLast { okRoute }
        vm.onTick()
        io.runAll()
        assertEquals(2, http.routeUrls.size)
        // Still off the (identical) new route: a fresh 10 s hold applies.
        now += 5_000
        vm.onTick()
        now += 5_000
        vm.onTick()
        assertTrue(io.queue.isEmpty())
        now += 1
        http.routeAnswers.addLast { okRoute }
        vm.onTick()
        assertEquals(1, io.queue.size)
    }

    @Test
    fun `reroute failure shows its status and keeps navigating`() {
        navigating()
        location.emit(farOff)
        now += 10_001
        http.routeAnswers.addLast { throw IOException("HTTP 503 from router.project-osrm.org") }
        vm.onTick()
        io.runAll()
        assertTrue(state.navigating)
        assertEquals("Reroute failed: HTTP 503 from router.project-osrm.org", state.status.text)
        assertTrue(state.showStatus)
        assertEquals(1, state.routes.size)
    }

    @Test
    fun `coming back on route cancels the timer`() {
        navigating()
        location.emit(farOff)
        now += 6_000
        location.emit(start)
        now += 6_000
        location.emit(farOff)
        now += 6_000
        vm.onTick()
        assertTrue(io.queue.isEmpty())
    }

    @Test
    fun `switching alternative resets the timer`() {
        vm.onScreenShown()
        location.emit(start)
        vm.pickResult(dest)
        http.routeAnswers.addLast { twoRoutes }
        vm.startNavigation()
        io.runAll()
        assertEquals(2, state.routes.size)
        location.emit(farOff)
        now += 8_000
        vm.selectRoute(1)
        assertEquals(1, state.routeIdx)
        now += 8_000
        vm.onTick()
        assertTrue(io.queue.isEmpty())
    }

    @Test
    fun `stop during a reroute does not resurrect the route`() {
        navigating()
        location.emit(farOff)
        now += 10_001
        http.routeAnswers.addLast { okRoute }
        vm.onTick()
        vm.stop()
        io.runAll()
        assertFalse(state.navigating)
        assertTrue(state.routes.isEmpty())
        assertEquals("Stopped", state.status.text)
    }

    // ---- Stop and close ----------------------------------------------------------------

    @Test
    fun `stop clears navigation state and the hud`() {
        navigating()
        vm.stop()
        assertFalse(state.navigating)
        assertTrue(state.routes.isEmpty())
        assertEquals(0, state.routeIdx)
        assertNull(state.progress)
        assertNull(state.route)
        assertEquals("Stopped", state.status.text)
        assertFalse(hud.state.active)
        // Destination and position stay, so Start is available again.
        assertEquals(dest.at, state.destination)
        assertNotNull(state.myLoc)
        // A tick after stop publishes nothing.
        val published = hud.state
        vm.onTick()
        assertEquals(published, hud.state)
    }

    @Test
    fun `stop leaves another provider's hud alone`() {
        vm.onScreenShown()
        hud.state = HudState(active = true, provider = "com.google.android.apps.maps")
        vm.stop()
        assertTrue(hud.state.active)
    }

    @Test
    fun `map taps are ignored while navigating`() {
        navigating()
        assertFalse(vm.onMapTap(LatLon(1.0, 1.0)))
        assertEquals(dest.at, state.destination)
    }

    @Test
    fun `close stops navigation, voice and gps and forgets the visit`() {
        navigating()
        vm.camera = MapCamera(start, 17.0)
        vm.centeredInitially = true
        vm.close()
        assertFalse(hud.state.active)
        assertTrue(announcers.single().shutDown)
        assertEquals(1, location.stops)
        assertEquals(MapNavUiState(), state)
        assertNull(vm.camera)
        assertFalse(vm.centeredInitially)

        vm.close() // idempotent
        assertEquals(1, location.stops)

        // Coming back starts a fresh visit.
        vm.onScreenShown()
        assertEquals(2, location.starts)
        assertEquals(2, announcers.size)
        assertEquals("Waiting for GPS fix — turn Location on if this stays", state.status.text)
    }

    @Test
    fun `close during routing never starts navigation`() {
        vm.onScreenShown()
        location.emit(start)
        vm.pickResult(dest)
        http.routeAnswers.addLast { okRoute }
        vm.startNavigation()
        vm.close()
        io.runAll()
        assertFalse(state.navigating)
        assertFalse(hud.state.active)
    }
}
