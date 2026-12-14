// The bridge: one nav instruction in, cluster frames out.
//
// This is the piece that makes the app provider-agnostic and account-free.
// Nothing here talks to TVS or to a maps SDK.

package dev.tvsopen.nav

import dev.tvsopen.log.Log
import dev.tvsopen.protocol.DashState
import dev.tvsopen.protocol.FrameWriter
import dev.tvsopen.protocol.OutboundId
import dev.tvsopen.protocol.ProtocolDriver
import dev.tvsopen.protocol.VehicleModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the cluster is currently showing, for the UI and for diagnostics. */
data class HudState(
    val active: Boolean = false,
    val instruction: NavInstruction? = null,
    val framesSent: Int = 0,
    val lastError: String? = null,
    /** Which navigation data id is in use — 0x4E or 0x49, or null if disabled. */
    val navigationDataId: Int? = null,
)

/**
 * Forwards navigation to the cluster.
 *
 * ## Cadence
 *
 * The cluster treats the navigation control frame as a *liveness* signal, not
 * a one-shot: the official app re-sends it roughly every 1.5 s while a route is
 * active. Stopping mid-route makes the HUD close. [controlIntervalMs] is
 * therefore not a tuning knob but part of the protocol.
 *
 * ## Text cycling
 *
 * The cluster firmware renders the distance-to-turn integer itself on line 1
 * next to the arrow. Only one line of free text remains, and it is 17
 * characters. Sending alternating street name and trip metrics every few
 * seconds (per the Jupiter report §4.2) is what makes the small line useful.
 */
