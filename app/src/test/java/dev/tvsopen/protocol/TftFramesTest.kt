package dev.tvsopen.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Ntorq 150 TFT music and notification-count frames, pinned to what the
 * official app sent to the rider's cluster on 2026-12-14 (plain form, before
 * the on-air scramble).
 */
class TftFramesTest {

    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it) }

    @Test
    fun `music state matches the captured 0_13 of 3_39 frame`() {
        val f = TftFrames.musicState(state = 0, elapsedSec = 13, volume = 0x94, durationSec = 3 * 60 + 39)
        assertEquals("5B 60 00 00 01 00 0D 94 00 00 00 00 03 27 00 00 00 00 78 FF", hex(f))
    }

    @Test
    fun `music state matches the captured 1_30 frame`() {
        val f = TftFrames.musicState(state = 0, elapsedSec = 90, volume = 0x94, durationSec = 219)
        assertEquals("5B 60 00 00 01 01 1E 94 00 00 00 00 03 27 00 00 00 00 66 FF", hex(f))
    }

    @Test
    fun `stopped music sends FE with zero times`() {
        val f = TftFrames.musicStopped()
        assertEquals(0xFE, f[3].toInt() and 0xFF)
        assertEquals(0, (5..17).sumOf { f[it].toInt() and 0xFF } - (f[7].toInt() and 0xFF))
        assertEquals(0xFF, (0..18).sumOf { f[it].toInt() and 0xFF } and 0xFF)
    }

    @Test
    fun `title and artist carry the official checksum`() {
        // Captured track names are the rider's listening history, so neutral
        // text stands in; the formula is pinned by the captured 5B 60 frames.
        val title = TftFrames.musicText(TftFrames.TITLE, "Test Title")
        assertEquals("5B 62 54 65 73 74 20 54 69 74 6C 65 00 00 00 00 00 00 80 FF", hex(title))
        val artist = TftFrames.musicText(TftFrames.ARTIST, "Test Artist")
        assertEquals(0x0A, artist[18].toInt() and 0xFF)
        assertEquals(0x63, artist[1].toInt())
    }

    @Test
    fun `text longer than 17 bytes is cut to 15, as the official app does`() {
        val f = TftFrames.musicText(TftFrames.TITLE, "ABCDEFGHIJKLMNOPQRSTUV")
        assertEquals("ABCDEFGHIJKLMNO", String(f, 2, 15, Charsets.UTF_8))
        assertEquals(0, f[17].toInt())
        assertEquals(20, f.size)
    }

    @Test
    fun `multibyte text is never split mid-character`() {
        val f = TftFrames.musicText(TftFrames.TITLE, "ééééééééééé")
        assertEquals("ééééééé", String(f, 2, 14, Charsets.UTF_8))
        assertEquals(20, f.size)
    }

    @Test
    fun `social counts match the captured WhatsApp and Instagram frames`() {
        val one = TftFrames.socialCounts(whatsappMessages = 1, whatsappChats = 1)
        assertEquals(0x09, one[2].toInt())
        val two = TftFrames.socialCounts(whatsappMessages = 2, whatsappChats = 1, instagram = 1)
        assertEquals("11 00 01", hex(two.copyOfRange(2, 5)))
        assertEquals(0x9C, two[1].toInt() and 0xFF)
        assertEquals(0xFF, (0..18).sumOf { two[it].toInt() and 0xFF } and 0xFF)
    }

    @Test
    fun `social counts saturate at the field widths`() {
        val f = TftFrames.socialCounts(whatsappMessages = 99, whatsappChats = 99, facebook = 99, instagram = 999)
        assertEquals(0xFF, f[2].toInt() and 0xFF)
        assertEquals(0xFF, f[3].toInt() and 0xFF)
        assertEquals(0xFF, f[4].toInt() and 0xFF)
    }

    @Test
    fun `only the TFT driver builds these frames`() {
        assertEquals(3, NtorqDriver(VehicleModel.NTORQ_150_TFT).buildMusic(MusicInfo("t", "a", true, 1, 2, 3)).size)
        assertEquals(0, NtorqDriver(VehicleModel.NTORQ).buildMusic(MusicInfo("t", "a", true, 1, 2, 3)).size)
        assertEquals(null, NtorqDriver(VehicleModel.NTORQ).buildSocialCounts(1, 1, 0, 0))
    }
}
