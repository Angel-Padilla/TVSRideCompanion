package dev.tvsopen.transport

import dev.tvsopen.protocol.ProtocolDriver
import dev.tvsopen.session.ClusterAlert

/**
 * Unread message counts for clusters that show counts instead of text.
 *
 * The official app counts per notification post: WhatsApp messages and the
 * chats they came from, plus one per Facebook and Instagram post. A summary
 * notification (titled with the app's own name, e.g. "WhatsApp") is the group
 * header, not a message, so it is not counted. Counts reset when the alert
 * that started them clears. Telegram and other apps are not in the frame.
 */
internal class SocialCounts {
    private var whatsappMessages = 0
    private val whatsappChats = mutableSetOf<String>()
    private var facebook = 0
    private var instagram = 0

    fun add(alert: ClusterAlert) {
        if (alert.kind != ClusterAlert.Kind.MESSAGE) return
        if (alert.title.equals(alert.subtitle, ignoreCase = true)) return
        when (alert.subtitle) {
            "WhatsApp" -> {
                whatsappMessages++
                whatsappChats += alert.title
            }
            "Messenger", "Facebook" -> facebook++
            "Instagram" -> instagram++
        }
    }

    fun clear() {
        whatsappMessages = 0
        whatsappChats.clear()
        facebook = 0
        instagram = 0
    }

    fun isEmpty() = whatsappMessages == 0 && facebook == 0 && instagram == 0

    /** Counts only; sender names stay out of the exported log. */
    fun summary() = "wa=$whatsappMessages/${whatsappChats.size} fb=$facebook ig=$instagram"

    fun frame(driver: ProtocolDriver): ByteArray? =
        driver.buildSocialCounts(whatsappMessages, whatsappChats.size, facebook, instagram)
}
