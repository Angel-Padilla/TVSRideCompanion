// NavRepository over a fake HttpGet: the requests are pinned byte-for-byte,
// and every failure kind maps to its typed error.

package dev.tvsopen.nav.maps

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NavRepositoryTest {

    private class FakeHttp(private val answer: (String) -> String) : HttpGet {
        val urls = ArrayList<String>()
        val userAgents = ArrayList<String>()
        override fun get(url: String, userAgent: String): String {
            urls.add(url)
            userAgents.add(userAgent)
            return answer(url)
        }
    }

    private fun repo(http: HttpGet) = NavRepository(http, "test-agent/1", Dispatchers.Unconfined)

    private val from = LatLon(11.2588, 75.7804)
    private val to = LatLon(11.8745, 75.3704)

    private val okRoute = """
        {"code":"Ok","routes":[{
          "distance":2226.0,"duration":600.0,
          "geometry":{"type":"LineString","coordinates":[[75.0,11.0],[75.01,11.0],[75.01,11.01]]},
          "legs":[{"distance":2226.0,"duration":600.0,"steps":[
            {"distance":1113.0,"name":"First St","maneuver":{"type":"depart","modifier":"straight"}},
            {"distance":1113.0,"name":"Second St","maneuver":{"type":"turn","modifier":"right"}},
            {"distance":0.0,"name":"Second St","maneuver":{"type":"arrive","modifier":""}}
          ]}]
        }]}
    """.trimIndent()

    private inline fun <reified T : Throwable> failure(block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        fail("expected ${T::class.java.simpleName}")
        throw AssertionError()
    }

    // ---- requests ---------------------------------------------------------

    @Test
    fun `search url encodes space ampersand and non-ascii`() = runBlocking {
        val http = FakeHttp { "[]" }
        repo(http).searchPlaces("  Café & Bar  ")
        assertEquals(
            listOf("https://nominatim.openstreetmap.org/search?format=json&limit=5&q=Caf%C3%A9+%26+Bar"),
            http.urls,
        )
    }

    @Test
    fun `search url carries the requested limit`() = runBlocking {
        val http = FakeHttp { "[]" }
        repo(http).searchPlaces("x", limit = 1)
        assertEquals(
            listOf("https://nominatim.openstreetmap.org/search?format=json&limit=1&q=x"),
            http.urls,
        )
    }

    @Test
    fun `route url is lon comma lat pairs with the fixed options`() = runBlocking {
        val http = FakeHttp { okRoute }
        repo(http).fetchRoutes(from, to)
        assertEquals(
            listOf(
                "https://router.project-osrm.org/route/v1/driving/75.7804,11.2588;75.3704,11.8745" +
                    "?overview=full&geometries=geojson&steps=true&alternatives=true",
            ),
            http.urls,
        )
    }

    @Test
    fun `user agent is passed through to both requests`() = runBlocking {
        val http = FakeHttp { url -> if ("nominatim" in url) "[]" else okRoute }
        val r = repo(http)
        r.searchPlaces("x")
        r.fetchRoutes(from, to)
        assertEquals(listOf("test-agent/1", "test-agent/1"), http.userAgents)
    }

    @Test
    fun `production user agent is the application id`() {
        assertEquals("dev.tvsopen", NAV_USER_AGENT)
    }

    // ---- parsing ----------------------------------------------------------

    @Test
    fun `search parses hits and skips entries without coordinates`() = runBlocking {
        val body = """
            [{"place_id":1,"lat":"11.2588","lon":"75.7804","display_name":"Kozhikode, Kerala, India"},
             {"place_id":2,"lat":"","lon":"75.0","display_name":"No Latitude, Nowhere"},
             {"place_id":3,"lat":"12.5","lon":"76.25"},
             7]
        """.trimIndent()
        val hits = repo(FakeHttp { body }).searchPlaces("kozhi")
        assertEquals(
            listOf(
                PlaceResult("Kozhikode", LatLon(11.2588, 75.7804)),
                // No display_name: the label falls back to the query.
                PlaceResult("kozhi", LatLon(12.5, 76.25)),
            ),
            hits,
        )
    }

    @Test
    fun `search with no hits is an empty list not an error`() = runBlocking {
        assertEquals(emptyList<PlaceResult>(), repo(FakeHttp { "[]" }).searchPlaces("zzzz"))
    }

    @Test
    fun `route parses geometry steps and totals`() = runBlocking {
        val routes = repo(FakeHttp { okRoute }).fetchRoutes(from, to)
        assertEquals(1, routes.size)
        val route = routes[0]
        assertEquals(LatLon(11.0, 75.0), route.points.first())
        assertEquals(3, route.points.size)
        assertEquals(2226.0, route.totalDistanceM, 1.0)
        assertEquals(600.0, route.totalDurationS, 1.0)
        assertEquals(3, route.steps.size)
        assertEquals(3, route.steps[1].pictogram)
        assertEquals("Second St", route.steps[1].name)
    }

    // ---- failures ---------------------------------------------------------

    @Test
    fun `osrm error code in a 200 body is the typed osrm error`() = runBlocking {
        val http = FakeHttp { """{"code":"NoRoute","message":"Impossible route between points"}""" }
        val e = failure<NavException.Osrm> { repo(http).fetchRoutes(from, to) }
        assertEquals("NoRoute", e.code)
        assertEquals("Impossible route between points", e.osrmMessage)
        assertNull(e.statusCode)
        assertEquals("no routes in response", e.message)
    }

    @Test
    fun `osrm error code in a 400 body is the typed osrm error`() = runBlocking {
        val http = FakeHttp {
            throw HttpStatusException(
                400, "router.project-osrm.org",
                """{"code":"NoRoute","message":"Impossible route between points"}""",
            )
        }
        val e = failure<NavException.Osrm> { repo(http).fetchRoutes(from, to) }
        assertEquals("NoRoute", e.code)
        assertEquals("Impossible route between points", e.osrmMessage)
        assertEquals(400, e.statusCode)
        assertEquals("no routes in response", e.message)
    }

    @Test
    fun `http failure on routing without an osrm body is a network error with status`() = runBlocking {
        val http = FakeHttp { throw HttpStatusException(502, "router.project-osrm.org", "<html>Bad Gateway</html>") }
        val e = failure<NavException.Network> { repo(http).fetchRoutes(from, to) }
        assertEquals(502, e.statusCode)
        assertEquals("HTTP 502 from router.project-osrm.org", e.message)
    }

    @Test
    fun `http failure on search is a network error with status`() = runBlocking {
        val http = FakeHttp { throw HttpStatusException(503, "nominatim.openstreetmap.org", "") }
        val e = failure<NavException.Network> { repo(http).searchPlaces("x") }
        assertEquals(503, e.statusCode)
        assertEquals("HTTP 503 from nominatim.openstreetmap.org", e.message)
    }

    @Test
    fun `transport failure is a network error without status keeping its message`() = runBlocking {
        val cause = SocketTimeoutException("timeout")
        val e = failure<NavException.Network> { repo(FakeHttp { throw cause }).searchPlaces("x") }
        assertNull(e.statusCode)
        assertEquals("timeout", e.message)
        assertSame(cause, e.cause)
        val e2 = failure<NavException.Network> {
            repo(FakeHttp { throw IOException("Unable to resolve host") }).fetchRoutes(from, to)
        }
        assertNull(e2.statusCode)
        assertEquals("Unable to resolve host", e2.message)
    }

    @Test
    fun `malformed json is the typed malformed error`() = runBlocking {
        val s = failure<NavException.Malformed> { repo(FakeHttp { "<html>" }).searchPlaces("x") }
        assertTrue(s.cause is JSONException)
        val r = failure<NavException.Malformed> { repo(FakeHttp { "not json" }).fetchRoutes(from, to) }
        assertTrue(r.cause is JSONException)
    }

    @Test
    fun `ok response without routes fails rather than returning an empty list`() = runBlocking {
        for (body in listOf("""{"code":"Ok","routes":[]}""", """{"code":"Ok"}""")) {
            val e = failure<NavException.Malformed> { repo(FakeHttp { body }).fetchRoutes(from, to) }
            assertEquals("no routes in response", e.message)
        }
    }

    // ---- cancellation -----------------------------------------------------

    @Test
    fun `cancellation thrown inside the http call propagates unchanged`() = runBlocking {
        val thrown = CancellationException("stop")
        val http = FakeHttp { throw thrown }
        assertSame(thrown, failure<CancellationException> { repo(http).searchPlaces("x") })
        assertSame(thrown, failure<CancellationException> { repo(http).fetchRoutes(from, to) })
    }

    @Test
    fun `cancelling the caller interrupts the blocked call and yields no result`() = runBlocking {
        val entered = CountDownLatch(1)
        val interrupted = CompletableDeferred<Boolean>()
        val http = HttpGet { _, _ ->
            entered.countDown()
            try {
                Thread.sleep(30_000)
                interrupted.complete(false)
            } catch (e: InterruptedException) {
                interrupted.complete(true)
                // What a socket does when it notices: an IOException, not
                // an InterruptedException.
                throw IOException("interrupted")
            }
            "[]"
        }
        val call = async(Dispatchers.Default, CoroutineStart.DEFAULT) {
            NavRepository(http, "ua", Dispatchers.IO).searchPlaces("x")
        }
        assertTrue(entered.await(10, TimeUnit.SECONDS))
        call.cancelAndJoin()
        assertTrue(interrupted.await())
        assertTrue(call.isCancelled)
        // Not NavException.Network for the "interrupted" IOException.
        failure<CancellationException> { call.await() }
        Unit
    }
}
