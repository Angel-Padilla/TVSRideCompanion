package dev.tvsopen.protocol

import java.util.Locale

/** Why an inbound BLE notification did not produce a [DecodedFrame]. */
enum class FrameDropKind {
    /** Every unscrambled payload byte (or every wire byte) indicates an empty/zero packet. */
    ALL_ZERO,

    /** Notification length is not [Wire.FRAME_SIZE] (20 bytes). */
    WRONG_LENGTH,

    /** Cluster handshake challenge (`9A F2` / `9B F2`) that the active driver did not answer. */
    CHALLENGE_UNANSWERED,

    /** Start byte is not accepted by the active driver (e.g. `5B 42` ack on U368). */
    NON_TELEMETRY_START,

    /** Byte 19 is not `0xFF`. */
    BAD_TERMINATOR,

    /** Byte 18 does not match `255 - (sum(bytes[0..17]) mod 256)`. */
    BAD_CHECKSUM,

    /** Valid framing and checksum, but `dataId` is not in the driver's frame table. */
    UNKNOWN_DATA_ID,
}

/** Diagnostic summary of one rejected or non-telemetry inbound BLE packet. */
data class FrameRejection(
    val kind: FrameDropKind,
    val length: Int,
    /** First up to 4 bytes as uppercase hex (e.g. `5B 42 EB EB`), safe to display on screen. */
    val headHex: String,
    val summary: String,
)

/**
 * Classifies an inbound frame (already passed through [FrameCodec.fromWire])
 * that the active [ProtocolDriver] did not decode as telemetry.
 */
object FrameInspector {
    private const val HEAD_BYTES = 4
    private const val CHALLENGE_ID = 0xF2
    private const val CLUSTER_ACK_ID = 0x42
    private const val RONIN_XOR_MASK = 0xEB

    fun inspectRejected(driver: ProtocolDriver, plain: ByteArray): FrameRejection {
        val head = headHex(plain)
        if (plain.size != Wire.FRAME_SIZE) {
            return FrameRejection(FrameDropKind.WRONG_LENGTH, plain.size, head, "len=${plain.size} (expected 20)")
        }
        val lead = plain[0].toInt() and Wire.BYTE_MASK
        val dataId = plain[1].toInt() and Wire.BYTE_MASK
        val end = plain[Wire.END_INDEX].toInt() and Wire.BYTE_MASK
        return when {
            isAllZeroWire(plain) ->
                FrameRejection(FrameDropKind.ALL_ZERO, plain.size, head, "empty zero keepalive packet")
            (lead == StartId.A9 || lead == StartId.B9) && dataId == CHALLENGE_ID ->
                FrameRejection(
                    FrameDropKind.CHALLENGE_UNANSWERED,
                    plain.size,
                    head,
                    String.format(Locale.ROOT, "unanswered challenge %02X %02X", lead, dataId),
                )
            !driver.acceptsStartId(lead) ->
                FrameRejection(
                    FrameDropKind.NON_TELEMETRY_START,
                    plain.size,
                    head,
                    if (lead == StartId.B5 && dataId == CLUSTER_ACK_ID) {
                        "cluster ack 5B 42"
                    } else {
                        String.format(Locale.ROOT, "non-telemetry packet %02X %02X", lead, dataId)
                    },
                )
            requiresChecksum(driver) && plain[Wire.FRAME_SIZE - 2] != Checksum.compute(plain) ->
                FrameRejection(
                    FrameDropKind.BAD_CHECKSUM,
                    plain.size,
                    head,
                    String.format(Locale.ROOT, "bad checksum on %02X %02X", lead, dataId),
                )
            end != Wire.END ->
                FrameRejection(
                    FrameDropKind.BAD_TERMINATOR,
                    plain.size,
                    head,
                    String.format(Locale.ROOT, "end byte %02X != FF on %02X %02X", end, lead, dataId),
                )
            else ->
                FrameRejection(
                    FrameDropKind.UNKNOWN_DATA_ID,
                    plain.size,
                    head,
                    String.format(Locale.ROOT, "unhandled frame %02X %02X", lead, dataId),
                )
        }
    }

    private fun requiresChecksum(driver: ProtocolDriver): Boolean =
        driver.model == VehicleModel.RONIN_U368 || driver.model == VehicleModel.NTORQ_150_TFT

    /**
     * Detects a 20-byte all-zero wire notification (`00 00 ... 00`), either
     * unscrambled or after `FrameCodec.RoninU368` XORed bytes `2..18` with `0xEB`.
     */
    private fun isAllZeroWire(plain: ByteArray): Boolean {
        if (plain[0].toInt() != 0 || plain[1].toInt() != 0 || plain[Wire.END_INDEX].toInt() != 0) return false
        val allPlainZero = (2 until Wire.END_INDEX).all { plain[it].toInt() == 0 }
        val allRoninZero = (2 until Wire.END_INDEX).all { (plain[it].toInt() and Wire.BYTE_MASK) == RONIN_XOR_MASK }
        return allPlainZero || allRoninZero
    }

    private fun headHex(bytes: ByteArray): String =
        (0 until minOf(bytes.size, HEAD_BYTES)).joinToString(" ") {
            String.format(Locale.ROOT, "%02X", bytes[it].toInt() and Wire.BYTE_MASK)
        }
}
