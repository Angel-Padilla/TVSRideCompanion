package dev.tvsopen.ui.trip

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.ConnectionSnapshot
import dev.tvsopen.session.LinkDiagnosticsSnapshot
import dev.tvsopen.session.Telemetry
import dev.tvsopen.trip.SupportedVideoCapabilities
import dev.tvsopen.trip.TripCameraLens
import dev.tvsopen.trip.TripCaptureController
import dev.tvsopen.trip.TripLensCategory
import dev.tvsopen.trip.TripLensFacing
import dev.tvsopen.trip.TripVideoSettings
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
class TripCaptureDrawerTest {

    private val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RegisterComposeHostActivity()).around(composeRule)

    @Test
    fun drawerStartsClosedOpensOnSettingsClickAndDismissesOnOutsideTap() {
        composeRule.setContent {
            TVSRideTheme {
                CaptureOverlayHarness()
            }
        }

        composeRule.onNodeWithTag(CAPTURE_SETTINGS_DRAWER_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(CAPTURE_SETTINGS_SCRIM_TAG).assertDoesNotExist()
        composeRule.onNodeWithText("Capture settings").assertDoesNotExist()
        composeRule.onNodeWithText("Quality").assertDoesNotExist()

        composeRule.onNodeWithTag(CAPTURE_SETTINGS_BUTTON_TAG).performClick()

        composeRule.onNodeWithTag(CAPTURE_SETTINGS_DRAWER_TAG).assertIsDisplayed()
        composeRule.onNodeWithText("Capture settings").assertIsDisplayed()
        composeRule.onNodeWithText("Lens").assertDoesNotExist()
        composeRule.onNodeWithText("Quality").assertIsDisplayed()
        composeRule.onNodeWithText("Microphone").assertIsDisplayed()
        composeRule.onNodeWithText("Phone GPS speed").assertIsDisplayed()

        // Tapping a control inside the drawer updates settings without propagating to the scrim.
        composeRule.onNodeWithText("720p").performClick()
        composeRule.onNodeWithTag(CAPTURE_SETTINGS_DRAWER_TAG).assertIsDisplayed()

        // Tapping the scrim on the left edge (outside the right-anchored drawer) dismisses it.
        composeRule.onNodeWithTag(CAPTURE_SETTINGS_SCRIM_TAG).performTouchInput {
            click(Offset(x = 12f, y = centerY))
        }

        composeRule.onNodeWithTag(CAPTURE_SETTINGS_DRAWER_TAG).assertDoesNotExist()
        composeRule.onNodeWithText("Capture settings").assertDoesNotExist()
    }

    @Test
    fun swipingDrawerRightAndCloseButtonBothDismissDrawer() {
        composeRule.setContent {
            TVSRideTheme {
                CaptureOverlayHarness()
            }
        }

        composeRule.onNodeWithTag(CAPTURE_SETTINGS_BUTTON_TAG).performClick()
        composeRule.onNodeWithTag(CAPTURE_SETTINGS_DRAWER_TAG).assertIsDisplayed()

        composeRule.onNodeWithTag(CAPTURE_SETTINGS_DRAWER_TAG).performTouchInput {
            swipeRight()
        }

        composeRule.onNodeWithTag(CAPTURE_SETTINGS_DRAWER_TAG).assertDoesNotExist()
        composeRule.onNodeWithText("Capture settings").assertDoesNotExist()

        // Tapping the top telemetry status pill also opens the settings/diagnostics drawer.
        composeRule.onNodeWithText("Waiting for vehicle").performClick()
        composeRule.onNodeWithTag(CAPTURE_SETTINGS_DRAWER_TAG).assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Close settings").performClick()
        composeRule.onNodeWithTag(CAPTURE_SETTINGS_DRAWER_TAG).assertDoesNotExist()
    }

    @Test
    fun lensSelectorHidesWhenSingleLensAndSwitchesHardwareLensWhenMultipleAvailable() {
        val lenses = listOf(
            TripCameraLens("back:phys:0:2", "0", "2", TripLensFacing.BACK, TripLensCategory.ULTRAWIDE, "Ultrawide"),
            TripCameraLens(
                id = "back:phys:0:3",
                logicalCameraId = "0",
                physicalCameraId = "3",
                facing = TripLensFacing.BACK,
                category = TripLensCategory.WIDE,
                label = "Wide",
                isDefaultBack = true,
            ),
            TripCameraLens("back:phys:0:4", "0", "4", TripLensFacing.BACK, TripLensCategory.TELEPHOTO, "Telephoto"),
            TripCameraLens("front:log:1", "1", null, TripLensFacing.FRONT, TripLensCategory.FRONT, "Front"),
        )
        var selectedLensId: String? = null
        composeRule.setContent {
            TVSRideTheme {
                CaptureOverlayHarness(
                    initialCapabilities = SupportedVideoCapabilities(lenses = lenses, probed = true),
                    onLensSelected = { selectedLensId = it },
                )
            }
        }

        composeRule.onNodeWithTag(CAPTURE_SETTINGS_BUTTON_TAG).performClick()
        composeRule.onNodeWithText("Lens").assertIsDisplayed()
        composeRule.onNodeWithText("Ultrawide").assertIsDisplayed()
        composeRule.onNodeWithText("Wide").assertIsDisplayed()
        composeRule.onNodeWithText("Telephoto").assertIsDisplayed()
        composeRule.onNodeWithText("Front").assertIsDisplayed()
        composeRule.onNodeWithText("Zoom").assertDoesNotExist()

        composeRule.onNodeWithTag("${CAPTURE_LENS_CHIP_PREFIX}back:phys:0:2").performClick()
        assertEquals("back:phys:0:2", selectedLensId)
    }
}

