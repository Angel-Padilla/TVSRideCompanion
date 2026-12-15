package dev.tvsopen.protocol

import dev.tvsopen.trip.U368Fixture
import org.junit.Assert.assertEquals
import org.junit.Test

class FrameDiagnosticsTest {
    private val u368 = RoninU368Driver
    private val ntorq = NtorqDriver(VehicleModel.NTORQ_125_RACE)

    @Test
    fun `short notifications report wrong length with hex prefix`() {
        val rej = FrameInspector.inspectRejected(u368, byteArrayOf(0x5A, 0x18, 0x01))
        assertEquals(FrameDropKind.WRONG_LENGTH, rej.kind)
        assertEquals(3, rej.length)
        assertEquals("5A 18 01", rej.headHex)
    }

    @Test
    fun `all-zero wire keepalives are recognized both plain and after U368 XOR`() {
        val plainZero = ByteArray(Wire.FRAME_SIZE)
        assertEquals(FrameDropKind.ALL_ZERO, FrameInspector.inspectRejected(ntorq, plainZero).kind)

        val u368UnscrambledZero = FrameCodec.RoninU368.fromWire(ByteArray(Wire.FRAME_SIZE))
        val rej = FrameInspector.inspectRejected(u368, u368UnscrambledZero)
        assertEquals(FrameDropKind.ALL_ZERO, rej.kind)
        assertEquals("00 00 EB EB", rej.headHex)
    }

    @Test
    fun `unanswered handshake challenges are classified distinctly`() {
        val challenge = ByteArray(Wire.FRAME_SIZE).apply {
            this[0] = StartId.A9.toByte()
            this[1] = 0xF2.toByte()
            this[Wire.END_INDEX] = Wire.END.toByte()
        }
        val rej = FrameInspector.inspectRejected(u368, challenge)
        assertEquals(FrameDropKind.CHALLENGE_UNANSWERED, rej.kind)
        assertEquals("unanswered challenge 9A F2", rej.summary)
    }

    @Test
    fun `cluster ack packets and non-telemetry start bytes are classified`() {
        val ack = U368Fixture.hex("5B 42 4A 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 17 FF")
        val rej = FrameInspector.inspectRejected(u368, ack)
        assertEquals(FrameDropKind.NON_TELEMETRY_START, rej.kind)
        assertEquals("cluster ack 5B 42", rej.summary)

        val other = U368Fixture.hex("5B 52 41 6E 67 65 6C 00 00 00 00 00 00 00 00 00 00 00 00 FF")
        assertEquals("non-telemetry packet 5B 52", FrameInspector.inspectRejected(u368, other).summary)
    }

    @Test
    fun `corrupted checksum and bad terminator and unknown dataId are distinguished`() {
        val badChecksum = U368Fixture.speed.copyOf().apply {
            this[Wire.FRAME_SIZE - 2] = (this[Wire.FRAME_SIZE - 2].toInt() xor 0x01).toByte()
        }
        assertEquals(FrameDropKind.BAD_CHECKSUM, FrameInspector.inspectRejected(u368, badChecksum).kind)

        val badEnd = ByteArray(Wire.FRAME_SIZE).apply {
            this[0] = StartId.A5.toByte()
            this[1] = 0x10
            this[Wire.FRAME_SIZE - 2] = Checksum.compute(this)
            this[Wire.END_INDEX] = 0xFE.toByte()
        }
        assertEquals(FrameDropKind.BAD_TERMINATOR, FrameInspector.inspectRejected(u368, badEnd).kind)

        val unknownId = ByteArray(Wire.FRAME_SIZE).apply {
            this[0] = StartId.A5.toByte()
            this[1] = 0x77
            this[Wire.FRAME_SIZE - 2] = Checksum.compute(this)
            this[Wire.END_INDEX] = Wire.END.toByte()
        }
        val rej = FrameInspector.inspectRejected(u368, unknownId)
        assertEquals(FrameDropKind.UNKNOWN_DATA_ID, rej.kind)
        assertEquals("unhandled frame 5A 77", rej.summary)
    }
}
