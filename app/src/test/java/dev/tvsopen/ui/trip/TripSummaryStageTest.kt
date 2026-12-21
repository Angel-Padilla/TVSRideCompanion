package dev.tvsopen.ui.trip

import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.tvsopen.trip.AltitudeSample
import dev.tvsopen.trip.AltitudeSource
import dev.tvsopen.trip.CaptureState
import dev.tvsopen.trip.FusedElevationProfile
import dev.tvsopen.trip.MapHighlightKind
import dev.tvsopen.trip.MiniMapCameraMode
import dev.tvsopen.trip.MiniMapPerspective
import dev.tvsopen.trip.SummaryInstantSample
import dev.tvsopen.trip.SummaryStageBackground
import dev.tvsopen.trip.SummaryStatMetric
import dev.tvsopen.trip.TripAnalytics
import dev.tvsopen.trip.TripCaptureMode
import dev.tvsopen.trip.TripManifest
import dev.tvsopen.trip.TripReviewController
import dev.tvsopen.trip.TripSummaryConfig
import dev.tvsopen.trip.TripSummaryController
import dev.tvsopen.ui.screenshot.DEVICE_QUALIFIERS
import dev.tvsopen.ui.screenshot.RegisterComposeHostActivity
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import dev.tvsopen.ui.theme.TVSRideTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK], qualifiers = DEVICE_QUALIFIERS)
class TripSummaryStageTest {

