package dev.tvsopen.trip

import dev.tvsopen.protocol.RoninU368Signals
import java.io.StringReader
import java.io.StringWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripLogAndSummaryTest {

    @Test
    fun `barometer journal records and log-only manifest round-trip cleanly`() {
        val header = JournalHeader(
            vehicle = "ronin_u368",
            catalogId = "ronin_u368",
            catalogRevision = 1,
            monoStartNs = 1_000_000L,
            wallStartMs = 1_700_000_000L,
        )
        val out = StringWriter()
        TelemetryJournalWriter(out, header).use { w ->
            w.append(LinkRecord(0L, true))
            w.append(BaroRecord(250_000L, 982.5f))
            w.append(GpsRecord(500_000L, 19.2500, -99.2000, speedMps = 18.0f, altitudeM = 2510.0))
            w.finish(1_000_000L)
        }
        val readBack = TelemetryJournalReader.read(StringReader(out.toString()))
        assertNotNull(readBack)
        assertTrue(readBack!!.complete)
        val baro = readBack.records.filterIsInstance<BaroRecord>().single()
        assertEquals(250_000L, baro.tUs)
        assertEquals(982.5f, baro.pressureHpa, 0.01f)

        val manifest = TripManifest(
            id = "trip-20261221-120000-abcd",
            vehicle = "ronin_u368",
            catalogId = "ronin_u368",
            catalogRevision = 1,
            createdWallMs = 1_700_000_000L,
            state = CaptureState.READY,
            audioRequested = false,
            mode = TripCaptureMode.LOG_ONLY,
            durationUs = 120_000_000L,
        )
        val decoded = TripManifestCodec.decode(TripManifestCodec.encode(manifest))
        assertEquals(TripCaptureMode.LOG_ONLY, decoded?.mode)
        assertEquals(120_000_000L, decoded?.durationUs)
    }

    @Test
    fun `barometer altitude fuser anchors to GPS baseline and tracks climb cleanly`() {
        val baro = listOf(
            BaroRecord(0L, 780.0f),
            BaroRecord(10_000_000L, 775.0f),
            BaroRecord(20_000_000L, 770.0f),
            BaroRecord(30_000_000L, 765.0f),
        )
        val gps = listOf(
            GpsRecord(0L, 19.20, -99.20, altitudeM = 2250.0, accuracyM = 5f),
            GpsRecord(30_000_000L, 19.22, -99.21, altitudeM = 2410.0, accuracyM = 5f),
        )
        val fused = BaroAltitudeFuser.fuse(baro, gps)
        assertEquals(AltitudeSource.FUSED_BARO_GPS, fused.source)
        assertTrue("expected positive elevation gain, got ${fused.gainM}", fused.gainM > 80.0)
        assertEquals(0.0, fused.lossM, 1.0)
        assertNotNull(fused.altitudeAt(15_000_000L))
        assertTrue(fused.altitudeAt(30_000_000L)!! > fused.altitudeAt(0L)!!)
    }

    @Test
    fun `Approach A media resolver handles whole-trip fallback point crossfade and synced video range`() {
        val config = TripSummaryConfig(
            stageBackground = SummaryStageBackground.GPS_TRACK,
            gradingOpacity = 0.64f,
            wholeTripPhotoPath = "media/whole.jpg",
            wholeTripPhotoLabel = "Whole trip",
            items = listOf(
                SummaryMediaItem(
                    id = "pin1",
                    kind = SummaryMediaKind.PHOTO,
                    placement = SummaryPlacementKind.POINT,
                    relativePath = "media/overlook.jpg",
                    label = "Overlook",
                    atUs = 20_000_000L,
                    radiusUs = 10_000_000L,
                ),
                SummaryMediaItem(
                    id = "vid1",
                    kind = SummaryMediaKind.VIDEO,
                    placement = SummaryPlacementKind.RANGE,
                    relativePath = "media/twisties.mp4",
                    label = "Twisties",
                    startUs = 40_000_000L,
                    endUs = 60_000_000L,
                    videoTrimStartUs = 5_000_000L,
                ),
            ),
        )
        val roundTrip = TripSummaryConfigCodec.decode(TripSummaryConfigCodec.encode(config))
        assertEquals(config, roundTrip)

        // Far from pins/ranges -> whole-trip fallback
        val atStart = SummaryMediaResolver.resolveAt(config, 2_000_000L)
        assertEquals("media/whole.jpg", atStart.primaryPath)
        assertEquals(0f, atStart.secondaryBlend, 0.001f)

        // Halfway into point pin radius -> crossfades primary overlook with whole-trip fallback
        val nearPin = SummaryMediaResolver.resolveAt(config, 25_000_000L)
        assertEquals("media/overlook.jpg", nearPin.primaryPath)
        assertEquals("media/whole.jpg", nearPin.secondaryPhotoPath)
        assertEquals(0.25f, nearPin.secondaryBlend, 0.01f)

        // Inside video range -> video clip takes precedence with exact seek offset
        val inVideo = SummaryMediaResolver.resolveAt(config, 47_000_000L)
        assertEquals(SummaryMediaKind.VIDEO, inVideo.primaryKind)
        assertEquals("media/twisties.mp4", inVideo.primaryPath)
        assertEquals(12_000_000L, inVideo.primaryVideoSeekUs)
    }

    @Test
    fun `trip summary engine computes full-trip and selected-range speed and elevation metrics`() {
        val timeline = sampleClimbAndSprintTimeline()
        val full = TripSummaryEngine.analyze(timeline)
        assertEquals(30_000_000L, full.totalDurationUs)
        assertEquals(108.0, full.topSpeedKmh ?: 0.0, 0.5)
        assertTrue(full.distanceKm > 0.4)
        assertTrue(full.elevation.gainM > 40.0)

        // Filtering to the initial gentle 0..10s cruise segment excludes the 108 km/h sprint at 20s
        val firstThird = TripSummaryEngine.analyze(
            timeline = timeline,
            rangeStartUs = 0L,
            rangeEndUs = 10_000_000L,
        )
        assertEquals(10_000_000L, firstThird.totalDurationUs)
        assertEquals(36.0, firstThird.topSpeedKmh ?: 0.0, 0.5)
    }

    @Test
    fun `EXIF timestamp matcher maps in-ride photo wall clock to trip timeline offset`() {
        val startMs = 1_700_000_000_000L
        val durUs = 1_800_000_000L // 30 minutes
        val midRideOffset = TripSummaryMediaStore.computeMatchingOffsetUs(
            photoWallMs = startMs + 600_000L,
            tripWallStartMs = startMs,
            tripDurationUs = durUs,
        )
        assertEquals(600_000_000L, midRideOffset)
        assertNull(TripSummaryMediaStore.computeMatchingOffsetUs(startMs + 9_000_000L, startMs, durUs))
    }

    private fun sampleClimbAndSprintTimeline(): TripTimeline {
        val header = JournalHeader("ronin_u368", "ronin_u368", 1, monoStartNs = 0L, wallStartMs = 1_700_000_000L)
        val records = listOf(
            LinkRecord(0L, true),
            GpsRecord(0L, 19.2000, -99.2000, speedMps = 10.0f, altitudeM = 2300.0),
            BaroRecord(0L, 775.0f),
            GpsRecord(10_000_000L, 19.2010, -99.2000, speedMps = 10.0f, altitudeM = 2320.0),
            BaroRecord(10_000_000L, 772.0f),
            GpsRecord(20_000_000L, 19.2040, -99.2000, speedMps = 30.0f, altitudeM = 2355.0),
            BaroRecord(20_000_000L, 768.0f),
            GpsRecord(30_000_000L, 19.2070, -99.2000, speedMps = 20.0f, altitudeM = 2375.0),
            BaroRecord(30_000_000L, 766.0f),
            EndRecord(30_000_000L),
        )
        val journal = Journal(header, records, complete = true, skippedLines = 0)
        return TripTimeline.build(journal, RoninU368Signals.catalog)
    }
}
