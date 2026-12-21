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

    @Test
    fun `discovers physical multi-camera lenses filters depth sensors and defaults to primary wide`() {
        val system = sampleMultiLensSystem()
        assertEquals(listOf("Ultrawide", "Wide", "Telephoto", "Front"), system.lenses.map { it.label })
        assertEquals(
            listOf("back:phys:0:2", "back:phys:0:3", "back:phys:0:4", "front:log:1"),
            system.lenses.map { it.id },
        )

        val defaultCaps = system.capabilitiesFor(null)
        assertEquals("back:phys:0:3", defaultCaps.activeLens(null)?.id)
        assertTrue(TripVideoQuality.UHD in defaultCaps.qualities)
        assertTrue(TripFrameRate.FPS_60 in defaultCaps.frameRates)
    }

    @Test
    fun `switching to lower-capability lens downgrades unsupported resolution and frame rate`() {
        val system = sampleMultiLensSystem()
        val uwCaps = system.capabilitiesFor("back:phys:0:2")
        val resolvedUw = uwCaps.resolve(
            TripVideoSettings(
                quality = TripVideoQuality.UHD,
                frameRate = TripFrameRate.FPS_60,
                lensId = "back:phys:0:2",
            ),
        )
        assertEquals(
            TripVideoSettings(
                quality = TripVideoQuality.FHD,
                frameRate = TripFrameRate.FPS_30,
                lensId = "back:phys:0:2",
            ),
            resolvedUw,
        )
    }

    private fun sampleMultiLensSystem(): ProbedCameraSystem {
        val fastFps = setOf(30..30, 60..60)
        val uwSensor = RawSensorSpec(
            cameraId = "2",
            facing = TripLensFacing.BACK,
            focalLengthMm = 2.2f,
            sensorWidthMm = 4.8f,
            sensorHeightMm = 3.6f,
            maxVideoWidth = 1920,
            maxVideoHeight = 1080,
            aeFpsRanges = setOf(30..30),
        )
        val frontSensor = RawSensorSpec(
            cameraId = "1",
            facing = TripLensFacing.FRONT,
            focalLengthMm = 3.0f,
            sensorWidthMm = 4.5f,
            sensorHeightMm = 3.4f,
            maxVideoWidth = 1920,
            maxVideoHeight = 1080,
            aeFpsRanges = setOf(30..30),
        )
        val logicalBack = RawLogicalCameraSpec(
            logicalSensor = RawSensorSpec("0", TripLensFacing.BACK, 6.9f, 9.8f, 7.3f, aeFpsRanges = fastFps),
            supportedQualities = TripVideoQuality.entries.toSet(),
            physicalSensors = listOf(
                RawSensorSpec("4", TripLensFacing.BACK, 18.0f, 5.6f, 4.2f, aeFpsRanges = fastFps),
                uwSensor,
                RawSensorSpec("3", TripLensFacing.BACK, 6.9f, 9.8f, 7.3f, aeFpsRanges = fastFps),
                RawSensorSpec("5", TripLensFacing.BACK, 1.8f, 3.0f, 2.2f, isBackwardCompatible = false),
            ),
        )
        val front = RawLogicalCameraSpec(
            logicalSensor = frontSensor,
            supportedQualities = setOf(TripVideoQuality.HD, TripVideoQuality.FHD),
        )
        return TripCameraLensCatalog.buildSystem(listOf(logicalBack, front))
    }

    @Test
    fun `disambiguates dual telephotos by optical focal length mm and deduplicates hybrid standalone lenses`() {
        val allQualities = TripVideoQuality.entries.toSet()
        val logicalBack = RawLogicalCameraSpec(
            logicalSensor = RawSensorSpec("0", TripLensFacing.BACK, 6.8f, 9.8f, 7.3f),
            supportedQualities = allQualities,
            physicalSensors = listOf(
                RawSensorSpec("2", TripLensFacing.BACK, 2.2f, 4.8f, 3.6f),
                RawSensorSpec("3", TripLensFacing.BACK, 6.8f, 9.8f, 7.3f),
                RawSensorSpec("4", TripLensFacing.BACK, 9.2f, 4.4f, 3.3f), // ~72mm eq
                RawSensorSpec("5", TripLensFacing.BACK, 18.4f, 5.6f, 4.2f), // ~114mm eq
            ),
        )
        // Suppose OEM also exposes camera "2" as its own standalone logical camera:
        val standaloneUw = RawLogicalCameraSpec(
            logicalSensor = RawSensorSpec("2", TripLensFacing.BACK, 2.2f, 4.8f, 3.6f),
            supportedQualities = setOf(TripVideoQuality.FHD),
        )

        val system = TripCameraLensCatalog.buildSystem(listOf(logicalBack, standaloneUw))
        assertEquals(4, system.lenses.size)
        assertEquals("back:log:2", system.lenses.first().id)
        assertEquals(listOf("Ultrawide", "Wide", "Telephoto 72mm", "Telephoto 114mm"), system.lenses.map { it.label })
    }
}
