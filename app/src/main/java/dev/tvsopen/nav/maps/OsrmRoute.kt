// In-app navigation route model: OSRM parsing, maneuver mapping, and
// along-route progress tracking. Pure JVM (org.json only), so every piece
// here is unit-testable without a device or a network.
//
// The engine feeds the exact same Session HUD shape as provider
// notifications, so NavigationBridge mirrors in-app navigation to the
// cluster with no special-casing downstream.

package dev.tvsopen.nav.maps

import dev.tvsopen.protocol.PictogramId
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** A geographic point (our own, to keep this layer free of osmdroid types). */
data class LatLon(val lat: Double, val lon: Double)

/** One OSRM step: a road segment ending in a maneuver. */
data class RouteStep(
    /** Distance along the whole route where this step starts, metres. */
    val startAlongM: Double,
    /** Length of this step, metres. */
    val distanceM: Double,
    /** Road name for this step, "" when OSRM gives none. */
    val name: String,
    /** Cluster pictogram id for the maneuver at the START of this step. */
    val pictogram: Int,
    /** Human instruction for the maneuver at the start of this step. */
    val instruction: String,
) {
    val endAlongM: Double get() = startAlongM + distanceM
}

/** A parsed OSRM route: full geometry plus per-step maneuver data. */
data class RouteData(
    /** Route geometry, in order. */
    val points: List<LatLon>,
    /** Cumulative distance at each geometry point, metres. */
    val cumulativeM: List<Double>,
    val steps: List<RouteStep>,
    val totalDistanceM: Double,
    val totalDurationS: Double,
) {
    /** Distance along the route of the nearest point to [at] (projection). */
    fun alongM(at: LatLon): Double = alongM(at, hintM = null)

    /**
     * Along-route distance, optionally biased to stay near [hintM] (the
     * rider's last known along-route position).
     *
     * The global nearest-segment search alone snaps badly on routes that
     * pass near themselves — a loop road, a cul-de-sac out-and-back, or
     * parallel carriageways a few metres apart can jump progress to a
     * far-away part of the route that happens to be a metre closer. With a
     * hint, the best segment inside a ±[HINT_WINDOW_M] window wins when it
     * is within [HINT_ACCEPT_SLACK_M] of the global best distance; a real
     * detour (local best far away) still falls back to the global answer.
     */
    fun alongM(at: LatLon, hintM: Double?): Double {
        if (points.size < 2) return 0.0
        var bestDist = Double.MAX_VALUE
        var bestAlong = 0.0
        var localDist = Double.MAX_VALUE
        var localAlong = 0.0
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val segLen = cumulativeM[i + 1] - cumulativeM[i]
            val proj = projectOnSegment(at, a, b)
            val d = distanceM(at, proj.point)
            val along = cumulativeM[i] + segLen * proj.fraction
            if (d < bestDist) {
                bestDist = d
                bestAlong = along
            }
            if (hintM != null &&
                cumulativeM[i + 1] >= hintM - HINT_WINDOW_M &&
                cumulativeM[i] <= hintM + HINT_WINDOW_M &&
                d < localDist
            ) {
                localDist = d
                localAlong = along
            }
        }
        return if (hintM != null && localDist <= bestDist + HINT_ACCEPT_SLACK_M) {
            localAlong
        } else {
            bestAlong
        }
    }

    data class Proj(val point: LatLon, val fraction: Double)

    fun projectOnSegment(p: LatLon, a: LatLon, b: LatLon): Proj {
        // Local equirectangular projection around a.
        val kx = cos(Math.toRadians(a.lat)) * 111_320.0
        val ky = 110_540.0
        val ax = 0.0; val ay = 0.0
        val bx = (b.lon - a.lon) * kx
        val by = (b.lat - a.lat) * ky
        val px = (p.lon - a.lon) * kx
        val py = (p.lat - a.lat) * ky
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        val f = if (len2 <= 0.0) 0.0 else ((px - ax) * dx + (py - ay) * dy) / len2
        val fc = f.coerceIn(0.0, 1.0)
        return Proj(
            LatLon(a.lat + (b.lat - a.lat) * fc, a.lon + (b.lon - a.lon) * fc),
            fc,
        )
    }
}

/** Half-window (metres of route) searched around the along-route hint. */
private const val HINT_WINDOW_M = 400.0

/** Accept the in-window segment when at most this much farther than global. */
private const val HINT_ACCEPT_SLACK_M = 25.0

fun distanceM(a: LatLon, b: LatLon): Double {
    val r = 6_371_000.0
    val dLat = Math.toRadians(b.lat - a.lat)
    val dLon = Math.toRadians(b.lon - a.lon)
    val h = sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) *
        sin(dLon / 2) * sin(dLon / 2)
    return 2 * r * atan2(sqrt(h), sqrt(1 - h))
}

