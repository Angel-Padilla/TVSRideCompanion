package dev.tvsopen.ui.trip

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.RoninU368Signals
import dev.tvsopen.trip.BarDirection
import dev.tvsopen.trip.CaptureState
import dev.tvsopen.trip.HudBooleanIcons
import dev.tvsopen.trip.HudDesignPackSummary
import dev.tvsopen.trip.HudLayout
import dev.tvsopen.trip.HudPreset
import dev.tvsopen.trip.HudPresets
import dev.tvsopen.trip.MiniMapCameraMode
import dev.tvsopen.trip.MiniMapStyle
import dev.tvsopen.trip.MiniMapTrailColor
import dev.tvsopen.trip.MiniMapZoom
import dev.tvsopen.trip.PhoneGpsSignals
import dev.tvsopen.trip.ThresholdComparator
import dev.tvsopen.trip.ThresholdMode
import dev.tvsopen.trip.TripManifest
import dev.tvsopen.trip.TripReviewController
import dev.tvsopen.trip.VideoInfo
import dev.tvsopen.trip.VideoViewport
import dev.tvsopen.ui.screenshot.DEVICE_QUALIFIERS
import dev.tvsopen.ui.screenshot.RegisterComposeHostActivity
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import dev.tvsopen.ui.theme.TVSRideTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val SIMULATE_SELECT_SPEED_TAG = "simulate_select_speed"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [SCREENSHOT_SDK], qualifiers = DEVICE_QUALIFIERS)
class TripReviewDrawerTest {

