package dev.tvsopen.trip

import android.graphics.Bitmap
import android.graphics.Color
import androidx.media3.common.util.UnstableApi
import dev.tvsopen.protocol.RoninU368Signals
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK])
class TripSummaryExportTest {

    @Test
    fun `pacing duration and overlay timestamp mapping resolve recap and real-time windows`() {
        val oneHourUs = 3_600_000_000L
        assertEquals(15_000_000L, SummaryVideoPacing.RECAP_15S.computeOutputDurationUs(oneHourUs))
        assertEquals(30_000_000L, SummaryVideoPacing.RECAP_30S.computeOutputDurationUs(oneHourUs))
        assertEquals(60_000_000L, SummaryVideoPacing.RECAP_60S.computeOutputDurationUs(oneHourUs))

        val twentySecUs = 20_000_000L
        assertEquals(twentySecUs, SummaryVideoPacing.REALTIME_1X.computeOutputDurationUs(twentySecUs))

        val mappedMid = SummaryVideoBitmapOverlay.mapPresentationToTripUs(
            presentationTimeUs = 15_000_000L,
            outputDurationUs = 30_000_000L,
            windowStartUs = 100_000_000L,
            windowEndUs = 400_000_000L,
        )
        assertEquals(250_000_000L, mappedMid)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test
    fun `canvas renderer and video overlay render static card and animated frames in both stage modes`() {
        val root = Files.createTempDirectory("summary-export-test").toFile()
        try {
            val request = createSampleExportRequest(root, SummaryStageBackground.MEDIA)
            val portraitCard = TripSummaryExporter.renderCardBitmap(
                request = request,
                activeAnalytics = request.fullAnalytics,
                aspect = SummaryExportAspect.PORTRAIT,
                captureTimeUs = 15_000_000L,
            )
            assertEquals(SummaryExportAspect.PORTRAIT.width, portraitCard.width)
            assertEquals(SummaryExportAspect.PORTRAIT.height, portraitCard.height)
            portraitCard.recycle()

            val gpsRequest = request.copy(
                config = request.config.copy(stageBackground = SummaryStageBackground.GPS_TRACK),
            )
            val renderer = TripSummaryCanvasRenderer(
                files = gpsRequest.files,
                manifest = gpsRequest.manifest,
                timeline = gpsRequest.timeline,
                config = gpsRequest.config,
                activeAnalytics = gpsRequest.fullAnalytics,
                fullChartPoints = gpsRequest.fullAnalytics?.chartPoints.orEmpty(),
                totalDurationUs = gpsRequest.totalDurationUs,
                rangeStartUs = gpsRequest.rangeStartUs,
                rangeEndUs = gpsRequest.rangeEndUs,
                highlightRange = false,
            )
            SummaryVideoBitmapOverlay(
                renderer = renderer,
                width = SummaryExportAspect.LANDSCAPE.width,
                height = SummaryExportAspect.LANDSCAPE.height,
                windowStartUs = 0L,
                windowEndUs = 30_000_000L,
                outputDurationUs = 15_000_000L,
            ).use { overlay ->
                val frameStart = overlay.getBitmap(0L).copy(Bitmap.Config.ARGB_8888, false)
                val frameEnd = overlay.getBitmap(15_000_000L).copy(Bitmap.Config.ARGB_8888, false)
                assertEquals(SummaryExportAspect.LANDSCAPE.width, frameStart.width)
                assertTrue(
                    "expected animated playhead/rider movement between start and end frames",
                    !frameStart.sameAs(frameEnd),
                )
                frameStart.recycle()
                frameEnd.recycle()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    private fun createSampleExportRequest(
        root: File,
        bgMode: SummaryStageBackground,
    ): SummaryExportRequest {
        val store = TripStore(root)
        val manifest = TripManifest(
            id = "trip-20261221-130000-test",
            vehicle = "ronin_u368",
            catalogId = "ronin_u368",
            catalogRevision = 1,
            createdWallMs = 1_700_000_000L,
            state = CaptureState.READY,
            audioRequested = false,
            mode = TripCaptureMode.LOG_ONLY,
            durationUs = 30_000_000L,
        )
        val files = store.create(manifest)
        files.mediaDir.mkdirs()
        val photoFile = File(files.mediaDir, "bg.png")
        val sampleBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.BLUE)
        }
        photoFile.outputStream().use { out -> sampleBmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
        sampleBmp.recycle()

        val header = JournalHeader("ronin_u368", "ronin_u368", 1, monoStartNs = 0L, wallStartMs = 1_700_000_000L)
        val records = listOf(
            LinkRecord(0L, true),
            GpsRecord(0L, 19.2000, -99.2000, speedMps = 12f, altitudeM = 2300.0),
            BaroRecord(0L, 775f),
            GpsRecord(15_000_000L, 19.2050, -99.2020, speedMps = 24f, altitudeM = 2360.0),
            BaroRecord(15_000_000L, 769f),
            GpsRecord(30_000_000L, 19.2100, -99.2050, speedMps = 18f, altitudeM = 2410.0),
            BaroRecord(30_000_000L, 764f),
            EndRecord(30_000_000L),
        )
        val journal = Journal(header, records, complete = true, skippedLines = 0)
        val timeline = TripTimeline.build(journal, RoninU368Signals.catalog)
        val full = TripSummaryEngine.analyze(timeline)
        assertNotEquals(0, full.chartPoints.size)
        val config = TripSummaryConfig(
            stageBackground = bgMode,
            wholeTripPhotoPath = "media/bg.png",
            showInsetElement = true,
        )
        return SummaryExportRequest(
            files = files,
            manifest = manifest,
            timeline = timeline,
            config = config,
            fullAnalytics = full,
            rangeAnalytics = full,
            totalDurationUs = 30_000_000L,
            rangeStartUs = 0L,
            rangeEndUs = 30_000_000L,
            filterStatsToRange = false,
        )
    }
}
