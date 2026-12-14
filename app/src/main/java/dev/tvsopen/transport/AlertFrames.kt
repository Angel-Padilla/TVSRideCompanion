package dev.tvsopen.transport

import dev.tvsopen.protocol.OutboundId
import dev.tvsopen.protocol.PacketBuilder
import dev.tvsopen.protocol.ProtocolDriver
import dev.tvsopen.session.ClusterAlert

/**
 * What to write to the cluster for one phone alert.
 *
 * [frames] are written in order by the caller; [logLine] is the INFO line that
 * precedes them, or null when the alert is sent without one.
 */
internal class AlertWrite(val frames: List<ByteArray>, val logLine: String?)

/** Turns a call or message alert into the frames that mirror it. No I/O. */
internal object AlertFrames {

    /** Characters of a message title that reach the cluster's text row. */
    const val MESSAGE_CHARS = 17

    /** The caller's number: the part of the subtitle after the last `·`, or all of it. */
    fun callNumber(alert: ClusterAlert): String =
        alert.subtitle.substringAfterLast('·').trim().ifBlank { alert.subtitle }

    /** The caller's name, or null when the title is blank or just repeats [number]. */
    fun callName(alert: ClusterAlert, number: String): String? =
        alert.title.takeIf { it.isNotBlank() && it != number }

    fun plan(driver: ProtocolDriver, alert: ClusterAlert): AlertWrite =
        when (alert.kind) {
            ClusterAlert.Kind.CALL -> {
                val number = callNumber(alert)
                val name = callName(alert, number)
                val frames = driver.buildCallerFrames(number, null, name)
                if (frames.isNotEmpty()) {
                    AlertWrite(frames, "cluster call alert: mirrored (${frames.size} frames)")
                } else {
                    // Generic fallback: a plain text row with the caller.
                    val text = if (name != null) "$name $number" else number.ifBlank { alert.title }
                    AlertWrite(listOf(PacketBuilder.textRow(OutboundId.CALLER, text)), null)
                }
            }
            ClusterAlert.Kind.MESSAGE -> {
                val text = alert.title.take(MESSAGE_CHARS)
                val frame = driver.buildSms(text) ?: PacketBuilder.textRow(OutboundId.SMS, text)
                AlertWrite(listOf(frame), "cluster message alert: mirrored")
            }
        }
}
