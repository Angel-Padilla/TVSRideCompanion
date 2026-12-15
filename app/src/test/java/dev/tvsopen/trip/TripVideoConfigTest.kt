package dev.tvsopen.trip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TripVideoConfigTest {

    @Test
    fun `defaults are 1080p at 30 fps and unknown persisted values fall back`() {
        val defaults = TripVideoSettings()
        assertEquals(TripVideoQuality.FHD, defaults.quality)
        assertEquals(TripFrameRate.FPS_30, defaults.frameRate)
        assertEquals("1080p · 30 fps", defaults.summaryLabel)

        assertEquals(TripVideoQuality.UHD, TripVideoQuality.fromId("2160p"))
        assertEquals(TripVideoQuality.FHD, TripVideoQuality.fromId("unknown"))
        assertEquals(TripVideoQuality.FHD, TripVideoQuality.fromId(null))

        assertEquals(TripFrameRate.FPS_60, TripFrameRate.fromFps(60))
        assertEquals(TripFrameRate.FPS_30, TripFrameRate.fromFps(120))
    }

    @Test
    fun `camera capabilities detect supported qualities and target frame rates`() {
        val full = SupportedVideoCapabilities.fromCamera(
            supportedQualities = setOf(TripVideoQuality.SD, TripVideoQuality.HD, TripVideoQuality.FHD),
            aeFpsRanges = listOf(15..15, 24..24, 15..30, 30..30, 30..60, 60..60),
        )
        assertTrue(full.probed)
        assertEquals(
            setOf(TripVideoQuality.SD, TripVideoQuality.HD, TripVideoQuality.FHD),
            full.qualities,
        )
        assertEquals(
            setOf(TripFrameRate.FPS_24, TripFrameRate.FPS_30, TripFrameRate.FPS_60),
            full.frameRates,
        )

        val basic30Only = SupportedVideoCapabilities.fromCamera(
            supportedQualities = setOf(TripVideoQuality.HD, TripVideoQuality.FHD),
            aeFpsRanges = listOf(15..30, 30..30),
        )
        assertEquals(setOf(TripFrameRate.FPS_30), basic30Only.frameRates)
    }

    @Test
    fun `resolve downgrades unsupported saved settings cleanly`() {
        val caps = SupportedVideoCapabilities(
            qualities = setOf(TripVideoQuality.SD, TripVideoQuality.HD),
            frameRates = setOf(TripFrameRate.FPS_30),
            probed = true,
        )
        val desired = TripVideoSettings(
            quality = TripVideoQuality.UHD,
            frameRate = TripFrameRate.FPS_60,
        )
        assertEquals(
            TripVideoSettings(quality = TripVideoQuality.HD, frameRate = TripFrameRate.FPS_30),
            caps.resolve(desired),
        )
    }

    @Test
    fun `bestAeFpsRange prefers fixed frame rate over variable range`() {
        val ranges = listOf(12..30, 15..30, 30..30, 15..60, 60..60)
        assertEquals(30..30, SupportedVideoCapabilities.bestAeFpsRange(30, ranges))
        assertEquals(60..60, SupportedVideoCapabilities.bestAeFpsRange(60, ranges))
        assertEquals(15..30, SupportedVideoCapabilities.bestAeFpsRange(30, listOf(12..30, 15..30)))
        assertEquals(24..24, SupportedVideoCapabilities.bestAeFpsRange(24, emptyList()))
    }
}
