package dev.tvsopen.protocol

/**
 * How a model's frames are transformed on the air, applied once in the
 * transport, so drivers, the session and the log all see plain frames.
 */
sealed interface FrameCodec {

    val supportsWrites: Boolean get() = true

    /** Plain frame to write, or null for a receive-only codec. */
    fun toWire(frame: ByteArray): ByteArray?

    /** Bytes notified by the cluster -> plain frame for the driver. */
    fun fromWire(frame: ByteArray): ByteArray

    /** Models that exchange plain application payloads. */
    data object Plain : FrameCodec {
        override fun toWire(frame: ByteArray) = frame
        override fun fromWire(frame: ByteArray) = frame
    }

    /**
     * Ntorq 150 TFT (vendor `U_577_PREMIUM`, vehicle id 38): bytes 2..18 of
     * every 20-byte frame are XORed with [KEY] in both directions; the start
     * byte, data id and terminator are not.
     *
     * Vendor 8.14.3 `BluetoothUtil.decryptDataForNtorqU577` /
     * `encryptDataU577Premium`, applied for this bike type only. Confirmed on
     * the rider's cluster: every inbound frame unscrambled this way has a
     * byte-18 checksum making bytes 0..18 sum to 0xFF (1,108 of 1,108 on
     * 2026-12-14, 9,130 of 9,130 in the October captures). Outbound frames
     * get no checksum: the vendor's Ntorq writes leave `isChecksumNeeded`
     * at its default, false.
     */
    data object Ntorq150Tft : FrameCodec {
        const val KEY = 0xEA
        override fun toWire(frame: ByteArray) = xorPayload(frame, KEY)
        override fun fromWire(frame: ByteArray) = xorPayload(frame, KEY)

        /** True when an unscrambled inbound frame carries a valid checksum. */
        fun checksumValid(plain: ByteArray): Boolean =
            plain.size == Wire.FRAME_SIZE &&
                ((0 until Wire.END_INDEX).sumOf { plain[it].toInt() } and Wire.BYTE_MASK) == Wire.END
    }

    /** Telemetry format observed on the Mexican Ronin with TVS Connect LATAM 4.5.0 (read-only default). */
    data object RoninU368 : FrameCodec {
        internal const val MASK = 0xEB

        override val supportsWrites = false
        override fun toWire(frame: ByteArray): ByteArray? = null
        override fun fromWire(frame: ByteArray) = xorPayload(frame, MASK)
    }

    /** Opt-in U368 codec enabling `0xEB`-scrambled outbound `5B 4A` keepalives. */
    data object RoninU368Keepalive : FrameCodec {
        override fun toWire(frame: ByteArray) = xorPayload(frame, RoninU368.MASK)
        override fun fromWire(frame: ByteArray) = xorPayload(frame, RoninU368.MASK)
    }

    companion object {
        fun roninU368(allowWrites: Boolean): FrameCodec =
            if (allowWrites) RoninU368Keepalive else RoninU368
    }
}

private fun xorPayload(frame: ByteArray, mask: Int): ByteArray {
    if (frame.size != Wire.FRAME_SIZE) return frame
    val result = frame.copyOf()
    for (i in 2 until Wire.END_INDEX) result[i] = (result[i].toInt() xor mask).toByte()
    return result
}
