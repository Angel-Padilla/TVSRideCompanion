package dev.tvsopen.trip

import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.RoninU368Signals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripGpsTest {
    @Test
    fun `gpsSpeed signal supports value gauge bar and threshold indicator presentations`() {
        val sig = PhoneGpsSignals.gpsSpeed
        assertEquals("gps.speed", sig.id)
        assertEquals("GPS speed", sig.label)
        assertEquals("km/h", sig.unit)
        assertEquals("Phone GPS", PhoneGpsSignals.frameLabel(sig.frameId))
        assertEquals("5A 10", PhoneGpsSignals.frameLabel(0x10))
        assertEquals(
            setOf(Presentation.VALUE, Presentation.GAUGE, Presentation.BAR, Presentation.THRESHOLD),
            sig.presentations,
        )
        assertEquals(sig, PhoneGpsSignals.resolveSignal(RoninU368Signals.catalog, "gps.speed"))
        assertEquals(sig, PhoneGpsSignals.resolveSignal(null, "gps.speed"))
        assertNotNull(PhoneGpsSignals.resolveSignal(RoninU368Signals.catalog, "u368.10.speed"))
    }

    @Test
    fun `gpsMiniMap signal resolves without BLE catalog and exposes dedicated minimap presentation`() {
        val miniMap = PhoneGpsSignals.gpsMiniMap
        assertEquals("gps.minimap", miniMap.id)
        assertEquals("GPS mini-map", miniMap.label)
        assertEquals(PhoneGpsSignals.GPS_FRAME_ID, miniMap.frameId)
        assertEquals(setOf(Presentation.MINIMAP), miniMap.presentations)
        assertTrue(PhoneGpsSignals.isGpsSignal(miniMap.id))
        assertEquals(miniMap, PhoneGpsSignals.resolveSignal(RoninU368Signals.catalog, "gps.minimap"))
        assertEquals(miniMap, PhoneGpsSignals.resolveSignal(null, "gps.minimap"))
    }

    @Test
    fun `resolver prefers Doppler speed clamps parked jitter and rejects stale or wildly inaccurate fixes`() {
        val resolver = GpsSpeedResolver(minMonoNanos = 1_000_000_000L)

        // Pre-start cached fix is rejected.
        assertNull(
            resolver.accept(
                RawGpsFix(elapsedRealtimeNanos = 900_000_000L, latitude = 19.4326, longitude = -99.1332, speedMps = 5f),
                receivedMonoNanos = 1_100_000_000L,
            ),
        )

        // Parked multipath jitter (0.45 m/s when speedAccuracy is 1.2 m/s) clamps cleanly to 0.0 km/h.
        val parked = requireNotNull(
            resolver.accept(
                RawGpsFix(
                    elapsedRealtimeNanos = 1_500_000_000L,
                    latitude = 19.4326,
                    longitude = -99.1332,
                    speedMps = 0.45f,
                    speedAccuracyMps = 1.2f,
                    accuracyM = 4.0f,
                ),
            ),
        )
        assertEquals(0f, parked.speedMps!!, 1e-6f)
        assertEquals(0L, GpsSpeedResolver.mpsToDeciKmh(parked.speedMps!!))

        // Clean 20.0 m/s GNSS Doppler speed -> 72.0 km/h (720 deci-km/h).
        val cruising = requireNotNull(
            resolver.accept(
                RawGpsFix(
                    elapsedRealtimeNanos = 2_500_000_000L,
                    latitude = 19.4328,
                    longitude = -99.1332,
                    speedMps = 20.0f,
                    speedAccuracyMps = 0.25f,
                    accuracyM = 3.2f,
                ),
            ),
        )
        assertEquals(72.0, cruising.speedKmh!!, 1e-4)
        assertEquals(720L, GpsSpeedResolver.mpsToDeciKmh(cruising.speedMps!!))

        // Degraded indoor/cell fix (accuracy = 120 m) omits speed rather than reporting a bogus spike.
        val degraded = requireNotNull(
            resolver.accept(
                RawGpsFix(
                    elapsedRealtimeNanos = 3_500_000_000L,
                    latitude = 19.4400,
                    longitude = -99.1400,
                    speedMps = 45.0f,
                    accuracyM = 120f,
                ),
            ),
        )
        assertNull(degraded.speedMps)
    }

    @Test
    fun `resolver derives fallback ground speed from consecutive coordinates when Doppler speed is absent`() {
        val resolver = GpsSpeedResolver(minMonoNanos = 0L)
        // Fix 1 at t = 1.0 s: no prior fix and no Doppler speed -> speedMps is null.
        val first = requireNotNull(
            resolver.accept(
                RawGpsFix(
                    elapsedRealtimeNanos = 1_000_000_000L,
                    latitude = 19.0000,
                    longitude = -99.0000,
                    accuracyM = 3f,
                ),
            ),
        )
        assertNull(first.speedMps)

        // Fix 2 at t = 2.0 s: ~11.12 m north (0.0001 deg latitude) over 1.0 s -> ~40.0 km/h!
        val second = requireNotNull(
            resolver.accept(
                RawGpsFix(
                    elapsedRealtimeNanos = 2_000_000_000L,
                    latitude = 19.0001,
                    longitude = -99.0000,
                    accuracyM = 3f,
                ),
            ),
        )
        val derivedKmh = requireNotNull(second.speedKmh)
        assertTrue("expected ~40 km/h from 11.12 m/s, got $derivedKmh", derivedKmh in 39.5..40.6)
    }
}
