package dev.tvsopen.ui.trip

import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.tvsopen.data.DataExport
import dev.tvsopen.trip.AltitudeSample
import dev.tvsopen.trip.AltitudeSource
import dev.tvsopen.trip.CaptureState
import dev.tvsopen.trip.FusedElevationProfile
import dev.tvsopen.trip.SummaryInstantSample
import dev.tvsopen.trip.TripAnalytics
import dev.tvsopen.trip.TripCaptureMode
import dev.tvsopen.trip.TripManifest
import dev.tvsopen.trip.TripReviewController
import dev.tvsopen.trip.TripShareController
import dev.tvsopen.trip.TripShareHelper
import dev.tvsopen.trip.TripStore
import dev.tvsopen.trip.TripSummaryController
import dev.tvsopen.trip.VideoInfo
import dev.tvsopen.ui.screenshot.DEVICE_QUALIFIERS
import dev.tvsopen.ui.screenshot.RegisterComposeHostActivity
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import dev.tvsopen.ui.theme.TVSRideTheme
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK], qualifiers = DEVICE_QUALIFIERS)
class TripShareDrawerTest {

    private val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RegisterComposeHostActivity()).around(composeRule)

    @Test
    fun shareHelperAllocatesInFileProviderCacheDirFormatsCaptionAndBuildsSendIntent() {
        val ctx = composeRule.activity
        val first = TripShareHelper.allocateShareFile(ctx, "trip-1", "card.png")
        first.writeText("dummy")
        assertEquals(DataExport.EXPORT_DIR, first.parentFile?.name)

        val caption = TripShareHelper.formatRideCaption(sampleShareAnalytics())
        assertEquals("18.40 km · Top 96.5 km/h · Avg 58.2 km/h · +420 m elev", caption)

        val uri = Uri.parse("content://dev.tvsopen.fileprovider/export/card.png")
        val withCaption = TripShareHelper.buildSendIntent(uri, "card.png", "image/png", caption)
        assertEquals(Intent.ACTION_SEND, withCaption.action)
        assertEquals("image/png", withCaption.type)
        assertEquals(caption, withCaption.getStringExtra(Intent.EXTRA_TEXT))
        assertTrue((withCaption.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)

        val noCaption = TripShareHelper.buildSendIntent(uri, "card.png", "image/png", null)
        assertNull(noCaption.getStringExtra(Intent.EXTRA_TEXT))
    }

    @Test
    fun shareDrawerShowsSocialOptionsAndPreparesPngCardForLoggedAndVideoTrips() {
        val root = Files.createTempDirectory("share-drawer-test").toFile()
        try {
            val ctx = composeRule.activity
            val store = TripStore(root)
            val reviewWithVideo = createVideoReviewState(store)
            val tripId = reviewWithVideo.manifest!!.id
            val summaryController = TripSummaryController(ctx, tripId, store)
            val shareController = TripShareController(ctx, tripId)
            val summaryState = TripSummaryController.State(
                fullAnalytics = sampleShareAnalytics(),
                totalDurationUs = 600_000_000L,
            )

            composeRule.setContent {
                val shareState = shareController.state.collectAsStateWithLifecycle().value
                TVSRideTheme {
                    TripShareDrawerContent(
                        reviewState = reviewWithVideo,
                        summaryState = summaryState,
                        summaryController = summaryController,
                        shareState = shareState,
                        shareController = shareController,
                    )
                }
            }

            composeRule.onNodeWithText("18.40 km · Top 96.5 km/h · Avg 58.2 km/h · +420 m elev").assertIsDisplayed()
            composeRule.onNodeWithTag(SHARE_PNG_CARD_BUTTON_TAG).assertIsDisplayed()
            composeRule.onNodeWithTag(SHARE_SUMMARY_MP4_BUTTON_TAG).assertIsDisplayed()
            composeRule.onNodeWithTag(SHARE_HUD_VIDEO_BUTTON_TAG).assertIsDisplayed()

            composeRule.onNodeWithTag(SHARE_PNG_CARD_BUTTON_TAG).performClick()
            awaitRealIoCompletion(shareController)
            assertNull(shareController.state.value.progress?.error)
            val prepared = shareController.state.value.readyToShare
            assertNotNull(prepared)
            assertTrue(File(prepared!!.file.absolutePath).isFile)
            assertEquals("image/png", prepared.mimeType)

            shareController.close()
            summaryController.close()
        } finally {
            root.deleteRecursively()
        }
    }

    private fun awaitRealIoCompletion(shareController: TripShareController) {
        val deadlineNs = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < deadlineNs) {
            ShadowLooper.idleMainLooper()
            composeRule.waitForIdle()
            val s = shareController.state.value
            if (s.readyToShare != null || (s.progress != null && !s.progress.isRunning)) break
            Thread.sleep(25L)
        }
        ShadowLooper.idleMainLooper()
    }

    private fun createVideoReviewState(store: TripStore): TripReviewController.State {
        val manifest = TripManifest(
            id = "trip-share-log",
            vehicle = "ronin_u368",
            catalogId = "ronin_u368",
            catalogRevision = 1,
            createdWallMs = 1_700_000_000L,
            state = CaptureState.READY,
            audioRequested = false,
            mode = TripCaptureMode.RECORD_VIDEO,
            video = VideoInfo(1920, 1080, 0, 600_000_000L, hasAudio = false, firstVideoSampleUs = 0L),
        )
        val files = store.create(manifest)
        return TripReviewController.State(
            loading = false,
            files = files,
            manifest = manifest,
            positionUs = 120_000_000L,
            durationUs = 600_000_000L,
        )
    }

    private fun sampleShareAnalytics(): TripAnalytics {
        val elev = FusedElevationProfile(
            source = AltitudeSource.FUSED_BARO_GPS,
            samples = listOf(AltitudeSample(0L, 2240.0), AltitudeSample(600_000_000L, 2660.0)),
            minAltitudeM = 2240.0,
            maxAltitudeM = 2660.0,
            startAltitudeM = 2240.0,
            endAltitudeM = 2660.0,
            gainM = 420.0,
            lossM = 95.0,
        )
        return TripAnalytics(
            windowStartUs = 0L,
            windowEndUs = 600_000_000L,
            totalDurationUs = 600_000_000L,
            movingDurationUs = 540_000_000L,
            distanceKm = 18.4,
            gpsDistanceKm = 18.4,
            odometerDeltaKm = 18.4,
            topSpeedKmh = 96.5,
            avgSpeedKmh = 58.2,
            movingAvgSpeedKmh = 61.3,
            topGpsSpeedKmh = 96.5,
            topClusterSpeedKmh = 101.0,
            elevation = elev,
            maxRpm = 7650,
            avgRpm = 5100,
            maxThrottlePct = 88.0,
            maxEngineTempC = 92,
            chartPoints = listOf(
                SummaryInstantSample(0L, 45.0, 47.0, 2240.0, 4500, 35.0),
                SummaryInstantSample(600_000_000L, 96.5, 101.0, 2660.0, 7650, 88.0),
            ),
        )
    }
}
