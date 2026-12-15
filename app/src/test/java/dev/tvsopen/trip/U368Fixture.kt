package dev.tvsopen.trip

import dev.tvsopen.protocol.VehicleModel
import java.io.File

/**
 * Ronin U368 test frames.
 *
 * The committed samples are the five frames `RoninU368Test` already holds,
 * captured with the stock LATAM app on a parked U368, odometer and Trip A/B
 * distances substituted. Their receipt offsets are the first five
 * notifications of that capture.
 *
 * The full timed capture (265 notifications) stays out of the repository.
 * Point `RONIN_U368_TIMED_REPLAY` at a local copy to run the replay tests that
 * need it; each line is `<microseconds since first> <20 wire bytes in hex>`,
 * `#` starts a comment.
 */
internal object U368Fixture {
    /** One notification: microseconds after the first, and decoded (plain) bytes. */
    class Notification(val tUs: Long, val plain: ByteArray)

    private val codec = VehicleModel.RONIN_U368.frameCodec()

    private fun plain(wire: String) = codec.fromWire(hex(wire))

    val tripsAndRange = plain("5A 19 EB EB EB EB 90 EB EA 23 EB EB 86 C6 CD EB EB EB 63 FF")
    val engine = plain("5A 18 EB EB EB EB EB D4 D5 E8 E7 96 EB EB EB EB EB EB 6F FF")
    val status = plain("5A 11 EB AB EA EA EB FA EB 2F 6B EB EB DB EA FB EB 48 F2 FF")
    val speed = plain("5A 10 EB EB DB D2 E2 EB C2 94 EB EB EB C2 EB EB EB EB B9 FF")
    val ride = plain("5A 12 EB EB EB EB EB EB EB EB EB EB EB EB EB EB EB EB 78 FF")

    /** The capture's first second: one frame of each family at its receipt offset. */
    val opening = listOf(
        Notification(0, tripsAndRange),
        Notification(508_999, engine),
        Notification(509_514, status),
        Notification(691_103, speed),
        Notification(1_019_301, ride),
    )

    /** The full local capture, or null when `RONIN_U368_TIMED_REPLAY` is not set. */
    val timedReplay: List<Notification>? by lazy {
        System.getenv("RONIN_U368_TIMED_REPLAY")?.let { path ->
            File(path).readLines()
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .map { line ->
                    val parts = line.trim().split(Regex("\\s+"), limit = 2)
                    Notification(parts[0].toLong(), plain(parts[1]))
                }
        }
    }

    const val REPLAY_HINT = "Set RONIN_U368_TIMED_REPLAY to the local timed U368 capture"

    fun hex(text: String): ByteArray =
        text.filterNot(Char::isWhitespace).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
}
