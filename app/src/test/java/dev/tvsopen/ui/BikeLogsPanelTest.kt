package dev.tvsopen.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import dev.tvsopen.bikelog.ActiveBikeLogStatus
import dev.tvsopen.bikelog.BikeLogExportFormat
import dev.tvsopen.bikelog.BikeLogSummary
import dev.tvsopen.prefs.RidePrefs
import dev.tvsopen.prefs.isBikeAutoLogEnabled
import dev.tvsopen.prefs.setBikeAutoLogEnabled
import dev.tvsopen.protocol.VehicleModel
import dev.tvsopen.session.ConnectionSnapshot
import dev.tvsopen.transport.ConnectionState
import dev.tvsopen.ui.more.CONNECTION_AUTO_BIKE_LOG_SWITCH_TAG
import dev.tvsopen.ui.more.ConnectionCard
import dev.tvsopen.ui.screenshot.RegisterComposeHostActivity
import dev.tvsopen.ui.screenshot.SCREENSHOT_SDK
import dev.tvsopen.ui.theme.TVSRideTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [SCREENSHOT_SDK])
class BikeLogsPanelTest {
    private val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(RegisterComposeHostActivity()).around(composeRule)

    @Test
    fun `bike logs content toggles motorcycle auto-record switches format exports and deletes`() {
        var toggledBike: Pair<String, Boolean>? = null
        var selectedFormat = BikeLogExportFormat.CSV
        var exportedLogId: String? = null
        var deletedLogId: String? = null
        val saved = sampleSavedSummary()

        composeRule.setContent {
            TVSRideTheme {
                BikeLogsContent(
                    knownBikes = listOf(KnownBikeEntry(SAMPLE_ADDR, "TVS Ronin 225", enabled = false)),
                    activeLog = sampleActiveStatus(),
                    savedLogs = listOf(saved),
                    visibleLogs = listOf(saved),
                    selectedFormat = selectedFormat,
                    bikeFilterAddress = null,
                    onToggleBike = { addr, on -> toggledBike = addr to on },
                    onSelectFormat = { selectedFormat = it },
                    onSelectBikeFilter = {},
                    onExportLog = { exportedLogId = it },
                    onDeleteLog = { deletedLogId = it },
                )
            }
        }

        composeRule.onNodeWithText("Recording · TVS Ronin 225 (••:4F:A2)").assertIsDisplayed()
        composeRule.onNodeWithTag("$BIKE_LOG_TOGGLE_PREFIX$SAMPLE_ADDR").performClick()
        assertEquals(SAMPLE_ADDR to true, toggledBike)

        composeRule.onNodeWithTag("${BIKE_LOG_FORMAT_CHIP_PREFIX}json").performClick()
        assertEquals(BikeLogExportFormat.JSON, selectedFormat)

        val exportTag = "$BIKE_LOG_EXPORT_BTN_PREFIX${saved.logId}"
        composeRule.onNodeWithTag(BIKE_LOGS_PANEL_TAG).performScrollToNode(hasTestTag(exportTag))
        composeRule.onNodeWithTag(exportTag).performClick()
        assertEquals(saved.logId, exportedLogId)

        composeRule.onNodeWithTag("$BIKE_LOG_DELETE_BTN_PREFIX${saved.logId}").performClick()
        assertEquals(saved.logId, deletedLogId)
    }

    @Test
    fun `connection card exposes per-motorcycle auto-log toggle when bike address is present`() {
        val prefs = RidePrefs.load(composeRule.activity)
        val addr = "AA:BB:CC:11:22:33"
        prefs.setBikeAutoLogEnabled(addr, false)

        composeRule.setContent {
            TVSRideTheme {
                ConnectionCard(
                    prefs = prefs,
                    connection = ConnectionSnapshot(
                        state = ConnectionState.CONNECTED,
                        model = VehicleModel.RONIN_U368,
                        address = addr,
                    ),
                    autoConnect = false,
                    onAutoConnectChange = {},
                    onScan = {},
                    onDisconnect = {},
                )
            }
        }

        composeRule.onNodeWithTag(CONNECTION_AUTO_BIKE_LOG_SWITCH_TAG).performClick()
        assertTrue(prefs.isBikeAutoLogEnabled(addr))
        prefs.setBikeAutoLogEnabled(addr, false)
    }

    private fun sampleSavedSummary() = BikeLogSummary(
        logId = "20261217-163500-ronin_u368-4fa2",
        address = SAMPLE_ADDR,
        vehicle = "RONIN_U368",
        vehicleDisplayName = "TVS Ronin 225",
        catalogId = "ronin_u368",
        startedAtMs = 1_760_000_000_000L,
        endedAtMs = 1_760_000_600_000L,
        durationMs = 600_000L,
        totalPackets = 2_400,
        acceptedPackets = 2_395,
        rejectedPackets = 5,
        droppedPackets = 0,
        compressedBytes = 24_576L,
        complete = true,
    )

    private fun sampleActiveStatus() = ActiveBikeLogStatus(
        logId = "active-log",
        address = SAMPLE_ADDR,
        vehicle = "RONIN_U368",
        vehicleDisplayName = "TVS Ronin 225",
        startedAtMs = 1_760_001_000_000L,
        totalPackets = 120,
        acceptedPackets = 118,
        rejectedPackets = 2,
        compressedBytes = 4_096L,
    )

    private companion object {
        const val SAMPLE_ADDR = "AA:BB:CC:DD:4F:A2"
    }
}
