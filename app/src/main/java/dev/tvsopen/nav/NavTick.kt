// One tick of the navigation loop, as a decision with no side effects.
//
// NavigationBridge used to build and write its frames inline inside the
// coroutine loop, which made "what goes on the wire for this instruction"
// answerable only by connecting a cluster. Everything that decides the bytes
// now lives here: instruction + driver + carried state in, frames out. The
// bridge keeps the parts that need a link: the writes, their order, the retry,
// the delays, and what a failed write does to the carried state.

package dev.tvsopen.nav

import dev.tvsopen.protocol.DashState
import dev.tvsopen.protocol.NavStep
import dev.tvsopen.protocol.Pictograms
import dev.tvsopen.protocol.ProtocolDriver

/**
 * What the loop carries from one tick to the next.
 *
 * Rolling offset for overflowing text. Advances once per send so a line
 * wider than the row scrolls instead of clipping its tail. Reset whenever
 * the instruction changes so a new turn starts at its head, not mid-scroll.
 * Two independent windows: Maps reposts the same turn every second with
 * a smaller distance, so one shared key reset scrolling on every update
 * and the tail of a long street name was never shown.
 */
internal data class NavTickState(
    val maneuverTick: Int = 0,
    val streetTick: Int = 0,
    val lastManeuverKey: String? = null,
    val lastStreetKey: String? = null,
    /** Label of the last pictogram frame that was actually written. */
    val lastPictogramName: String? = null,
)

/** What one tick of the navigation loop should do. */
internal sealed interface NavTick {

    /** No instruction is set. Nothing is sent. */
    object Idle : NavTick

    /**
     * "Starting navigation…" carries no distance. The control frame has no
     * "unknown" value, so sending one would invent 0m on the cluster. Nothing
     * is sent; the loop waits one control interval for a real step.
     */
    object AwaitingDistance : NavTick

    /**
     * The frames for this tick, in the order the loop writes them:
     * [control], [pictogram], [primaryText], [secondaryText]. A null frame is
     * not written.
     */
    @Suppress("LongParameterList") // one documented field per frame the loop writes
    class Send(
        /**
         * The carried state with this tick's key resets applied. The tick
         * counters and [NavTickState.lastPictogramName] still have to be
         * advanced by the loop, because that depends on which writes succeed.
         */
        val state: NavTickState,
        /** Both text rows go out together; otherwise one row alternates. */
        val twoRows: Boolean,
        /** `0x5A 0x4E`, with the row count set from [twoRows]. */
        val control: ByteArray?,
        val pictogramName: String,
        /** Null when the glyph is unchanged or the driver has no such channel. */
        val pictogram: ByteArray?,
        /**
         * `0x5B 0x4F`. The maneuver line with two rows; with one row, the
         * maneuver line or the street line, whichever is due.
         */
        val primaryText: ByteArray?,
        /** `0x5B 0x50`, the street line. Only built when [twoRows]. */
        val secondaryText: ByteArray?,
    ) : NavTick
}

/**
 * Decide one tick.
 *
 * [showingMetrics] only matters on the one-row path: false sends the maneuver
 * line, true the street line. The loop flips it after each successful send.
 */
// Every input is a parameter on purpose: the planner is pure, so a test can
// state the whole situation of one tick without a link or a loop.
@Suppress("LongParameterList")
internal fun planNavTick(
    step: NavInstruction?,
    state: NavTickState,
    showingMetrics: Boolean,
    driver: ProtocolDriver,
    firstRowChars: Int,
    secondRowChars: Int,
): NavTick = when {
    step == null -> NavTick.Idle
    step.distanceMeters < 0 -> NavTick.AwaitingDistance
    else -> planSend(step, state, showingMetrics, driver, firstRowChars, secondRowChars)
}

