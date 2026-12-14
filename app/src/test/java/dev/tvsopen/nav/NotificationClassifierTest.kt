package dev.tvsopen.nav

import dev.tvsopen.nav.NotificationKind.CALL
import dev.tvsopen.nav.NotificationKind.IGNORED
import dev.tvsopen.nav.NotificationKind.MESSAGE
import dev.tvsopen.nav.NotificationKind.NAVIGATION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Pins which notifications MapsNotificationListener acts on, and as what.
//
// The decision was moved out of onNotificationPosted unchanged; every case
// here is derived from the conditions as they stood in the listener. The
// category strings are the platform's Notification.CATEGORY_CALL ("call"),
// CATEGORY_MESSAGE ("msg") and CATEGORY_NAVIGATION ("navigation").
class NotificationClassifierTest {

    private val own = "dev.tvsopen"

    /** A plain one-shot notification from an app nobody has selected. */
    private val plain = NotificationFacts(
        pkg = "com.example.app",
        ownPackage = own,
        category = null,
        channelId = "general",
        ongoing = false,
        title = "Hello",
        text = "World",
        bigText = "",
        distanceMeters = -1,
        hasNavExtras = false,
        hasIncomingCallExtras = false,
        hasMessagingStyle = false,
        isGroupSummary = false,
    )

    /** First-launch settings: calls on, messages off, no extra packages. */
    private val defaults = MirrorPolicy(
        mapsPackages = setOf("com.google.android.apps.maps", "com.waze"),
        callPackages = emptySet(),
        messagePackages = emptySet(),
        mirrorAnyAppNotifications = false,
        mirrorPhoneCalls = true,
        mirrorMessages = false,
    )

    private val messagesOn = defaults.copy(mirrorMessages = true)
    private val anyApp = defaults.copy(mirrorAnyAppNotifications = true, mirrorMessages = true)

    private fun kind(n: NotificationFacts, p: MirrorPolicy = defaults) = NotificationClassifier.classify(n, p)

    // ---- navigation ----

    @Test
    fun `a maps package is navigation whatever else it carries`() {
        assertEquals(NAVIGATION, kind(plain.copy(pkg = "com.google.android.apps.maps")))
        // No title, no text, no distance, not ongoing: still navigation.
        assertEquals(NAVIGATION, kind(plain.copy(pkg = "com.waze", title = "", text = "")))
    }

    @Test
    fun `a package the rider added is navigation`() {
        assertEquals(IGNORED, kind(plain.copy(pkg = "net.osmand")))
        assertEquals(
            NAVIGATION,
            kind(plain.copy(pkg = "net.osmand"), defaults.copy(mapsPackages = defaults.mapsPackages + "net.osmand")),
        )
    }

    @Test
    fun `navigation extras are navigation from any package, ongoing or not`() {
        assertEquals(NAVIGATION, kind(plain.copy(hasNavExtras = true)))
        assertEquals(NAVIGATION, kind(plain.copy(hasNavExtras = true, ongoing = true, title = "", text = "")))
    }

    /** Unknown package, ongoing, navigation category, title + text + a distance. */
    private val structural = plain.copy(
        ongoing = true, category = "navigation", title = "Turn left", text = "MG Road", distanceMeters = 250,
    )

    @Test
    fun `an unknown package with a structural marker and distance content is navigation`() {
        assertEquals(NAVIGATION, kind(structural))
        // The channel id is as good a marker as the category, in any case.
        assertEquals(NAVIGATION, kind(structural.copy(category = null, channelId = "Navigation_Ongoing")))
        // bigText can stand in for text; a zero distance is still a distance.
        assertEquals(NAVIGATION, kind(structural.copy(text = "", bigText = "MG Road", distanceMeters = 0)))
    }

    @Test
    fun `the structural path needs every one of its conditions`() {
        assertEquals(IGNORED, kind(structural.copy(ongoing = false)))
        assertEquals(IGNORED, kind(structural.copy(category = null)))
        assertEquals(IGNORED, kind(structural.copy(category = "transport")))
        assertEquals(IGNORED, kind(structural.copy(title = "")))
        assertEquals(IGNORED, kind(structural.copy(text = "", bigText = "")))
        assertEquals(IGNORED, kind(structural.copy(distanceMeters = -1)))
    }

