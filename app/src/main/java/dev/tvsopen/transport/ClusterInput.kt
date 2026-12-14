package dev.tvsopen.transport

/**
 * The two inbound channels the cluster uses as a remote control, and the rule
 * that turns the repeating call-switch stream into single presses.
 */
internal object ClusterInput {

    /** Data id carrying media commands (play, next, volume…). */
    const val MEDIA_DATA_ID = 0x6B

    /** Data id whose byte 12 carries the call switch on the Jupiter. */
    const val CALL_SWITCH_DATA_ID = 0x10

    /** Call-switch value meaning "no command". Also the value assumed when the field is absent. */
    const val CALL_SWITCH_IDLE = 0

    /** Lowest call-switch command (accept). */
    const val CALL_SWITCH_FIRST = 1

    /** Highest call-switch command (voice assist). */
    const val CALL_SWITCH_LAST = 4

    /**
     * Edge-trigger for the call switch.
     *
     * 0 means "no command", 1..4 is a press. The stream repeats the same value
     * for tens of frames, so only the transition into a command is a press.
     * Returns the command to act on, or null when [current] is not a command
     * or merely repeats [previous]. The caller stores [current] as the next
     * `previous` either way.
     */
    fun callSwitchPress(previous: Int, current: Int): Int? =
        if (current in CALL_SWITCH_FIRST..CALL_SWITCH_LAST && current != previous) current else null
}