@Suppress("LongParameterList") // the same inputs as planNavTick, minus the early cases
private fun planSend(
    step: NavInstruction,
    state: NavTickState,
    showingMetrics: Boolean,
    driver: ProtocolDriver,
    firstRowChars: Int,
    secondRowChars: Int,
): NavTick.Send {
    var maneuverTick = state.maneuverTick
    var streetTick = state.streetTick
    var lastManeuverKey = state.lastManeuverKey
    var lastStreetKey = state.lastStreetKey

    val maneuverKey = "${step.title}|${step.pictogram}"
    if (maneuverKey != lastManeuverKey) {
        lastManeuverKey = maneuverKey
        maneuverTick = 0
    }
    // ETA/distance live in the sub-text or metrics and change
    // constantly; key the street window on the place itself.
    val streetBase = step.street.substringBefore("ETA ").trim()
    val streetKey = "$streetBase|${step.provider}"
    if (streetKey != lastStreetKey) {
        lastStreetKey = streetKey
        streetTick = 0
    }
    val nav = step.toNavStep()
    // Both cluster lines are always populated together: the
    // maneuver (compressed + arrow, line 1) and the ETA/distance
    // (line 2). Each rolls independently when it overflows its
    // row. The control frame advertises rows = 2 so the cluster
    // shows both at once instead of alternating.
    // The maneuver goes on line 1 (10 chars); the street /
    // ETA row on line 2 (12). These were passed backwards, so
    // the turn was built for a 12-cell row and clipped.
    // Rider's layout: line 1 is the maneuver (turn / U-turn),
    // line 2 is the place name and trip metrics, both rolling.
    val maneuver = step.maneuverLine(firstRowChars, maneuverTick)
    val fullMetrics = step.streetLine(secondRowChars, streetTick)

    // Two lines when the driver has a second row, else alternate.
    //
    // Alternating was the only option while the cluster had one
    // line: street, then ETA, every 3 s, so the rider never saw
    // both at once and had to wait for the one they wanted.
    // `0x5B 0x50` is a distinct data id rather than a second use
    // of `0x4F`, and the control frame's byte 10 tells the cluster
    // how many lines are populated — so with both set they can be
    // shown together.
    //
    // The rider confirmed asymmetric physical rows. The second
    // data ID and control row count remain inherited from the
    // protocol transcription; their display behavior still
    // needs a live console capture.
    val metrics = fullMetrics
    val twoRows = driver.buildNavTextSecondary(nav.copy(streetName = maneuver)) != null &&
        maneuver.isNotBlank() && metrics.isNotBlank()

    val control = nav.copy(rows = if (twoRows) 2 else 1)

    // Jupiter carries the arrow on its own channel: a
    // pictogram-by-name frame (0x5B 0x50, 21 bytes). Drivers
    // without that channel return null here and keep using
    // the pictogram byte in the control frame, as the Ntorq
    // does. Send only on change; the cluster holds the glyph.
    val pictogramName = Pictograms.label(nav.pictogram)
    val pictogram = if (pictogramName != state.lastPictogramName) {
        driver.buildPictogram(pictogramName)
    } else {
        null
    }

    val primaryText: ByteArray?
    val secondaryText: ByteArray?
    if (twoRows) {
        // The maneuver goes on the primary channel, 0x4F.
        //
        // This was backwards: metrics went on 0x4F and the
        // maneuver on 0x50, so a cluster rendering the primary
        // nav text channel showed ETA forever and the turn
        // instruction never appeared — exactly "only ETA, no
        // turn-by-turn". 0x4F (`DATA_ID_NAVIGATIONDATA1`) is the
        // only nav text ID the current official sender defines;
        // 0x50 is secondary. The cluster takes the distance for
        // line 1 from the control frame itself, so the text line
        // must be the instruction, matching the manual's
        // "AFTER 900m / TAKE RIGHT" layout.
        primaryText = driver.buildNavText(nav.copy(streetName = maneuver))
        secondaryText = driver.buildNavTextSecondary(nav.copy(streetName = metrics))
    } else {
        val line = if (showingMetrics) metrics else maneuver
        primaryText = driver.buildNavText(nav.copy(streetName = line))
        secondaryText = null
    }

    return NavTick.Send(
        state = state.copy(
            maneuverTick = maneuverTick,
            streetTick = streetTick,
            lastManeuverKey = lastManeuverKey,
            lastStreetKey = lastStreetKey,
        ),
        twoRows = twoRows,
        control = driver.buildNavControl(control),
        pictogramName = pictogramName,
        pictogram = pictogram,
        primaryText = primaryText,
        secondaryText = secondaryText,
    )
}

/**
 * The keepalive frame for one ping: the phone-side dash state with the
 * find-my-scooter flag toggled in.
 */
internal fun keepaliveFrame(driver: ProtocolDriver, dash: DashState, findMy: Boolean): ByteArray? =
    driver.buildPing(dash.copy(findMyScooter = findMy))

private fun NavInstruction.toNavStep() = NavStep(
    distanceToTurnMeters = distanceMeters.coerceIn(0, 0xFFFF),
    etaMinutes = etaMinutes,
    remainingDistanceMeters = 0,
    // Tier 2 of the pictogram resolver: when the provider gives no usable
    // icon and the words do not resolve, send straight-ahead. Named, not a
    // bare 7, so the value stays checkable against the table above.
    pictogram = pictogram ?: Pictograms.STRAIGHT,
    streetName = street,
)
