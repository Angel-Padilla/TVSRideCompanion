package dev.tvsopen.ui.trip

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import dev.tvsopen.protocol.Presentation
import dev.tvsopen.protocol.RoninU368Signals
import dev.tvsopen.trip.CaptureState
import dev.tvsopen.trip.HudLayout
import dev.tvsopen.trip.HudPresets
import dev.tvsopen.trip.TripManifest
import dev.tvsopen.trip.TripReviewController
import dev.tvsopen.trip.VideoInfo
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

        // Switching to Bar presentation inside the drawer updates widget state without closing the drawer.
        composeRule.onNodeWithText("Bar").performClick()
        composeRule.onNodeWithTag(REVIEW_ELEMENT_DRAWER_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("Segments").assertIsDisplayed()
        assertEquals(Presentation.BAR, latestLayout?.orderedWidgets()?.first()?.presentation)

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
    fun addElementPickerSearchFiltersSignalsAndClearRestoresAll() {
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

        composeRule.onNodeWithText("Speed").assertIsDisplayed()
        composeRule.onNodeWithTag(ADD_ELEMENT_SEARCH_TAG).performTextInput("turn")

        composeRule.onNodeWithText("Left turn telltale").assertIsDisplayed()
        composeRule.onNodeWithText("Right turn telltale").assertIsDisplayed()
        composeRule.onNodeWithText("Speed").assertDoesNotExist()

        composeRule.onNodeWithContentDescription("Clear search").performClick()
        composeRule.onNodeWithText("Speed").assertIsDisplayed()
    }
}

@Composable
private fun ReviewOverlayHarness(onLayoutChanged: (HudLayout) -> Unit) {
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
        mutableStateOf(HudLayout().applyPreset(HudPresets.starter(catalog, isPortrait = false)))
    }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var elementDrawerOpen by remember { mutableStateOf(false) }
    var toolsDrawerOpen by remember { mutableStateOf(false) }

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
            selectedWidgetId = selectedId,
            durationUs = 60_000_000L,
        )

    Box(Modifier.fillMaxSize()) {
        Button(
            onClick = {
                selectedId = speedId
                elementDrawerOpen = true
                toolsDrawerOpen = false
            },
            modifier = Modifier
                .align(Alignment.CenterStart)
                .testTag(SIMULATE_SELECT_SPEED_TAG),
        ) {
            Text("Select Speed")
        }
        ReviewInteractiveChrome(
            state = reviewState,
            elementDrawerOpen = elementDrawerOpen,
            toolsDrawerOpen = toolsDrawerOpen,
            onBack = {},
            onTogglePlay = {},
            onSeekUs = {},
            onElementDrawerChange = { open ->
                elementDrawerOpen = open
                if (open) toolsDrawerOpen = false
            },
            onToolsDrawerChange = { open ->
                toolsDrawerOpen = open
                if (open) elementDrawerOpen = false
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
                        elementDrawerOpen = false
                    },
                )
            },
            toolActions = ReviewToolActions(
                onOpenPicker = {},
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
            ),
        )
    }
}
