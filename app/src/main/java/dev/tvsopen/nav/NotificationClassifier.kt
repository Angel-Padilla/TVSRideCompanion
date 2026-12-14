package dev.tvsopen.nav

/**
 * The fields of one posted notification that decide what it is.
 *
 * Plain values only, no Android types, so the decision can be tested on the
 * JVM. `MapsNotificationListener` fills this in from the
 * `StatusBarNotification`; nothing here is logged or retained.
 */
internal data class NotificationFacts(
    /** Package that posted the notification. */
    val pkg: String,
    /** This app's own package, which is never mirrored as a call or message. */
    val ownPackage: String,
    /** `Notification.category`, e.g. `"call"`, `"msg"`, `"navigation"`. */
    val category: String?,
    val channelId: String?,
    val ongoing: Boolean,
    /** `EXTRA_TITLE`, `EXTRA_TEXT`, `EXTRA_BIG_TEXT`, trimmed; empty when absent. */
    val title: String,
    val text: String,
    val bigText: String,
    /** Distance parsed out of the text fields by `NavParsing`; -1 when none. */
    val distanceMeters: Int,
    /** `android.app.extra.MAPS_MODE` or `navigation.mode` is present. */
    val hasNavExtras: Boolean,
    /** One of the telecom incoming-call extras is present. */
    val hasIncomingCallExtras: Boolean,
    /** The listener found a `MessagingStyle` in the extras. */
    val hasMessagingStyle: Boolean,
    /**
     * `Notification.FLAG_GROUP_SUMMARY`: the header an app posts over a group
     * of notifications. It repeats its children, so it is not a message itself.
     */
    val isGroupSummary: Boolean = false,
)

/** The rider's mirroring settings, as read from `RidePrefs` for one decision. */
internal data class MirrorPolicy(
    /** Built-in maps packages plus the ones the rider added. */
    val mapsPackages: Set<String>,
    val callPackages: Set<String>,
    val messagePackages: Set<String>,
    val mirrorAnyAppNotifications: Boolean,
    val mirrorPhoneCalls: Boolean,
    val mirrorMessages: Boolean,
)

/** What the listener does with one posted notification. */
internal enum class NotificationKind {
    /** Mirror as a turn-by-turn step. */
    NAVIGATION,

    /** Mirror as an incoming-call alert. */
    CALL,

    /** Mirror as a message alert. */
    MESSAGE,

    /** Do nothing. Includes calls and messages whose toggle is off. */
    IGNORED,
}

/**
 * Decides what one notification is: navigation, a call, a message, or nothing.
 *
 * Navigation is tested first, then calls, then messages, and the first match
 * wins. A call-shaped notification with phone-call mirroring off is
 * [NotificationKind.IGNORED]; it does not fall through to be treated as a
 * message.
 */
internal object NotificationClassifier {

    // Notification.CATEGORY_CALL and Notification.CATEGORY_MESSAGE.
    private const val CATEGORY_CALL = "call"
    private const val CATEGORY_MESSAGE = "msg"

    fun classify(n: NotificationFacts, policy: MirrorPolicy): NotificationKind = when {
        isNavigation(n, policy) -> NotificationKind.NAVIGATION
        // Phone dialer calls follow the phone-calls toggle; VoIP/app calls
        // (WhatsApp, Telegram, …) are mirrored when phone calls are enabled,
        // since the cluster shows "who is calling" regardless of transport.
        isCall(n, policy) -> if (policy.mirrorPhoneCalls) NotificationKind.CALL else NotificationKind.IGNORED
        isMessage(n, policy) && policy.mirrorMessages -> NotificationKind.MESSAGE
        else -> NotificationKind.IGNORED
    }

    /**
     * Trust known maps packages and explicit navigation extras. For unknown
     * packages, require a structural navigation marker (the same test the
     * watchdog uses: category, navigation channel id, or nav extras on an
     * ongoing notification) as well as distance-like content: the loose
     * "ongoing + has text + distance >= 0" fallback misfires on non-nav
     * notifications whose text contains time units that look like metres
     * (e.g. a system charging notification "1 h 13 m until full" parses
     * "13 m" as 13 metres and was mirrored as a turn).
     */
    private fun isNavigation(n: NotificationFacts, policy: MirrorPolicy): Boolean {
        val structuralNav = NavWatchdogPolicy.isLiveNavNotification(
            ongoing = n.ongoing,
            category = n.category,
            channelId = n.channelId,
            hasNavExtras = n.hasNavExtras,
        )
        return n.pkg in policy.mapsPackages || n.hasNavExtras ||
            (structuralNav &&
                n.title.isNotEmpty() && (n.text.isNotEmpty() || n.bigText.isNotEmpty()) &&
                n.distanceMeters >= 0)
    }

    private fun isCall(n: NotificationFacts, policy: MirrorPolicy): Boolean {
        val structuralCall = n.category == CATEGORY_CALL || n.hasIncomingCallExtras
        val selectedCall = n.pkg in policy.callPackages && looksLikeCall(n.title, n.text)
        // Any-app mode still needs a call-shaped notification; otherwise every
        // message from every app would be announced as an incoming call.
        val anyAppCall = policy.mirrorAnyAppNotifications &&
            !isSystemNotification(n.pkg, n.ownPackage) && looksLikeCall(n.title, n.text)
        return structuralCall || selectedCall || anyAppCall
    }

    private fun isMessage(n: NotificationFacts, policy: MirrorPolicy): Boolean {
        // WhatsApp posts each message twice: the chat notification and a
        // group summary over it, titled with the contact's name when one chat
        // is unread, so the title test in SocialCounts misses it. Mirroring
        // both counted every message twice on the TFT.
        if (n.isGroupSummary) return false
        val selectedMessage = n.pkg in policy.messagePackages
        val anyAppMessage = policy.mirrorAnyAppNotifications &&
            !isSystemNotification(n.pkg, n.ownPackage) && !n.ongoing
        return n.hasMessagingStyle || n.category == CATEGORY_MESSAGE ||
            selectedMessage || anyAppMessage
    }

    /** Never mirror the app's own or the system UI's notifications as messages. */
    internal fun isSystemNotification(pkg: String, ownPackage: String): Boolean =
        pkg == ownPackage || pkg == "com.android.systemui" ||
            pkg == "android" || pkg.startsWith("com.android.") ||
            pkg == "com.samsung.android.app.routines" ||
            pkg == "com.samsung.android.lool"

    /** Call-shaped wording, for apps that do not set the telecom extras. */
    internal fun looksLikeCall(title: String, text: String): Boolean {
        val s = "$title $text".lowercase()
        return listOf(
            "incoming call", "voice call", "video call", "is calling",
            "calling...", "calling…", "ringing",
        ).any { s.contains(it) }
    }
}
