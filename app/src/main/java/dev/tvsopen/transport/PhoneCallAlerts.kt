package dev.tvsopen.transport

import dev.tvsopen.session.ClusterAlert

/**
 * Caller ID from the telephony broadcast, for when no call notification exists.
 *
 * Caller ID used to come only from the dialer's notification. A dialer shows a
 * full-screen incoming-call screen instead of a notification while the phone
 * is unlocked and in use (seen on an OPPO dialer, 2026-12-15), so a call taken
 * with the phone in hand never reached the cluster. `PHONE_STATE` is sent for
 * every call whatever the dialer draws, so it covers that case. A call
 * notification, when there is one, still wins: it carries the dialer's own
 * contact name, and this never replaces an alert it posted.
 *
 * Pure: the receiver in `RideService` reads the broadcast, the prefs and the
 * contact name, and applies the result to `Session`.
 */
internal object PhoneCallAlerts {

    /** [ClusterAlert.key] of an alert posted from the broadcast. */
    const val KEY = "telephony:incoming-call"

    /** `TelephonyManager.EXTRA_STATE_*` values. */
    const val STATE_RINGING = "RINGING"
    const val STATE_OFFHOOK = "OFFHOOK"
    const val STATE_IDLE = "IDLE"

    sealed interface Action {
        data object None : Action
        data class Post(val alert: ClusterAlert) : Action
        /** Clear the alert only if this broadcast posted it ([KEY]). */
        data object Clear : Action
    }

    /**
     * Decide what one `PHONE_STATE` broadcast does.
     *
     * The platform sends RINGING twice when the app may read the call log: once
     * without the number and once with it. Without that permission only the
     * first arrives, so it posts a nameless alert rather than nothing.
     *
     * @param number `EXTRA_INCOMING_NUMBER`, null or blank when withheld.
     * @param current the alert the cluster is showing now.
     * @param contactName the contact name for [number], when one is known.
     */
    @Suppress("LongParameterList") // every input of the decision, so the test states it all
    fun decide(
        state: String?,
        number: String?,
        canReadNumber: Boolean,
        mirrorPhoneCalls: Boolean,
        current: ClusterAlert?,
        contactName: String?,
    ): Action {
        val fromNotification = current?.kind == ClusterAlert.Kind.CALL && current.key != KEY
        val num = number?.trim().orEmpty()
        return when {
            state == STATE_OFFHOOK || state == STATE_IDLE -> Action.Clear
            state != STATE_RINGING || !mirrorPhoneCalls || fromNotification -> Action.None
            // The number follows in a second broadcast; wait for it.
            num.isEmpty() && canReadNumber -> Action.None
            current?.key == KEY && current.subtitle == num -> Action.None
            else -> Action.Post(alert(num, contactName))
        }
    }

    private fun alert(number: String, contactName: String?): ClusterAlert {
        val name = contactName?.trim().orEmpty()
        return ClusterAlert(
            kind = ClusterAlert.Kind.CALL,
            title = name.ifEmpty { number.ifEmpty { "Incoming call" } },
            subtitle = number,
            key = KEY,
        )
    }
}