@Composable
private fun CaptureOverlayHarness(
    initialCapabilities: SupportedVideoCapabilities = SupportedVideoCapabilities(),
    onLensSelected: (String) -> Unit = {},
) {
    var settingsOpen by remember { mutableStateOf(false) }
    var videoSettings by remember { mutableStateOf(TripVideoSettings()) }
    var micOn by remember { mutableStateOf(false) }
    var gpsOn by remember { mutableStateOf(true) }
    val captureState = remember { TripCaptureController.State() }
    val diag = remember { LinkDiagnosticsSnapshot() }
    val telemetry = remember { Telemetry() }
    val connection = remember { ConnectionSnapshot() }
    val capabilities = remember(initialCapabilities) { initialCapabilities }

    Box(Modifier.fillMaxSize()) {
        CaptureTopBar(
            state = captureState,
            diag = diag,
            telemetry = telemetry,
            nowMs = 1_000L,
            onBack = {},
            onOpenRecordings = {},
            onOpenSettings = { settingsOpen = true },
            modifier = Modifier.align(Alignment.TopCenter),
        )
        CaptureSettingsDrawer(
            open = settingsOpen,
            onDismiss = { settingsOpen = false },
        ) {
            VideoSettingsSection(
                settings = videoSettings,
                capabilities = capabilities,
                onSelectQuality = { videoSettings = videoSettings.copy(quality = it) },
                onSelectFrameRate = { videoSettings = videoSettings.copy(frameRate = it) },
                onSelectLens = { id ->
                    videoSettings = videoSettings.copy(lensId = id)
                    onLensSelected(id)
                },
            )
            MicrophoneRow(
                on = micOn,
                enabled = true,
                onChange = { micOn = it },
            )
            GpsTelemetryRow(
                on = gpsOn,
                enabled = true,
                state = captureState,
                onChange = { gpsOn = it },
            )
            TelemetryHealthCard(
                vehicleModel = VehicleModel.RONIN_U368,
                connection = connection,
                diag = diag,
                telemetry = telemetry,
                captureState = captureState,
                nowMs = 1_000L,
            )
        }
    }
}