/**
 * Map an OSRM maneuver (type + modifier) to a cluster pictogram id and a
 * spoken-style instruction. Ids follow Pictograms.ALL (official table).
 */
fun maneuverPictogramAndText(type: String, modifier: String, name: String): Pair<Int, String> {
    val road = name.takeIf { it.isNotBlank() }
    fun onto(prefix: String) = if (road != null) "$prefix onto $road" else prefix
    return when (type) {
        "depart" -> PictogramId.CONTINUE_STRAIGHT to (if (road != null) "Head on $road" else "Head out")
        "arrive" -> PictogramId.DESTINATION to "Arrive at destination"
        "roundabout", "rotary" -> PictogramId.ROUNDABOUT_EXIT_180 to onto("At the roundabout, take the exit")
        "merge" -> when (modifier) {
            "slight left", "left" -> PictogramId.CONTINUE_LEFT to onto("Merge left")
            "slight right", "right" -> PictogramId.CONTINUE_RIGHT to onto("Merge right")
            else -> PictogramId.CONTINUE_STRAIGHT to onto("Merge")
        }
        "fork" -> when (modifier) {
            "left", "slight left", "sharp left" -> PictogramId.LEFT_AT_FORK to onto("Keep left at the fork")
            "right", "slight right", "sharp right" -> PictogramId.RIGHT_AT_FORK to onto("Keep right at the fork")
            else -> PictogramId.CONTINUE_STRAIGHT to onto("Continue straight")
        }
        "end of road" -> turnByModifier(modifier, road, endOfRoad = true)
        "continue" -> PictogramId.CONTINUE_STRAIGHT to (if (road != null) "Continue on $road" else "Continue straight")
        "new name" -> PictogramId.CONTINUE_STRAIGHT to (if (road != null) "Continue on $road" else "Continue straight")
        "off ramp" -> when (modifier) {
            "left", "slight left" -> PictogramId.TURN_LEFT to onto("Exit left")
            "right", "slight right" -> PictogramId.TURN_RIGHT to onto("Exit right")
            else -> PictogramId.EXIT_HIGHWAY to onto("Exit")
        }
        "on ramp" -> when (modifier) {
            "left", "slight left" -> PictogramId.CONTINUE_LEFT to onto("Merge left")
            "right", "slight right" -> PictogramId.CONTINUE_RIGHT to onto("Merge right")
            else -> PictogramId.CONTINUE_STRAIGHT to onto("Merge")
        }
        "turn" -> turnByModifier(modifier, road, endOfRoad = false)
        else -> turnByModifier(modifier, road, endOfRoad = false)
    }
}

private fun turnByModifier(modifier: String, road: String?, endOfRoad: Boolean): Pair<Int, String> {
    fun onto(prefix: String) = if (road != null) "$prefix onto $road" else prefix
    return when (modifier) {
        "left" -> PictogramId.TURN_LEFT to onto("Turn left")
        "slight left" -> PictogramId.SLIGHT_LEFT to onto("Turn slight left")
        "sharp left" -> PictogramId.SHARP_LEFT to onto("Turn sharp left")
        "right" -> PictogramId.TURN_RIGHT to onto("Turn right")
        "slight right" -> PictogramId.SLIGHT_RIGHT to onto("Turn slight right")
        "sharp right" -> PictogramId.SHARP_RIGHT to onto("Turn sharp right")
        "uturn" -> PictogramId.U_TURN to onto("Make a U-turn")
        else -> PictogramId.CONTINUE_STRAIGHT to when {
            endOfRoad -> onto("Turn")
            road != null -> "Continue on $road"
            else -> "Continue straight"
        }
    }
}

/** Parse an OSRM response body (geojson + steps). Throws on bad input. */
fun parseRouteJson(body: String): RouteData = parseRoutesJson(body).first()

internal const val NO_ROUTES_MESSAGE = "no routes in response"

/**
 * Parse every route in an OSRM response (alternatives included). Never
 * returns an empty list: throws [NavException.Osrm] when OSRM reports a
 * `code` other than `Ok`, IllegalArgumentException or JSONException on
 * any other unusable body.
 */
fun parseRoutesJson(body: String): List<RouteData> {
    val root = JSONObject(body)
    osrmErrorOrNull(root)?.let { throw it }
    val routes = root.optJSONArray("routes")
    require(routes != null && routes.length() > 0) { NO_ROUTES_MESSAGE }
    return (0 until routes.length()).map { parseRouteObject(routes.getJSONObject(it)) }
}