    @Test
    fun `an ongoing notification with a distance-looking text is not navigation`() {
        // The charging notification: "1 h 13 m until full" parses as 13 metres.
        val charging = plain.copy(
            pkg = "com.android.systemui", ongoing = true, category = "sys",
            title = "Charging", text = "1 h 13 m until full", distanceMeters = 13,
        )
        assertEquals(IGNORED, kind(charging))
        assertEquals(IGNORED, kind(charging, anyApp))
    }

    @Test
    fun `navigation wins over call and message markers`() {
        val n = plain.copy(
            pkg = "com.google.android.apps.maps", category = "call",
            hasIncomingCallExtras = true, hasMessagingStyle = true, title = "Incoming call",
        )
        assertEquals(NAVIGATION, kind(n, anyApp))
        assertEquals(NAVIGATION, kind(n, defaults.copy(mirrorPhoneCalls = false)))
    }

    // ---- calls ----

    @Test
    fun `the call category is a call`() {
        assertEquals(CALL, kind(plain.copy(pkg = "com.google.android.dialer", category = "call")))
    }

    @Test
    fun `telecom incoming-call extras are a call`() {
        assertEquals(CALL, kind(plain.copy(hasIncomingCallExtras = true)))
    }

    @Test
    fun `a selected call package needs call-shaped wording`() {
        val p = defaults.copy(callPackages = setOf("com.whatsapp"))
        assertEquals(CALL, kind(plain.copy(pkg = "com.whatsapp", title = "Asha", text = "Incoming voice call"), p))
        assertEquals(IGNORED, kind(plain.copy(pkg = "com.whatsapp", title = "Asha", text = "See you at 5"), p))
        // The wording alone, from a package that was not selected, is nothing.
        assertEquals(IGNORED, kind(plain.copy(pkg = "org.telegram.messenger", text = "Incoming voice call"), p))
    }

    @Test
    fun `any-app mode mirrors call-shaped wording from non-system packages`() {
        val p = defaults.copy(mirrorAnyAppNotifications = true)
        assertEquals(CALL, kind(plain.copy(title = "Asha is calling", text = ""), p))
        assertEquals(IGNORED, kind(plain.copy(pkg = "com.android.server.telecom", title = "Incoming call"), p))
        assertEquals(IGNORED, kind(plain.copy(pkg = own, title = "Incoming call"), p))
        assertEquals(IGNORED, kind(plain.copy(title = "Asha", text = "See you at 5"), p))
    }

    @Test
    fun `a call with phone-call mirroring off is ignored, not treated as a message`() {
        val off = anyApp.copy(mirrorPhoneCalls = false, messagePackages = setOf("com.whatsapp"))
        assertEquals(IGNORED, kind(plain.copy(category = "call"), off))
        assertEquals(IGNORED, kind(plain.copy(hasIncomingCallExtras = true, hasMessagingStyle = true), off))
        assertEquals(IGNORED, kind(plain.copy(pkg = "com.whatsapp", title = "Incoming video call"), off))
    }

    @Test
    fun `call wording is matched case-insensitively across title and text`() {
        for (phrase in listOf(
            "incoming call", "voice call", "video call", "is calling", "calling...", "calling…", "ringing",
        )) {
            assertTrue(phrase, NotificationClassifier.looksLikeCall(phrase.uppercase(), ""))
            assertTrue(phrase, NotificationClassifier.looksLikeCall("", "Asha $phrase now"))
        }
        // Title and text are joined with one space, so a phrase can span them.
        assertTrue(NotificationClassifier.looksLikeCall("Incoming", "call"))
        assertFalse(NotificationClassifier.looksLikeCall("Missed call", "Asha"))
        assertFalse(NotificationClassifier.looksLikeCall("Calling", "Asha"))
        assertFalse(NotificationClassifier.looksLikeCall("", ""))
    }