// Three of the seven parameters are loop intervals with production defaults,
// there only so a test can run the loops without real time.
@Suppress("LongParameterList")
class NavigationBridge(
    private val ble: FrameWriter,
    private val scope: CoroutineScope,
    private val driver: ProtocolDriver,
    /** 0x4E or 0x49; whichever the cluster accepts. Default 0x4E. */
    val navigationDataId: Int = OutboundId.NAVIGATION_CONTROL,
    // The three intervals are parameters so a test can run the loops without
    // waiting on the protocol's real cadence. Production passes none of them:
    // the defaults are the values on the wire and must not change.
    val controlIntervalMs: Long = 1500,
    val textSwapIntervalMs: Long = 3000,
    val pingIntervalMs: Long = 2000,
) {

    private val _hud = MutableStateFlow(HudState())
    val hud: StateFlow<HudState> = _hud.asStateFlow()

    private var controlJob: Job? = null
    private var pingJob: Job? = null

    /**
     * Line 1 width on this cluster. The Ntorq has 10 chars on line 1 and
     * 12 on line 2; this property is retained for the legacy one-line path.
     */
    var textRowChars: Int = RowChars.NTORQ

    /** Ntorq second-line width, which is where the street/distance row goes. */
    var secondTextRowChars: Int = RowChars.NTORQ_LINE_2

    /** Ntorq first-line width, which is where the maneuver goes. */
    var firstTextRowChars: Int = RowChars.NTORQ_LINE_1

    init {
        // Row widths are a property of the cluster, not the protocol. The
        // Jupiter rows take the full 17 characters; leaving the Ntorq
        // defaults in place truncated every Jupiter line to 10/12.
        val rows = rowCharsFor(driver.model)
        firstTextRowChars = rows.first
        secondTextRowChars = rows.second
    }

    private var findMy = false

    // The loop's carried state; see NavTickState for what each one is for.
    // Kept as separate fields, each written where it always was, so the
    // extraction of planNavTick changed no ordering of these writes.
    private var maneuverTick = 0
    private var streetTick = 0
    private var lastManeuverKey: String? = null
    private var lastStreetKey: String? = null
    private var lastPictogramName: String? = null

    /**
     * Start the keepalive. The cluster drops the link if the presence packet
     * stops, so this runs for the whole session, ride or not.
     */
    fun startKeepalive(dash: () -> DashState) {
        if (pingJob?.isActive == true) return
        pingJob = scope.launch {
            while (isActive) {
                keepaliveFrame(driver, dash(), findMy)?.let { ble.write(it) }
                delay(pingIntervalMs)
            }
        }
    }

    fun stopKeepalive() {
        pingJob?.cancel()
        pingJob = null
    }

    /** Flash the indicators and beep. Toggled into the keepalive packet. */
    fun setFindMyScooter(enabled: Boolean) {
        findMy = enabled
        Log.i(TAG, "find-my-scooter -> $enabled")
    }

    /** Begin mirroring navigation. No-op when the driver has no nav support. */
    fun startNavigation() {
        if (!driver.capabilities.navigationHud) {
            Log.w(TAG, "${driver.model.displayName} nav not enabled for this driver")
            return
        }
        if (controlJob?.isActive == true) return
        var showingMetrics = false
        // The control frame is a liveness signal the cluster expects roughly
        // every 1.5 s. Alternating a single line runs on the slower text cadence
        // by design, but once both rows go out together there is no reason to
        // wait for it — so the two-row path holds the control cadence instead.
        var lastTwoRows = false
        // True while the cluster may still be showing a step we sent, so the
        // end-of-route frames go out once when the instruction clears.
        var showing = false

        controlJob = scope.launch {
            _hud.update { it.copy(active = true, navigationDataId = navigationDataId) }
            while (isActive) {
                // What to send is decided in planNavTick; this loop owns the
                // writes, their order, and what a failed write leaves behind.
                val step = _hud.value.instruction
                // The end-of-route frames go out once, when the instruction
                // clears after a step was shown.
                if (step == null && showing) {
                    showing = false
                    driver.buildNavEnd().forEach { ble.write(it) }
                }
                if (step != null && step.distanceMeters >= 0) showing = true
                val tick = planNavTick(
                    step = step,
                    state = NavTickState(
                        maneuverTick = maneuverTick,
                        streetTick = streetTick,
                        lastManeuverKey = lastManeuverKey,
                        lastStreetKey = lastStreetKey,
                        lastPictogramName = lastPictogramName,
                    ),
                    showingMetrics = showingMetrics,
                    driver = driver,
                    firstRowChars = firstTextRowChars,
                    secondRowChars = secondTextRowChars,
                )
                when (tick) {
                    NavTick.Idle -> Unit
                    NavTick.AwaitingDistance -> {
                        delay(controlIntervalMs)
                        continue
                    }
                    is NavTick.Send -> {
                        // A changed maneuver or street restarts its window.
                        lastManeuverKey = tick.state.lastManeuverKey
                        maneuverTick = tick.state.maneuverTick
                        lastStreetKey = tick.state.lastStreetKey
                        streetTick = tick.state.streetTick

                        tick.control?.let { frame ->
                            if (sendWithRetry(frame)) {
                                _hud.update { it.copy(framesSent = it.framesSent + 1, lastError = null) }
                            } else {
                                _hud.update { it.copy(lastError = "nav frame not written") }
                            }
                        }

                        tick.pictogram?.let { frame ->
                            // Only poison the sent-name cache on success: a
                            // failed write (brief disconnect) must retry on
                            // the next tick, not stick on the previous glyph
                            // for the whole leg.
                            if (ble.write(frame)) {
                                lastPictogramName = tick.pictogramName
                                Log.i(TAG, "pictogram -> ${tick.pictogramName}")
                            } else {
                                _hud.update { it.copy(lastError = "pictogram frame not written") }
                            }
                        }

                        if (tick.twoRows) {
                            val sentManeuver = tick.primaryText?.let { ble.write(it) } == true
                            val sentMetricsFrame = tick.secondaryText?.let { ble.write(it) } == true
                            // Advance a line's rolling window only when its frame
                            // actually went out; a dropped write must not skip a
                            // window on the cluster.
                            if (sentManeuver) maneuverTick++
                            if (sentMetricsFrame) streetTick++
                            if (!sentManeuver || !sentMetricsFrame) {
                                _hud.update { it.copy(lastError = "nav text frame not written") }
                            }
                        } else {
                            val sent = tick.primaryText?.let { ble.write(it) } == true
                            if (sent) {
                                if (showingMetrics) streetTick++ else maneuverTick++
                                showingMetrics = !showingMetrics
                            } else {
                                _hud.update { it.copy(lastError = "nav text frame not written") }
                            }
                        }
                        lastTwoRows = tick.twoRows
                    }
                }
                delay(if (lastTwoRows) controlIntervalMs else textSwapIntervalMs)
            }
        }
    }

    /** One retry for a transient GATT write failure; keepalive/pings do not
     *  need it, but losing a nav control frame blanks the HUD until the next
     *  1.5 s tick. */
    private suspend fun sendWithRetry(bytes: ByteArray?): Boolean {
        if (bytes == null) return false
        if (ble.write(bytes)) return true
        delay(80)
        return ble.write(bytes)
    }

    fun stopNavigation() {
        controlJob?.cancel()
        controlJob = null
        maneuverTick = 0
        streetTick = 0
        lastManeuverKey = null
        lastStreetKey = null
        lastPictogramName = null
        _hud.value = HudState(active = false)
    }

    fun onInstruction(step: NavInstruction?) {
        _hud.update { it.copy(instruction = step) }
    }

    companion object {
        private const val TAG = "NavBridge"

        /** Row widths (line 1, line 2) per cluster family. */
        internal fun rowCharsFor(model: VehicleModel): Pair<Int, Int> =
            if (model == VehicleModel.JUPITER_110 || model == VehicleModel.JUPITER_125) {
                RowChars.JUPITER to RowChars.JUPITER
            } else {
                RowChars.NTORQ_LINE_1 to RowChars.NTORQ_LINE_2
            }
    }
}
