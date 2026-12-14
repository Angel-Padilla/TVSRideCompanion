package dev.tvsopen.protocol

/**
 * What the phone is playing, for the Ntorq 150 TFT music screen.
 *
 * Times are whole seconds; [volume] is the 0..100 level the cluster shows.
 */
data class MusicInfo(
    val title: String,
    val artist: String,
    val playing: Boolean,
    val elapsedSec: Int,
    val durationSec: Int,
    val volume: Int,
)

/**
 * Ntorq 150 TFT music and notification-count frames.
 *
 * Layouts are from the official app's U577 builders and are pinned in
 * `TftFramesTest` to frames it sent to this cluster. Unlike most outbound
 * frames, every one here carries the official checksum at byte 18.
 *
 * - `5B 60` music state: `00, state, 01, min, sec, volume, 0×4, min, sec, 0×4`.
 * - `5B 62` / `5B 63` title / artist: UTF-8, cut to 15 bytes when over 17.
 * - `5B 9C` notification counts. The cluster shows counts, never message text:
 *   byte 2 is `WhatsApp messages << 3 | chats`, byte 3 Facebook in both
 *   nibbles, byte 4 Instagram.
 */
internal object TftFrames {
    const val STATE = 0x60
    const val TITLE = 0x62
    const val ARTIST = 0x63
    const val SOCIAL = 0x9C

    /** State byte values. "Playing" is the official app's "Pause" button. */
    const val PAUSED = 0
    const val PLAYING = 1
    private const val STOPPED = 0xFE

    private const val STATE_AT = 3
    private const val CONSTANT_AT = 4
    private const val ELAPSED_AT = 5
    private const val VOLUME_AT = 7
    private const val DURATION_AT = 12
    private const val WHATSAPP_AT = 2
    private const val FACEBOOK_AT = 3
    private const val INSTAGRAM_AT = 4
    private const val TEXT_START = 2
    private const val TEXT_MAX = 17
    private const val TEXT_CUT = 15
    private const val SECONDS_PER_MINUTE = 60
    private const val MAX_MINUTES = 0xFF
    private const val VOLUME_MAX = 100
    private const val WA_MESSAGES_MAX = 0x1F
    private const val WA_CHATS_MAX = 0x07
    private const val WA_SHIFT = 3
    private const val NIBBLE_MAX = 0x0F
    private const val NIBBLE_SHIFT = 4

    fun musicState(state: Int, elapsedSec: Int, volume: Int, durationSec: Int): ByteArray {
        val f = frame(STATE)
        f[STATE_AT] = state.toByte()
        f[CONSTANT_AT] = 1
        putTime(f, ELAPSED_AT, elapsedSec)
        f[VOLUME_AT] = volume.coerceIn(0, Wire.BYTE_MASK).toByte()
        putTime(f, DURATION_AT, durationSec)
        return checksummed(f)
    }

    fun musicStopped(): ByteArray = musicState(STOPPED, 0, 0, 0)

    fun musicText(dataId: Int, text: String): ByteArray {
        val f = frame(dataId)
        var bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > TEXT_MAX) bytes = utf8Prefix(text, TEXT_CUT)
        bytes.copyInto(f, TEXT_START)
        return checksummed(f)
    }

    fun socialCounts(whatsappMessages: Int, whatsappChats: Int, facebook: Int = 0, instagram: Int = 0): ByteArray {
        val f = frame(SOCIAL)
        f[WHATSAPP_AT] = ((whatsappMessages.coerceIn(0, WA_MESSAGES_MAX) shl WA_SHIFT) or
            whatsappChats.coerceIn(0, WA_CHATS_MAX)).toByte()
        val fb = facebook.coerceIn(0, NIBBLE_MAX)
        f[FACEBOOK_AT] = ((fb shl NIBBLE_SHIFT) or fb).toByte()
        f[INSTAGRAM_AT] = instagram.coerceIn(0, Wire.BYTE_MASK).toByte()
        return checksummed(f)
    }

    fun volumePercent(level: Int, max: Int): Int =
        if (max <= 0) 0 else (level * VOLUME_MAX / max).coerceIn(0, VOLUME_MAX)

    private fun putTime(f: ByteArray, at: Int, seconds: Int) {
        val s = seconds.coerceAtLeast(0)
        f[at] = (s / SECONDS_PER_MINUTE).coerceAtMost(MAX_MINUTES).toByte()
        f[at + 1] = (s % SECONDS_PER_MINUTE).toByte()
    }

    private fun frame(dataId: Int) = ByteArray(Wire.FRAME_SIZE).also {
        it[0] = StartId.B5.toByte()
        it[1] = dataId.toByte()
        it[Wire.FRAME_SIZE - 1] = Wire.END.toByte()
    }

    private fun checksummed(f: ByteArray): ByteArray = f.also { Checksum.apply(it) }

    private fun utf8Prefix(text: String, maxBytes: Int): ByteArray {
        val out = StringBuilder()
        var used = 0
        var i = 0
        while (i < text.length) {
            val cp = String(Character.toChars(text.codePointAt(i)))
            val size = cp.toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            out.append(cp)
            used += size
            i += cp.length
        }
        return out.toString().toByteArray(Charsets.UTF_8)
    }
}