private fun parseRouteObject(route: JSONObject): RouteData {

    val geometry = route.getJSONObject("geometry")
    val coordArr = geometry.getJSONArray("coordinates")
    val points = (0 until coordArr.length()).map { i ->
        val c = coordArr.getJSONArray(i)
        LatLon(c.getDouble(1), c.getDouble(0)) // OSRM emits [lon, lat]
    }
    require(points.size >= 2) { "route geometry too short" }

    val cumulative = ArrayList<Double>(points.size)
    var acc = 0.0
    cumulative.add(0.0)
    for (i in 1 until points.size) {
        acc += distanceM(points[i - 1], points[i])
        cumulative.add(acc)
    }

    val steps = ArrayList<RouteStep>()
    val legs = route.optJSONArray("legs") ?: throw IllegalArgumentException("no legs in route")
    var along = 0.0
    for (l in 0 until legs.length()) {
        val legSteps = legs.getJSONObject(l).optJSONArray("steps") ?: continue
        for (sIdx in 0 until legSteps.length()) {
            val step = legSteps.getJSONObject(sIdx)
            val maneuver = step.optJSONObject("maneuver")
            val type = maneuver?.optString("type", "continue") ?: "continue"
            val modifier = maneuver?.optString("modifier", "") ?: ""
            val name = step.optString("name", "")
            val dist = step.optDouble("distance", 0.0)
            val (pictogram, instruction) = maneuverPictogramAndText(type, modifier, name)
            steps.add(RouteStep(along, dist, name, pictogram, instruction))
            along += dist
        }
    }
    require(steps.isNotEmpty()) { "route has no steps" }

    return RouteData(
        points = points,
        cumulativeM = cumulative,
        steps = steps,
        totalDistanceM = route.optDouble("distance", acc),
        totalDurationS = route.optDouble("duration", 0.0),
    )
}

/** Progress snapshot for the HUD at a given along-route distance. */
data class NavProgress(
    val instruction: String,
    val street: String,
    val distanceMeters: Int,
    val etaMinutes: Int,
    val pictogram: Int,
    val remainingMeters: Double,
    /** Perpendicular distance from the route geometry, metres (0 when on-route). */
    val offRouteM: Double = 0.0,
    /** Along-route position this progress was computed at, metres. */
    val alongM: Double = 0.0,
)

/** Minimum distance from [at] to any route segment. */
fun offRouteM(route: RouteData, at: LatLon): Double {
    if (route.points.size < 2) return 0.0
    var best = Double.MAX_VALUE
    for (i in 0 until route.points.size - 1) {
        val proj = route.projectOnSegment(at, route.points[i], route.points[i + 1])
        val d = distanceM(at, proj.point)
        if (d < best) best = d
    }
    return best
}

/** Progress at a geographic position (along-route + off-route distance). */
fun progressAt(route: RouteData, at: LatLon): NavProgress {
    val along = route.alongM(at)
    return progressAt(route, along).copy(offRouteM = offRouteM(route, at))
}

/**
 * Progress at a geographic position, biased to stay near [hintAlongM] (the
 * previous along-route position) so parallel/looping geometry cannot snap
 * progress across the route. See [RouteData.alongM] with a hint.
 */
fun progressAt(route: RouteData, at: LatLon, hintAlongM: Double?): NavProgress {
    val along = route.alongM(at, hintAlongM)
    return progressAt(route, along).copy(offRouteM = offRouteM(route, at))
}

/**
 * The instruction to show at [alongM]: the NEXT maneuver (what the rider
 * is approaching), with distance to it. Past the final step this reports
 * arrival at the destination.
 */
fun progressAt(route: RouteData, alongM: Double): NavProgress {
    val steps = route.steps
    val remainingTotal = (route.totalDistanceM - alongM).coerceAtLeast(0.0)
    val etaMin = if (route.totalDistanceM > 0) {
        (route.totalDurationS * remainingTotal / route.totalDistanceM / 60).toInt()
    } else {
        0
    }
    // First step that has not ended yet is the current segment; its END
    // maneuver is the next step's maneuver (or arrival for the last step).
    val idx = steps.indexOfFirst { alongM < it.endAlongM }.let { if (it < 0) steps.lastIndex else it }
    val current = steps[idx]
    val next = steps.getOrNull(idx + 1)
    return if (next == null) {
        NavProgress(
            instruction = "Arrive at destination",
            street = current.name,
            distanceMeters = remainingTotal.toInt().coerceAtLeast(0),
            etaMinutes = etaMin,
            pictogram = PictogramId.DESTINATION,
            remainingMeters = remainingTotal,
            alongM = alongM,
        )
    } else {
        NavProgress(
            instruction = next.instruction,
            street = next.name.ifBlank { current.name },
            distanceMeters = (next.startAlongM - alongM).toInt().coerceAtLeast(0),
            etaMinutes = etaMin,
            pictogram = next.pictogram,
            remainingMeters = remainingTotal,
            alongM = alongM,
        )
    }
}