    // ---- messages ----

    @Test
    fun `nothing is a message while message mirroring is off`() {
        assertEquals(IGNORED, kind(plain.copy(category = "msg")))
        assertEquals(IGNORED, kind(plain.copy(hasMessagingStyle = true)))
        assertEquals(IGNORED, kind(plain, defaults.copy(messagePackages = setOf(plain.pkg))))
        assertEquals(IGNORED, kind(plain, defaults.copy(mirrorAnyAppNotifications = true)))
    }

    @Test
    fun `the message category is a message`() {
        assertEquals(MESSAGE, kind(plain.copy(category = "msg"), messagesOn))
    }

    @Test
    fun `a messaging style is a message`() {
        assertEquals(MESSAGE, kind(plain.copy(hasMessagingStyle = true), messagesOn))
    }

    @Test
    fun `a group summary is never a message, so one chat message is counted once`() {
        // WhatsApp posts the message and a group summary for it, titled with
        // the contact's name when only one chat is unread (seen on a phone,
        // 2026-12-15). Counting both doubled the TFT's unread count.
        val p = messagesOn.copy(messagePackages = setOf("com.whatsapp"))
        val message = plain.copy(pkg = "com.whatsapp", category = "msg", hasMessagingStyle = true)
        val summary = plain.copy(pkg = "com.whatsapp", isGroupSummary = true)
        assertEquals(MESSAGE, kind(message, p))
        assertEquals(IGNORED, kind(summary, p))
        assertEquals(IGNORED, kind(summary.copy(category = "msg", hasMessagingStyle = true), p))
        assertEquals(IGNORED, kind(plain.copy(isGroupSummary = true), anyApp))
    }

    @Test
    fun `a group summary still counts as a call or navigation`() {
        assertEquals(CALL, kind(plain.copy(category = "call", isGroupSummary = true)))
        assertEquals(NAVIGATION, kind(plain.copy(pkg = "com.waze", isGroupSummary = true)))
    }

    @Test
    fun `a selected message package is a message, ongoing or not`() {
        val p = messagesOn.copy(messagePackages = setOf("com.whatsapp"))
        assertEquals(MESSAGE, kind(plain.copy(pkg = "com.whatsapp"), p))
        assertEquals(MESSAGE, kind(plain.copy(pkg = "com.whatsapp", ongoing = true), p))
        assertEquals(IGNORED, kind(plain.copy(pkg = "org.telegram.messenger"), p))
    }

    @Test
    fun `any-app mode mirrors one-shot notifications from non-system packages`() {
        assertEquals(MESSAGE, kind(plain, anyApp))
        assertEquals(IGNORED, kind(plain.copy(ongoing = true), anyApp))
        assertEquals(IGNORED, kind(plain.copy(pkg = own), anyApp))
        assertEquals(IGNORED, kind(plain.copy(pkg = "com.android.systemui"), anyApp))
        // A system package is still a message when it says so itself.
        assertEquals(MESSAGE, kind(plain.copy(pkg = "com.android.mms", category = "msg"), anyApp))
    }

    @Test
    fun `an ordinary notification is ignored by default`() {
        assertEquals(IGNORED, kind(plain))
        assertEquals(IGNORED, kind(plain.copy(ongoing = true, category = "service")))
        assertEquals(IGNORED, kind(plain, messagesOn))
    }

    // ---- system packages ----

    @Test
    fun `system packages are exactly the listed ones`() {
        for (pkg in listOf(
            own, "com.android.systemui", "android", "com.android.settings", "com.android.",
            "com.samsung.android.app.routines", "com.samsung.android.lool",
        )) {
            assertTrue(pkg, NotificationClassifier.isSystemNotification(pkg, own))
        }
        for (pkg in listOf(
            "com.google.android.dialer", "com.samsung.android.dialer", "com.androidx.app", "android.app",
            "com.whatsapp", "", "dev.tvsopen.debug",
        )) {
            assertFalse(pkg, NotificationClassifier.isSystemNotification(pkg, own))
        }
    }
}