    private val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RegisterComposeHostActivity()).around(composeRule)

    @Test
    fun summaryStageDisplaysMetricsTimelineAndSwapsBetweenMediaAndGpsBackground() {
        var bgMode by mutableStateOf(SummaryStageBackground.MEDIA)
        val analytics = sampleAnalytics()
        val reviewState = TripReviewController.State(
            loading = false,
            manifest = TripManifest(
                id = "trip-log-1",
                vehicle = "ronin_u368",
                catalogId = "ronin_u368",
                catalogRevision = 1,
                createdWallMs = 1_700_000_000L,
                state = CaptureState.READY,
                audioRequested = false,
                mode = TripCaptureMode.LOG_ONLY,
                durationUs = 600_000_000L,
            ),
            positionUs = 120_000_000L,
            durationUs = 600_000_000L,
        )

        composeRule.setContent {
            TVSRideTheme {
                TripSummaryStage(
                    reviewState = reviewState,
                    summaryState = TripSummaryController.State(
                        config = TripSummaryConfig(stageBackground = bgMode, showInsetElement = true),
                        fullAnalytics = analytics,
                        totalDurationUs = 600_000_000L,
                    ),
                    chromeVisible = true,
                    onToggleChrome = {},
                    onTogglePlay = {},
                    onSeekUs = {},
                    onSwapBackground = {
                        bgMode = if (bgMode == SummaryStageBackground.MEDIA) {
                            SummaryStageBackground.GPS_TRACK
                        } else {
                            SummaryStageBackground.MEDIA
                        }
                    },
                    onMoveInset = { _, _ -> },
                    onOpenSummaryTools = {},
                )
            }
        }

        composeRule.onNodeWithText("LOGGED TRIP").assertIsDisplayed()
        composeRule.onNodeWithText("18.40 km").assertIsDisplayed()
        composeRule.onNodeWithText("96.5 km/h").assertIsDisplayed()
        composeRule.onNodeWithText("+420 m / -95 m").assertIsDisplayed()
        composeRule.onNodeWithTag(SUMMARY_TIMELINE_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(SUMMARY_INSET_CARD_TAG).assertIsDisplayed()

        assertEquals(SummaryStageBackground.MEDIA, bgMode)
        composeRule.onNodeWithTag(SUMMARY_SWAP_BG_BUTTON_TAG).performClick()
        assertEquals(SummaryStageBackground.GPS_TRACK, bgMode)
    }

    @Test
    fun tappingOutsideButtonsHidesControlsAndTappingAgainBringsThemBack() {
        var chromeVisible by mutableStateOf(true)
        val reviewState = sampleReviewState()

        composeRule.setContent {
            TVSRideTheme {
                TripSummaryStage(
                    reviewState = reviewState,
                    summaryState = TripSummaryController.State(
                        config = TripSummaryConfig(showInsetElement = true),
                        fullAnalytics = sampleAnalytics(),
                        totalDurationUs = 600_000_000L,
                    ),
                    chromeVisible = chromeVisible,
                    onToggleChrome = { chromeVisible = !chromeVisible },
                    onTogglePlay = {},
                    onSeekUs = {},
                    onSwapBackground = {},
                    onMoveInset = { _, _ -> },
                    onOpenSummaryTools = {},
                )
            }
        }

        composeRule.onNodeWithTag(SUMMARY_TIMELINE_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(SUMMARY_SWAP_BG_BUTTON_TAG).assertIsDisplayed()

        // First tap outside buttons (even directly on a stat tile) hides the controls
        composeRule.onNodeWithText("18.40 km").performClick()
        composeRule.onNodeWithTag(SUMMARY_TIMELINE_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(SUMMARY_SWAP_BG_BUTTON_TAG).assertDoesNotExist()

        // Second tap brings the controls back reliably
        composeRule.onNodeWithText("18.40 km").performClick()
        composeRule.onNodeWithTag(SUMMARY_TIMELINE_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(SUMMARY_SWAP_BG_BUTTON_TAG).assertIsDisplayed()

        // Tapping the floating inset card also toggles chrome cleanly in both directions
        composeRule.onNodeWithTag(SUMMARY_INSET_CARD_TAG).performClick()
        composeRule.onNodeWithTag(SUMMARY_TIMELINE_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(SUMMARY_INSET_CARD_TAG).performClick()
        composeRule.onNodeWithTag(SUMMARY_TIMELINE_TAG).assertIsDisplayed()
    }

    private fun sampleReviewState(): TripReviewController.State = TripReviewController.State(
        loading = false,
        manifest = TripManifest(
            id = "trip-log-toggle",
            vehicle = "ronin_u368",
            catalogId = "ronin_u368",
            catalogRevision = 1,
            createdWallMs = 1_700_000_000L,
            state = CaptureState.READY,
            audioRequested = false,
            mode = TripCaptureMode.LOG_ONLY,
            durationUs = 600_000_000L,
        ),
        positionUs = 120_000_000L,
        durationUs = 600_000_000L,
    )

    @Test
    fun captureModeChipsAndMidLogButtonsTriggerCallbacks() {
        var selectedMode by mutableStateOf(TripCaptureMode.RECORD_VIDEO)
        var snaps = 0
        var clips = 0

        composeRule.setContent {
            TVSRideTheme {
                androidx.compose.foundation.layout.Column {
                    CaptureModeSelectorRow(
                        mode = selectedMode,
                        enabled = true,
                        onSelectMode = { selectedMode = it },
                    )
                    MidLogMediaActionRow(
                        clipRecording = false,
                        cameraGranted = true,
                        onAskCamera = {},
                        onSnapPhoto = { snaps++ },
                        onToggleShortClip = { clips++ },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("${CAPTURE_MODE_CHIP_PREFIX}log_only").performClick()
        assertEquals(TripCaptureMode.LOG_ONLY, selectedMode)

        composeRule.onNodeWithTag(MID_LOG_SNAP_BUTTON_TAG).performClick()
        composeRule.onNodeWithTag(MID_LOG_CLIP_BUTTON_TAG).performClick()
        assertEquals(1, snaps)
        assertEquals(1, clips)
    }

    @Test
    fun summaryDrawerSupportsDriverFollowInclinedBehindViewAndRemovingConcentricCircles() {
        val controller = TripSummaryController(composeRule.activity, "trip-map-drawer-test")
        try {
            composeRule.setContent {
                val state by controller.state.collectAsState()
                TVSRideTheme {
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    ) {
                        TripSummaryDrawerContent(
                            reviewState = sampleReviewState(),
                            summaryState = state,
                            summaryController = controller,
                            onSeekUs = {},
                            onExportDataframes = {},
                        )
                    }
                }
            }

            // Selecting Inclined (Behind) automatically switches Summary GPS camera to Follow (Heading-Up)
            composeRule.onNodeWithTag(SUMMARY_GPS_PERSPECTIVE_INCLINED_TAG).performScrollTo().performClick()
            assertEquals(MiniMapCameraMode.FOLLOW_HEADING_UP, controller.state.value.config.gpsCameraMode)
            assertEquals(MiniMapPerspective.INCLINED_BEHIND, controller.state.value.config.gpsPerspective)
            composeRule.onNodeWithTag(SUMMARY_GPS_WINDOW_SWITCH_TAG).performScrollTo().assertIsDisplayed()

            // Rider can toggle concentric circles off at will on the Vector track summary map
            assertEquals(true, controller.state.value.config.gpsShowRings)
            composeRule.onNodeWithTag(SUMMARY_GPS_RINGS_SWITCH_TAG).performScrollTo().performClick()
            assertEquals(false, controller.state.value.config.gpsShowRings)
        } finally {
            controller.close()
        }
    }

    @Test
    fun summaryDrawerConfiguresMapHighlightsAndCustomStatElementSlots() {
        val controller = TripSummaryController(composeRule.activity, "trip-slots-highlights-test")
        try {
            composeRule.setContent {
                val state by controller.state.collectAsState()
                TVSRideTheme {
                    androidx.compose.foundation.layout.Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    ) {
                        TripSummaryDrawerContent(
                            reviewState = sampleReviewState(),
                            summaryState = state,
                            summaryController = controller,
                            onSeekUs = {},
                            onExportDataframes = {},
                        )
                    }
                }
            }

            composeRule
                .onNodeWithTag("${SUMMARY_MAP_HIGHLIGHT_PREFIX}${MapHighlightKind.TOP_SPEED.id}")
                .performScrollTo()
                .performClick()
            composeRule
                .onNodeWithTag("${SUMMARY_MAP_HIGHLIGHT_PREFIX}${MapHighlightKind.HIGHEST_POINT.id}")
                .performScrollTo()
                .performClick()
            assertEquals(
                setOf(MapHighlightKind.TOP_SPEED, MapHighlightKind.HIGHEST_POINT),
                controller.state.value.config.gpsHighlights,
            )

            composeRule.onNodeWithTag("${SUMMARY_SLOT_TAB_PREFIX}0").performScrollTo().performClick()
            composeRule
                .onNodeWithTag("${SUMMARY_SLOT_METRIC_PREFIX}${SummaryStatMetric.HIGHEST_ALTITUDE.id}")
                .performScrollTo()
                .performClick()
            composeRule.onNodeWithTag("${SUMMARY_SLOT_TAB_PREFIX}1").performScrollTo().performClick()
            composeRule
                .onNodeWithTag("${SUMMARY_SLOT_METRIC_PREFIX}${SummaryStatMetric.NONE.id}")
                .performScrollTo()
                .performClick()
            assertEquals(SummaryStatMetric.HIGHEST_ALTITUDE, controller.state.value.config.primaryMetrics[0])
            assertEquals(SummaryStatMetric.NONE, controller.state.value.config.primaryMetrics[1])
        } finally {
            controller.close()
        }
    }

    @Test
    fun summaryStageRendersCustomizedSummaryElementMetrics() {
        val customConfig = TripSummaryConfig(
            primaryMetrics = listOf(
                SummaryStatMetric.HIGHEST_ALTITUDE,
                SummaryStatMetric.LOWEST_ALTITUDE,
                SummaryStatMetric.MAX_ACCEL,
                SummaryStatMetric.NONE,
            ),
            secondaryMetrics = listOf(
                SummaryStatMetric.MAX_BRAKING,
                SummaryStatMetric.NONE,
                SummaryStatMetric.NONE,
            ),
        )
        val analytics = sampleAnalytics().copy(maxAccelMps2 = 3.4, maxBrakingMps2 = 4.8)

        composeRule.setContent {
            TVSRideTheme {
                TripSummaryStage(
                    reviewState = sampleReviewState(),
                    summaryState = TripSummaryController.State(
                        config = customConfig,
                        fullAnalytics = analytics,
                        totalDurationUs = 600_000_000L,
                    ),
                    chromeVisible = true,
                    onToggleChrome = {},
                    onTogglePlay = {},
                    onSeekUs = {},
                    onSwapBackground = {},
                    onMoveInset = { _, _ -> },
                    onOpenSummaryTools = {},
                )
            }
        }

        composeRule.onNodeWithText("Highest point").assertIsDisplayed()
        composeRule.onNodeWithText("2660 m").assertIsDisplayed()
        composeRule.onNodeWithText("Lowest point").assertIsDisplayed()
        composeRule.onNodeWithText("2240 m").assertIsDisplayed()
        composeRule.onNodeWithText("+3.4 m/s²").assertIsDisplayed()
        composeRule.onNodeWithText("-4.8 m/s²").assertIsDisplayed()
    }

    private fun sampleAnalytics(): TripAnalytics {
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
