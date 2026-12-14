// The pure pieces of in-app navigation: off-route timer, status chip rule
// and the distance / ETA formatting the screen shows.

package dev.tvsopen.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class MapNavPolicyTest {

    @Test
    fun `off-route timer fires once after strictly more than the hold`() {
        val t = OffRouteTimer()
        assertFalse(t.shouldReroute(61.0, 0))
        assertFalse(t.shouldReroute(61.0, 10_000))
        assertTrue(t.shouldReroute(61.0, 10_001))
        // Re-armed: the next reroute needs a fresh hold.
        assertFalse(t.shouldReroute(61.0, 10_002))
        assertFalse(t.shouldReroute(61.0, 20_002))
        assertTrue(t.shouldReroute(61.0, 20_003))
    }

    @Test
    fun `off-route timer ignores 60 m and resets on route`() {
        val t = OffRouteTimer()
        assertFalse(t.shouldReroute(60.0, 0))
        assertFalse(t.shouldReroute(60.0, 60_000))
        assertFalse(t.shouldReroute(100.0, 60_000))
        assertFalse(t.shouldReroute(10.0, 65_000))
        assertFalse(t.shouldReroute(100.0, 70_001))
        assertFalse(t.shouldReroute(100.0, 80_001))
        t.reset()
        assertFalse(t.shouldReroute(100.0, 90_002))
    }

    @Test
    fun `status texts are the strings the screen always showed`() {
        assertEquals("Waiting for GPS fix — turn Location on if this stays", NavStatus.WaitingForGps.text)
        assertEquals("Search a destination to start", NavStatus.Ready.text)
        assertEquals("Location permission needed for in-app navigation", NavStatus.LocationPermissionNeeded.text)
        assertEquals("Location unavailable: null", NavStatus.LocationUnavailable(null).text)
        assertEquals("Searching…", NavStatus.Searching.text)
        assertEquals("Place not found", NavStatus.PlaceNotFound.text)
        assertEquals("Tap a result", NavStatus.TapAResult.text)
        assertEquals("Search failed: x", NavStatus.SearchFailed("x").text)
        assertEquals("Found: Home", NavStatus.Found("Home").text)
        assertEquals("Routing…", NavStatus.Routing.text)
        assertEquals("Routing failed: x", NavStatus.RoutingFailed("x").text)
        assertEquals("Navigating to Home", NavStatus.Navigating("Home").text)
        assertEquals("Rerouting…", NavStatus.Rerouting.text)
        assertEquals("Reroute failed: x", NavStatus.RerouteFailed("x").text)
        assertEquals("Stopped", NavStatus.Stopped.text)
    }

    @Test
    fun `while navigating only rerouting and failures show the status chip`() {
        val nav = MapNavUiState(navigating = true)
        assertFalse(nav.copy(status = NavStatus.Navigating("Home")).showStatus)
        assertTrue(nav.copy(status = NavStatus.Rerouting).showStatus)
        assertTrue(nav.copy(status = NavStatus.RerouteFailed("x")).showStatus)
        // The old string match showed this one because the label contains "failed".
        assertFalse(nav.copy(status = NavStatus.Navigating("Failed Dreams Cafe")).showStatus)
        // Before navigating, everything shows.
        assertTrue(MapNavUiState(status = NavStatus.Found("Home")).showStatus)
    }

    @Test
    fun `distance switches to kilometres at 1000 m`() {
        assertEquals("0 m", fmtDistance(0.4))
        assertEquals("999 m", fmtDistance(999.9))
        assertEquals("1.0 km", fmtDistance(1000.0))
        assertEquals("12.3 km", fmtDistance(12_345.0))
    }

    @Test
    fun `eta is a 12-hour clock time`() {
        val utc = TimeZone.getTimeZone("UTC")
        // 1970-01-01 13:05 UTC.
        val now = (13 * 60 + 5) * 60_000L
        assertEquals("1:05 PM", fmtClockEta(0, now, utc))
        assertEquals("2:15 PM", fmtClockEta(70, now, utc))
        assertEquals("12:00 AM", fmtClockEta(0, 0, utc))
    }
}
