// In-app navigation engine: OSRM parsing, maneuver mapping, tracking.

package dev.tvsopen.nav.maps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InAppNavTest {

    @Test
    fun `osrm maneuvers map to cluster pictograms`() {
        assertEquals(3 to "Turn right onto NH 66", maneuverPictogramAndText("turn", "right", "NH 66"))
        assertEquals(0, maneuverPictogramAndText("turn", "left", "").first)
        assertEquals(5, maneuverPictogramAndText("turn", "slight right", "").first)
        assertEquals(1, maneuverPictogramAndText("turn", "sharp left", "").first)
        assertEquals(6, maneuverPictogramAndText("turn", "uturn", "").first)
        assertEquals(7, maneuverPictogramAndText("depart", "straight", "Example Rd").first)
        assertEquals(8, maneuverPictogramAndText("arrive", "", "").first)
        assertEquals(68, maneuverPictogramAndText("roundabout", "right", "").first)
        assertEquals(15, maneuverPictogramAndText("fork", "left", "").first)
        assertEquals(16, maneuverPictogramAndText("fork", "right", "").first)
        assertEquals(7, maneuverPictogramAndText("continue", "straight", "").first)
    }

    private fun straightRoute(): RouteData {
        // East 0.01 deg (~1113 m at equator), then north 0.01 deg.
        val points = listOf(
            LatLon(0.0, 0.0),
            LatLon(0.0, 0.01),
            LatLon(0.01, 0.01),
        )
        val cum = ArrayList<Double>()
        var acc = 0.0
        cum.add(0.0)
        for (i in 1 until points.size) {
            acc += distanceM(points[i - 1], points[i])
            cum.add(acc)
        }
        val leg = cum[1]
        val steps = listOf(
            RouteStep(0.0, leg, "First St", 7, "Head on First St"),
            RouteStep(leg, leg, "Second St", 3, "Turn right onto Second St"),
            RouteStep(leg * 2, 0.0, "Second St", 8, "Arrive at destination"),
        )
        return RouteData(points, cum, steps, totalDistanceM = leg * 2, totalDurationS = 600.0)
    }

    @Test
    fun `progress reports the next maneuver with distance to it`() {
        val r = straightRoute()
        val midFirst = progressAt(r, 400.0)
        assertEquals(3, midFirst.pictogram)
        assertEquals("Turn right onto Second St", midFirst.instruction)
        assertEquals("Second St", midFirst.street)
        assertTrue(midFirst.distanceMeters in 700..730)

        val atCorner = progressAt(r, r.cumulativeM[1] + 10)
        assertEquals(8, atCorner.pictogram)
        assertTrue(atCorner.distanceMeters in 1090..1120)

        val end = progressAt(r, r.totalDistanceM)
        assertEquals(8, end.pictogram)
        assertEquals(0, end.distanceMeters)
        assertEquals(0, end.etaMinutes)
    }

    @Test
    fun `projection finds along-route distance for off-route points`() {
        val r = straightRoute()
        // 50 m north of the midpoint of leg 1.
        val p = LatLon(0.00045, 0.005)
        val along = r.alongM(p)
        assertTrue("along=$along", kotlin.math.abs(along - r.cumulativeM[1] / 2) < 40)
    }

    @Test
    fun `off-route distance and progress-at-location agree`() {
        val r = straightRoute()
        // On-route midpoint of leg 1: off-route ~0, next maneuver is the turn.
        val onRoute = progressAt(r, LatLon(0.0, 0.005))
        assertTrue("off=${onRoute.offRouteM}", onRoute.offRouteM < 5)
        assertEquals(3, onRoute.pictogram)
        // ~500 m north of leg 1: clearly off-route (reroute territory).
        val off = progressAt(r, LatLon(0.0045, 0.005))
        assertTrue("off=${off.offRouteM}", off.offRouteM > 400)
    }

    @Test
    fun `osrm json parses geometry steps and totals`() {
        val json = """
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
        val route = parseRouteJson(json)
        assertEquals(3, route.points.size)
        assertEquals(LatLon(11.0, 75.0), route.points.first())
        assertEquals(2226.0, route.totalDistanceM, 1.0)
        assertEquals(3, route.steps.size)
        assertEquals(3, route.steps[1].pictogram)
        assertEquals("Second St", route.steps[1].name)
        assertTrue(route.cumulativeM[1] > 1000)
    }

    @Test
    fun `osrm alternatives parse to multiple routes`() {
        val oneRoute = """
        {"distance":1000.0,"duration":300.0,
         "geometry":{"type":"LineString","coordinates":[[75.0,11.0],[75.01,11.0]]},
         "legs":[{"distance":1000.0,"duration":300.0,"steps":[
           {"distance":1000.0,"name":"First St","maneuver":{"type":"depart","modifier":"straight"}},
           {"distance":0.0,"name":"First St","maneuver":{"type":"arrive","modifier":""}}
         ]}]}
        """.trimIndent()
        val body = """{"code":"Ok","routes":[$oneRoute,$oneRoute]}"""
        val routes = parseRoutesJson(body)
        assertEquals(2, routes.size)
        assertEquals(1000.0, parseRouteJson(body).totalDistanceM, 1.0)
    }
}