    private val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RegisterComposeHostActivity()).around(composeRule)

    @Test
    fun selectingElementSlidesOpenOptionsDrawerAndOutsideTapClosesIt() {
        var latestLayout: HudLayout? = null
        composeRule.setContent {
            TVSRideTheme {
                ReviewOverlayHarness { latestLayout = it }
            }
        }

        // Initially no element selected -> element options drawer is hidden.
        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(REVIEW_ELEMENT_SCRIM_TAG).assertDoesNotExist()

        // Selecting an element on the preview slides open its Element Options drawer.
        composeRule.onNodeWithTag(SIMULATE_SELECT_SPEED_TAG).performClick()

        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("Bar").assertIsDisplayed()

        // Switching to Bar presentation inside the drawer updates widget state and exposes 4-way Bar directions.
        composeRule.onNodeWithText("Bar").performClick()
        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("Segments").assertIsDisplayed()
        composeRule.onNodeWithTag("bar_direction_btt").performScrollTo().performClick()
        val barWidget = latestLayout?.orderedWidgets()?.first()
        assertEquals(Presentation.BAR, barWidget?.presentation)
        assertEquals(BarDirection.BOTTOM_TO_TOP, barWidget?.barDirection)

        // Clicking outside on the left edge of the scrim dismisses the drawer.
        composeRule.onNodeWithTag(REVIEW_ELEMENT_SCRIM_TAG).performTouchInput {
            click(Offset(x = 12f, y = centerY))
        }

        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertDoesNotExist()
        // While selected with drawer closed, the floating "<Element> · Options" pill lets the rider re-open it.
        composeRule.onNodeWithTag(REVIEW_EDIT_PILL_TAG).assertIsDisplayed()
    }

    @Test
    fun swipingRightDismissesBothElementDrawerAndReviewToolsDrawer() {
        var latestLayout: HudLayout? = null
        composeRule.setContent {
            TVSRideTheme {
                ReviewOverlayHarness { latestLayout = it }
            }
        }

        // Select element -> swipe drawer right to dismiss.
        composeRule.onNodeWithTag(SIMULATE_SELECT_SPEED_TAG).performClick()
        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertIsDisplayed()

        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).performTouchInput {
            swipeRight()
        }
        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertDoesNotExist()

        // Re-open via floating Edit pill, close via header Close button, then open Review & export drawer.
        composeRule.onNodeWithTag(REVIEW_EDIT_PILL_TAG).performClick()
        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Close drawer").performClick()
        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertDoesNotExist()

        composeRule.onNodeWithTag(REVIEW_TOOLS_BUTTON_TAG).performClick()
        composeRule.onNodeWithTag(REVIEW_TOOLS_DRAWER_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("Lost-frame corner mark").assertIsDisplayed()
        composeRule.onNodeWithText("Export with HUD").assertIsDisplayed()
        composeRule.onNodeWithText("Export CSV").assertIsDisplayed()
        composeRule.onNodeWithText("Export JSON").assertIsDisplayed()
        composeRule.onNodeWithText("Presets").assertIsDisplayed()

        // Global lost-frame corner mark switch toggles layout.showLostFrameWarning for all elements.
        composeRule.onNodeWithTag(REVIEW_LOST_FRAME_SWITCH_TAG).performClick()
        assertFalse(latestLayout?.showLostFrameWarning ?: true)
        composeRule.onNodeWithTag(REVIEW_LOST_FRAME_SWITCH_TAG).performClick()
        assertTrue(latestLayout?.showLostFrameWarning ?: false)

        // Swipe Review & export drawer right to dismiss.
        composeRule.onNodeWithTag(REVIEW_TOOLS_DRAWER_TAG).performTouchInput {
            swipeRight()
        }
        composeRule.onNodeWithTag(REVIEW_TOOLS_DRAWER_TAG).assertDoesNotExist()
    }

    @Test
    fun addElementPickerFiltersByValueBooleanAndMotorLightsLogsWithoutGattHexChips() {
        val catalog = RoninU368Signals.catalog
        composeRule.setContent {
            TVSRideTheme {
                AddElementPickerContent(
                    catalog = catalog,
                    timeline = null,
                    onPick = {},
                )
            }
        }

        // Raw GATT hex package chips (5A 10, 5A 11, ...) are absent; semantic chips are displayed.
        composeRule.onNodeWithText("5A 10").assertDoesNotExist()
        composeRule.onNodeWithText("5A 11").assertDoesNotExist()
        composeRule.onNodeWithText("GPS speed").assertIsDisplayed()
        composeRule.onNodeWithText("Speed").assertIsDisplayed()

        // Combine Boolean + Lights -> turn/beam telltales shown, numeric lights & motor booleans excluded.
        composeRule.onNodeWithTag("picker_kind_boolean").performClick()
        composeRule.onNodeWithTag("picker_cat_lights").performClick()
        composeRule.onNodeWithText("Left turn telltale").assertIsDisplayed()
        composeRule.onNodeWithText("High beam telltale").assertIsDisplayed()
        composeRule.onNodeWithText("Backlight illumination").assertDoesNotExist()
        composeRule.onNodeWithText("Kill switch").assertDoesNotExist()

        // Switch to Logs (still Boolean) -> diagnostic flags shown.
        composeRule.onNodeWithTag("picker_cat_logs").performClick()
        composeRule.onNodeWithText("CAN communication error").assertIsDisplayed()
        composeRule.onNodeWithText("Left turn telltale").assertDoesNotExist()

        // Reset via All -> select GPS -> search "minimap" narrows directly to GPS mini-map.
        composeRule.onNodeWithTag("picker_kind_all").performClick()
        composeRule.onNodeWithTag("picker_cat_gps").performClick()
        composeRule.onNodeWithText("GPS speed").assertIsDisplayed()
        composeRule.onNodeWithText("GPS mini-map").assertIsDisplayed()
        composeRule.onNodeWithText("Speed").assertDoesNotExist()

        composeRule.onNodeWithTag(ADD_ELEMENT_SEARCH_TAG).performTextInput("minimap")
        composeRule.onNodeWithText("GPS mini-map").assertIsDisplayed()
        composeRule.onNodeWithText("GPS speed").assertDoesNotExist()
    }

    @Test
    fun addElementSideDrawerRemainsAccessibleAndPickableInShortLandscapeViewport() {
        var latestLayout: HudLayout? = null
        composeRule.setContent {
            TVSRideTheme {
                // Simulate holding the phone horizontally in a short 800x320 dp landscape viewport.
                Box(Modifier.size(width = 800.dp, height = 320.dp)) {
                    ReviewOverlayHarness { latestLayout = it }
                }
            }
        }

        composeRule.onNodeWithTag(REVIEW_ADD_BUTTON_TAG).performClick()
        composeRule.onNodeWithTag(REVIEW_ADD_DRAWER_TAG).assertIsDisplayed()

        // Single-row compact filter strip and signal list remain accessible inside 320 dp height.
        composeRule.onNodeWithTag("picker_kind_boolean").performScrollTo().performClick()
        composeRule.onNodeWithTag("picker_cat_lights").performScrollTo().performClick()
        composeRule.onNodeWithText("MIL").assertIsDisplayed()
        composeRule.onNodeWithTag(ADD_ELEMENT_LIST_TAG).performScrollToNode(hasText("High beam telltale"))
        composeRule.onNodeWithText("High beam telltale").assertIsDisplayed().performClick()

        // Picking an element closes the Add drawer, adds the widget, and opens its Element Options drawer.
        composeRule.onNodeWithTag(REVIEW_ADD_DRAWER_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertIsDisplayed()
        assertTrue(latestLayout?.widgets?.any { it.signalId == "u368.11.high_beam" } == true)
    }

    @Test
    fun tappingVideoHidesAndRestoresScreenChromeWhileTappingHudElementOpensOptions() {
        composeRule.setContent {
            TVSRideTheme {
                ReviewOverlayHarness(includeStage = true) {}
            }
        }

        // Screen chrome starts visible (scrubber progress bar, add button, added elements button, settings button).
        composeRule.onNodeWithTag(REVIEW_SCRUBBER_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(REVIEW_ADD_BUTTON_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(REVIEW_TOOLS_BUTTON_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(REVIEW_ELEMENTS_BUTTON_TAG).assertIsDisplayed()

        // Tapping empty video area (top-left of viewport, away from starter HUD elements) hides screen chrome.
        composeRule.onNodeWithTag(REVIEW_STAGE_TAG).performTouchInput {
            click(Offset(x = width * 0.25f, y = height * 0.45f))
        }
        composeRule.onNodeWithTag(REVIEW_SCRUBBER_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(REVIEW_ADD_BUTTON_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(REVIEW_TOOLS_BUTTON_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(REVIEW_ELEMENTS_BUTTON_TAG).assertDoesNotExist()

        // Tapping empty video again restores all screen chrome.
        composeRule.onNodeWithTag(REVIEW_STAGE_TAG).performTouchInput {
            click(Offset(x = width * 0.25f, y = height * 0.45f))
        }
        composeRule.onNodeWithTag(REVIEW_SCRUBBER_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(REVIEW_ADD_BUTTON_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(REVIEW_TOOLS_BUTTON_TAG).assertIsDisplayed()

        // Tapping directly on a HUD element (portrait starter Speed at centerX=0.30, centerY=0.86 of fitted 16:9 box)
        // does NOT hide screen chrome — it selects the element and opens its options drawer.
        composeRule.onNodeWithTag(REVIEW_STAGE_TAG).performTouchInput {
            val vp = VideoViewport.fit(width.toFloat(), height.toFloat(), 1920, 1080)
            click(Offset(x = vp.toPixelX(0.18f), y = vp.toPixelY(0.82f)))
        }
        composeRule.onNodeWithTag(REVIEW_SCRUBBER_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertIsDisplayed()
    }

    @Test
    fun addedElementsSubmenuFindsHiddenEphemeralElementAndExposesAppearanceAndInvertControls() {
        var latestLayout: HudLayout? = null
        val catalog = RoninU368Signals.catalog
        val leftTurn = requireNotNull(catalog.signal("u368.11.left_turn"))
        val initialLayout = HudLayout()
            .applyPreset(HudPresets.starter(catalog, isPortrait = false))
            .addWidget(leftTurn, isPortrait = false, presentation = Presentation.EPHEMERAL, id = "eph-turn")
            .updateWidget("eph-turn") { it.copy(backgroundOpacity = 0f) }

        composeRule.setContent {
            TVSRideTheme {
                ReviewOverlayHarness(initialLayout = initialLayout) { latestLayout = it }
            }
        }

        // Open Added elements submenu -> lists the vanished-background ephemeral element so it can be spotted again.
        composeRule.onNodeWithTag(REVIEW_ELEMENTS_BUTTON_TAG).performClick()
        composeRule.onNodeWithTag(REVIEW_ELEMENTS_DRAWER_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("Left turn telltale").assertIsDisplayed()
        composeRule.onNodeWithText("Ephemeral · No BG · Layer 4").assertIsDisplayed()

        // Tapping the listed ephemeral element selects it and slides open its Element Options drawer.
        composeRule.onNodeWithTag("added_element_row_eph-turn").performClick()
        composeRule.onNodeWithTag(REVIEW_ELEMENTS_DRAWER_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertIsDisplayed()

        // Invert ON / OFF toggle flips invertBoolean; switching to Icon exposes independent ON and OFF opacity sliders.
        composeRule.onNodeWithTag(ELEMENT_INVERT_BOOLEAN_TAG).performClick()
        assertTrue(latestLayout?.widget("eph-turn")?.invertBoolean == true)

        composeRule.onNodeWithText("Icon").performClick()
        composeRule.onNodeWithTag(ICON_ON_OPACITY_SLIDER_TAG).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(ICON_OFF_OPACITY_SLIDER_TAG).performScrollTo().assertIsDisplayed()

        // Selecting a numeric element exposes Text and Value color swatches and opacity sliders.
        composeRule.onNodeWithContentDescription("Close drawer").performClick()
        composeRule.onNodeWithTag(SIMULATE_SELECT_SPEED_TAG).performClick()
        composeRule.onNodeWithTag(TEXT_OPACITY_SLIDER_TAG).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(VALUE_OPACITY_SLIDER_TAG).performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("Amber")[0].performScrollTo().performClick()
        composeRule.onAllNodesWithText("Cyan")[1].performScrollTo().performClick()
        val updatedSpeed = latestLayout?.orderedWidgets()?.first()
        assertEquals(HudBooleanIcons.COLOR_ON_AMBER, updatedSpeed?.textColorArgb)
        assertEquals(HudBooleanIcons.COLOR_ON_CYAN, updatedSpeed?.valueColorArgb)
    }

    @Test
    fun indicatorControlsConfigureTernaryNeutralAndBinaryComparatorWithCustomColorAndShiftChevrons() {
        var latestLayout: HudLayout? = null
        val catalog = RoninU368Signals.catalog
        val shiftSignal = requireNotNull(catalog.signal("u368.11.shift_indication"))
        val initialLayout = HudLayout()
            .applyPreset(HudPresets.starter(catalog, isPortrait = false))
            .addWidget(shiftSignal, isPortrait = false, id = "shift-w")

        composeRule.setContent {
            TVSRideTheme {
                ReviewOverlayHarness(initialLayout = initialLayout) { latestLayout = it }
            }
        }

        // Open Added elements -> Shift indication defaults to Indicator (Ternary · 0) with Auto (Chevrons).
        composeRule.onNodeWithTag(REVIEW_ELEMENTS_BUTTON_TAG).performClick()
        composeRule.onNodeWithText("Indicator (Ternary · 0) · Layer 4").assertIsDisplayed()
        composeRule.onNodeWithTag("added_element_row_shift-w").performClick()

        composeRule.onNodeWithText("Auto (Chevrons)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(THRESHOLD_VALUE_INPUT_TAG).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(THRESHOLD_VALUE_INPUT_TAG).performTextInput("1")
        assertEquals(1.0, latestLayout?.widget("shift-w")?.thresholdValue ?: -1.0, 1e-6)

        // Switch Speed (numeric value) to Indicator -> Binary >= 60 with Violet light color and Hide when OFF.
        composeRule.onNodeWithContentDescription("Close drawer").performClick()
        composeRule.onNodeWithTag(SIMULATE_SELECT_SPEED_TAG).performClick()
        composeRule.onNodeWithText("Indicator").performClick()
        composeRule.onNodeWithText("Auto (Light)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Binary").performScrollTo().performClick()
        composeRule.onNodeWithText(">=").performScrollTo().performClick()
        composeRule.onNodeWithTag(THRESHOLD_VALUE_INPUT_TAG).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(THRESHOLD_VALUE_INPUT_TAG).performTextInput("60")
        composeRule.onNodeWithText("Violet").performScrollTo().performClick()
        composeRule.onNodeWithText("Hide when OFF").performScrollTo().performClick()

        val speedInd = requireNotNull(latestLayout?.orderedWidgets()?.first())
        assertEquals(Presentation.THRESHOLD, speedInd.presentation)
        assertEquals(ThresholdMode.BINARY, speedInd.thresholdMode)
        assertEquals(ThresholdComparator.GREATER_OR_EQUAL, speedInd.thresholdComparator)
        assertEquals(60.0, speedInd.thresholdValue, 1e-6)
        assertEquals(HudBooleanIcons.COLOR_ON_VIOLET, speedInd.onColorArgb)
        assertEquals(0f, speedInd.iconOffOpacity, 1e-6f)
    }

    @Test
    fun miniMapControlsConfigureStyleTilesCameraZoomTrailAndUpcomingPath() {
        var latestLayout: HudLayout? = null
        val catalog = RoninU368Signals.catalog
        val initialLayout = HudLayout()
            .applyPreset(HudPresets.starter(catalog, isPortrait = false))
            .addWidget(PhoneGpsSignals.gpsMiniMap, isPortrait = false, id = "map-w")

        composeRule.setContent {
            TVSRideTheme {
                ReviewOverlayHarness(initialLayout = initialLayout) { latestLayout = it }
            }
        }

        composeRule.onNodeWithTag(REVIEW_ELEMENTS_BUTTON_TAG).performClick()
        composeRule.onNodeWithText("Mini-map (Vector track · Follow (Heading-Up)) · Layer 4").assertIsDisplayed()
        composeRule.onNodeWithTag("added_element_row_map-w").performClick()

        composeRule.onNodeWithText("Street map").performScrollTo().performClick()
        composeRule.onNodeWithText("Light OSM").performScrollTo().performClick()
        composeRule.onNodeWithText("Close").performScrollTo().performClick()
        composeRule.onNodeWithText("Full track").performScrollTo().performClick()
        composeRule.onNodeWithTag(MINIMAP_HIDE_AHEAD_TAG).performScrollTo().performClick()
        composeRule.onNodeWithText("Solid color").performScrollTo().performClick()
        composeRule.onNodeWithText("Cyan").performScrollTo().performClick()

        val hiddenAheadMap = requireNotNull(latestLayout?.widget("map-w"))
        assertEquals(Presentation.MINIMAP, hiddenAheadMap.presentation)
        assertEquals(MiniMapStyle.STREET_TILES, hiddenAheadMap.miniMapStyle)
        assertFalse(hiddenAheadMap.miniMapDarkTiles)
        assertEquals(MiniMapZoom.CLOSE, hiddenAheadMap.miniMapZoom)
        assertEquals(MiniMapCameraMode.FULL_TRACK, hiddenAheadMap.miniMapCamera)
        assertEquals(MiniMapTrailColor.SOLID, hiddenAheadMap.miniMapTrailColor)
        assertEquals(HudBooleanIcons.COLOR_ON_CYAN, hiddenAheadMap.onColorArgb)
        assertFalse(hiddenAheadMap.miniMapShowAhead)
        assertEquals(
            "Mini-map (Street map · Full track) · Ahead hidden · Layer 4",
            summarizeWidgetMeta(hiddenAheadMap),
        )

        // Tapping Show ahead re-enables the smoothed path ahead.
        composeRule.onNodeWithTag(MINIMAP_SHOW_AHEAD_TAG).performScrollTo().performClick()
        assertTrue(requireNotNull(latestLayout?.widget("map-w")).miniMapShowAhead)

        // Switching to Vector track + Inclined (Behind) auto-enables Follow (Heading-Up), range window, and circle toggle.
        composeRule.onNodeWithText("Vector track").performScrollTo().performClick()
        composeRule.onNodeWithTag(MINIMAP_PERSPECTIVE_INCLINED_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(MINIMAP_HIDE_RINGS_TAG).performScrollTo().performClick()

        val inclinedMap = requireNotNull(latestLayout?.widget("map-w"))
        assertEquals(MiniMapCameraMode.FOLLOW_HEADING_UP, inclinedMap.miniMapCamera)
        assertEquals(dev.tvsopen.trip.MiniMapPerspective.INCLINED_BEHIND, inclinedMap.miniMapPerspective)
        assertTrue(inclinedMap.miniMapWindowEnabled)
        assertFalse(inclinedMap.miniMapShowRings)
        assertTrue(summarizeWidgetMeta(inclinedMap).contains("3D 58°"))
        assertTrue(summarizeWidgetMeta(inclinedMap).contains("No circles"))
    }

    @Test
    fun designPacksDrawerPlacesBundledLayout() {
        var latestLayout: HudLayout? = null
        val starter = HudPresets.starter(RoninU368Signals.catalog, isPortrait = false)
        val packLayout = starter.copy(
            id = "pack:rally-cyber:0",
            name = "Rally: Cyber: Landscape",
            widgets = starter.widgets.take(1),
            designPackId = "rally-cyber",
        )
        composeRule.setContent {
            TVSRideTheme {
                ReviewOverlayHarness(
                    designPacks = listOf(HudDesignPackSummary("rally-cyber", "Rally: Cyber")),
                    presets = listOf(starter, packLayout),
                ) { latestLayout = it }
            }
        }

        composeRule.onNodeWithTag(REVIEW_TOOLS_BUTTON_TAG).performClick()
        composeRule.onNodeWithTag(REVIEW_PACKS_BUTTON_TAG).performScrollTo().performClick()
        composeRule.onNodeWithText("Landscape").performScrollTo().performClick()

        assertEquals("pack:rally-cyber:0", latestLayout?.presetId)
        assertEquals("rally-cyber", latestLayout?.designPackId)
        assertEquals(1, latestLayout?.widgets?.size)
    }

    @Test
    fun designPacksDrawerAppliesLayoutPackExportsSampleAndAllowsPerElementPackOverride() {
        var latestLayout: HudLayout? = null
        var sampleExportClicks = 0
        val packs = listOf(
            HudDesignPackSummary("rally-cyber", "Rally Cyber", author = "Angel", version = "1.0"),
            HudDesignPackSummary("amber-retro", "Amber Retro", author = "Angel", version = "1.2"),
        )
        composeRule.setContent {
            TVSRideTheme {
                ReviewOverlayHarness(
                    designPacks = packs,
                    onExportSamplePack = { sampleExportClicks++ },
                ) { latestLayout = it }
            }
        }

        // Open Review & export -> open Design packs drawer -> export sample & select Rally Cyber for layout.
        composeRule.onNodeWithTag(REVIEW_TOOLS_BUTTON_TAG).performClick()
        composeRule.onNodeWithTag(REVIEW_PACKS_BUTTON_TAG).performScrollTo().performClick()
        composeRule.onNodeWithTag(REVIEW_PACKS_DRAWER_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(EXPORT_SAMPLE_PACK_BUTTON_TAG).performClick()
        assertEquals(1, sampleExportClicks)

        composeRule.onNodeWithTag("design_pack_row_rally-cyber").performClick()
        assertEquals("rally-cyber", latestLayout?.designPackId)

        // Close Design packs drawer, select Speed element -> override just Speed to Amber Retro or Default.
        composeRule.onNodeWithContentDescription("Close drawer").performClick()
        composeRule.onNodeWithTag(SIMULATE_SELECT_SPEED_TAG).performClick()
        composeRule.onNodeWithText("Layout (Rally Cyber)").assertIsDisplayed()
        composeRule.onNodeWithTag("element_pack_amber-retro").performClick()
        assertEquals("amber-retro", latestLayout?.orderedWidgets()?.first()?.designPackId)

        composeRule.onNodeWithTag("element_pack_default").performClick()
        assertEquals("default", latestLayout?.orderedWidgets()?.first()?.designPackId)
    }
}

@Composable
private fun ReviewOverlayHarness(
    initialLayout: HudLayout? = null,
    includeStage: Boolean = false,
    designPacks: List<HudDesignPackSummary> = emptyList(),
    presets: List<HudPreset> = emptyList(),
    onExportSamplePack: () -> Unit = {},
    onLayoutChanged: (HudLayout) -> Unit,
) {
    val catalog = remember { RoninU368Signals.catalog }
    val manifest = remember {
        TripManifest(
            id = "trip-review-test",
            vehicle = "ronin_u368",
            catalogId = catalog.id,
            catalogRevision = catalog.revision,
            createdWallMs = 1_000L,
            state = CaptureState.READY,
            audioRequested = false,
            video = VideoInfo(1920, 1080, 0, 60_000_000L, hasAudio = false, firstVideoSampleUs = 0L),
        )
    }
    var layout by remember {
        mutableStateOf(
            initialLayout ?: HudLayout().applyPreset(HudPresets.starter(catalog, isPortrait = false)),
        )
    }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var chromeVisible by remember { mutableStateOf(true) }
    var activeDrawer by remember { mutableStateOf(ReviewDrawer.NONE) }
    var stageSize by remember { mutableStateOf(IntSize.Zero) }

    val speedId = layout.orderedWidgets().first().id
    val reviewState = TripReviewController.State(
        loading = false,
        manifest = manifest,
        catalog = catalog,
        journal = dev.tvsopen.trip.Journal(
            header = dev.tvsopen.trip.JournalHeader("ronin_u368", catalog.id, catalog.revision, 0L, 0L),
            records = emptyList(),
            complete = true,
            skippedLines = 0,
        ),
        layout = layout,
        designPacks = designPacks,
        presets = presets,
        selectedWidgetId = selectedId,
        durationUs = 60_000_000L,
    )

    Box(Modifier.fillMaxSize()) {
        if (includeStage) {
            val vp = remember(stageSize) {
                VideoViewport.fit(stageSize.width.toFloat(), stageSize.height.toFloat(), 1920, 1080)
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .testTag(REVIEW_STAGE_TAG)
                    .onSizeChanged { stageSize = it }
                    .hudStageGestures(
                        viewport = vp,
                        widgets = layout.widgets,
                        selectedWidget = selectedId?.let(layout::widget),
                        handleHitRadiusPx = 48f,
                        onTapSelect = { hitId ->
                            if (hitId != null) {
                                selectedId = hitId
                                chromeVisible = true
                                activeDrawer = ReviewDrawer.ELEMENT_OPTIONS
                            } else {
                                val next = !chromeVisible
                                chromeVisible = next
                                if (!next) selectedId = null
                            }
                        },
                        onDragSelect = { selectedId = it },
                        onUpdateWidget = { id, transform ->
                            layout = layout.updateWidget(id, transform)
                            onLayoutChanged(layout)
                        },
                    ),
            )
        } else {
            Button(
                onClick = {
                    selectedId = speedId
                    chromeVisible = true
                    activeDrawer = ReviewDrawer.ELEMENT_OPTIONS
                },
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .testTag(SIMULATE_SELECT_SPEED_TAG),
            ) {
                Text("Select Speed")
            }
        }
        ReviewInteractiveChrome(
            state = reviewState,
            chromeVisible = chromeVisible,
            activeDrawer = activeDrawer,
            onBack = {},
            onTogglePlay = {},
            onSeekUs = {},
            onActiveDrawerChange = { drawer ->
                if (drawer != ReviewDrawer.NONE) chromeVisible = true
                activeDrawer = drawer
            },
            elementCallbacksFor = { widgetId ->
                WidgetEditCallbacks(
                    onUpdate = { transform ->
                        layout = layout.updateWidget(widgetId, transform)
                        onLayoutChanged(layout)
                    },
                    onBringForward = { layout = layout.bringForward(widgetId) },
                    onSendBackward = { layout = layout.sendBackward(widgetId) },
                    onDuplicate = { layout = layout.duplicateWidget(widgetId) },
                    onRemove = {
                        layout = layout.removeWidget(widgetId)
                        selectedId = null
                        activeDrawer = ReviewDrawer.NONE
                    },
                )
            },
            toolActions = ReviewToolActions(
                onOpenPicker = {
                    chromeVisible = true
                    activeDrawer = ReviewDrawer.ADD_ELEMENT
                },
                onPickElement = { signal ->
                    val beforeIds = layout.widgets.map { it.id }.toSet()
                    layout = layout.addWidget(signal, isPortrait = false)
                    selectedId = layout.widgets.firstOrNull { it.id !in beforeIds }?.id
                    onLayoutChanged(layout)
                    chromeVisible = true
                    activeDrawer = ReviewDrawer.ELEMENT_OPTIONS
                },
                onOpenElementsList = {
                    chromeVisible = true
                    activeDrawer = ReviewDrawer.ADDED_ELEMENTS
                },
                onSelectListedElement = { widgetId ->
                    selectedId = widgetId
                    chromeVisible = true
                    activeDrawer = ReviewDrawer.ELEMENT_OPTIONS
                },
                onRemoveListedElement = { widgetId ->
                    layout = layout.removeWidget(widgetId)
                    if (selectedId == widgetId) selectedId = null
                    onLayoutChanged(layout)
                },
                onOpenPresets = {},
                onOpenSync = {},
                onToggleLostFrameWarning = { enabled ->
                    layout = layout.withShowLostFrameWarning(enabled)
                    onLayoutChanged(layout)
                },
                onStartExport = {},
                onExportDataframes = {},
                onCancelExport = {},
                onRetryExport = {},
                designPackActions = DesignPackActions(
                    onOpenPacksDrawer = {
                        chromeVisible = true
                        activeDrawer = ReviewDrawer.DESIGN_PACKS
                    },
                    onSelectLayoutPack = { packId ->
                        layout = layout.withDesignPack(packId)
                        onLayoutChanged(layout)
                    },
                    onExportSamplePack = onExportSamplePack,
                    onApplyLayout = { preset ->
                        layout = layout.applyPreset(preset)
                        onLayoutChanged(layout)
                    },
                ),
            ),
        )
    }
}
