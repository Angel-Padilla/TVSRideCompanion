// Characterisation tests for PacketBuilder: sanitize edge cases, the
// navigation control frame's clamps, and textRow / navigationText side by
// side (a later change merges the two, so both full frames are pinned here).
//
// These pin what the code does today, including the places where that differs
// from the comment next to it. Each such test says so. Nothing here is a
// statement about what the cluster wants.
//
// Non-ASCII input is written with \u escapes so the expectations do not depend
// on how this file is encoded.

package dev.tvsopen.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PacketBuilderPinTest {

    /** `"5B 4F 00*17 FF"` style literal; `XX*n` repeats a byte n times. */
    private fun hex(s: String): ByteArray =
        s.trim().split(Regex("\\s+")).flatMap { tok ->
            val parts = tok.split("*")
            val b = parts[0].toInt(16).toByte()
            List(if (parts.size == 2) parts[1].toInt() else 1) { b }
        }.toByteArray()

    private fun s(text: String) = String(PacketBuilder.sanitize(text), Charsets.UTF_8)
    private fun s(text: String, max: Int) = String(PacketBuilder.sanitize(text, max), Charsets.UTF_8)

    // Emoji, as UTF-16 escapes.
    private val smile = "\uD83D\uDE42"          // U+1F642
    private val man = "\uD83D\uDC68"            // U+1F468
    private val woman = "\uD83D\uDC69"          // U+1F469
    private val girl = "\uD83D\uDC67"           // U+1F467
    private val zwj = "\u200D"

    // ---- sanitize: emoji --------------------------------------------------

    @Test
    fun `single emoji becomes one X`() {
        assertEquals("X", s(smile))
        assertEquals("Hi X there", s("Hi $smile there"))
    }

    @Test
    fun `emoji run becomes one X per code point, not one X per run`() {
        // Pins existing behaviour: the comment in sanitize says each run
        // collapses to a single X; the character class has no quantifier.
        assertEquals("XXX", s(smile + smile + smile))
        assertEquals("AXXB", s("A$smile${smile}B"))
    }

    @Test
    fun `ZWJ family emoji becomes five X, one per code point including each joiner`() {
        // Pins existing behaviour: man ZWJ woman ZWJ girl is one glyph and
        // five code points, and the joiners are in the replaced class too.
        assertEquals("XXXXX", s(man + zwj + woman + zwj + girl))
    }

    @Test
    fun `variation selector is dropped but a skin tone modifier is its own X`() {
        // Pins existing behaviour: U+FE0F is a combining mark (stripped before
        // the emoji pass); U+1F3FD is inside the 1F300-1F6FF range.
        assertEquals("X", s("\u2764\uFE0F"))              // red heart
        assertEquals("XX", s("\uD83D\uDC4D\uD83C\uDFFD")) // thumbs up + tone
    }

    @Test
    fun `symbol-category characters become X while other punctuation becomes a space`() {
        // Pins existing behaviour: the degree sign and (c) are category So, so
        // they turn into a letter; the rupee sign and an arrow are not.
        assertEquals("25XC", s("25\u00B0C"))
        assertEquals("X 2026", s("\u00A9 2026"))
        assertEquals("X", s("\u2605"))
        assertEquals("100", s("\u20B9100"))
        assertEquals("A B", s("A\u2192B"))
    }

    @Test
    fun `an emoji run can fill the whole row with X`() {
        // Twenty emoji, seventeen columns.
        assertEquals("XXXXXXXXXXXXXXXXX", s(smile.repeat(20)))
    }

    // ---- sanitize: spaces and the 17-character boundary -------------------

    @Test
    fun `leading and trailing spaces are trimmed`() {
        assertEquals("Hello", s(" Hello"))
        assertEquals("Hello", s("   Hello   "))
        assertEquals("Hello", s("/Hello/"))
    }

    @Test
    fun `a leading space is counted against the limit before it is trimmed`() {
        // Pins existing behaviour: truncation runs before trim, so a leading
        // space costs a column and the result is 16 characters, not 17.
        assertEquals("ABCDEFGHIJKLMNOP", s(" ABCDEFGHIJKLMNOPQ"))
        assertEquals("ABCDEFGHIJKLMNOPQ", s("ABCDEFGHIJKLMNOPQ"))
    }

    @Test
    fun `a space landing exactly on the 17th column leaves 16 characters`() {
        // Pins existing behaviour: the cut keeps the space, the trim removes it.
        assertEquals("ABCDEFGHIJKLMNOP", s("ABCDEFGHIJKLMNOP QRS"))
        assertEquals(16, PacketBuilder.sanitize("ABCDEFGHIJKLMNOP QRS").size)
    }

    @Test
    fun `a space on the 18th column is simply cut off`() {
        assertEquals("ABCDEFGHIJKLMNOPQ", s("ABCDEFGHIJKLMNOPQ RS"))
    }

    @Test
    fun `a space on the 16th column survives with one letter after it`() {
        assertEquals("ABCDEFGHIJKLMNO Q", s("ABCDEFGHIJKLMNO QRS"))
    }

    @Test
    fun `separator runs collapse before the limit is applied`() {
        // Ten letters, a run of separators, ten letters: the run costs one
        // column, so six letters of the second word fit.
        assertEquals("ABCDEFGHIJ KLMNOP", s("ABCDEFGHIJ  / , . KLMNOPQRST"))
    }

    // ---- sanitize: accented Latin -----------------------------------------

    @Test
    fun `accented latin letters fold to their base letter`() {
        assertEquals("Jose", s("Jos\u00E9"))
        assertEquals("Muller", s("M\u00FCller"))
        assertEquals("Sao Joao", s("S\u00E3o Jo\u00E3o"))
        assertEquals("Nino", s("Ni\u00F1o"))
    }

    @Test
    fun `latin letters with no decomposition become a space, not a base letter`() {
        // Pins existing behaviour: sharp s, o-slash and l-stroke have no NFD
        // decomposition, so they fold to a separator.
        assertEquals("Stra e", s("Stra\u00DFe"))
        assertEquals("rsted", s("\u00D8rsted"))
        assertEquals("odz", s("\u0141\u00F3d\u017A"))   // L-stroke o-acute d z-acute
    }

    @Test
    fun `precomposed and decomposed accents give the same bytes`() {
        assertEquals("Jose", s("Jose\u0301"))
    }

    // ---- sanitize: length -------------------------------------------------

    @Test
    fun `a thirty character ascii string keeps its first seventeen`() {
        val out = PacketBuilder.sanitize("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123")
        assertArrayEquals(hex("41 42 43 44 45 46 47 48 49 4A 4B 4C 4D 4E 4F 50 51"), out)
    }

    @Test
    fun `empty and blank input give an empty array`() {
        assertEquals(0, PacketBuilder.sanitize("").size)
        assertEquals(0, PacketBuilder.sanitize("   ").size)
        assertEquals(0, PacketBuilder.sanitize("///").size)
        assertEquals(0, PacketBuilder.sanitize("\u0BA4\u0BC6\u0BA9\u0BCD").size) // Tamil
    }

    @Test
    fun `maxBytes other than seventeen is honoured`() {
        assertEquals("Hello", s("Hello World", 5))
        assertEquals("Hello", s("Hello World", 6))   // cut keeps the space, trim drops it
        assertEquals("Hello W", s("Hello World", 7))
        assertEquals("Hello World", s("Hello World", 40))
        assertEquals("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123", s("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123", 30))
    }

    @Test
    fun `maxBytes zero gives an empty array`() {
        assertEquals(0, PacketBuilder.sanitize("Hello", 0).size)
    }

    @Test
    fun `negative maxBytes throws`() {
        // Pins existing behaviour: String.take rejects a negative count.
        try {
            PacketBuilder.sanitize("Hello", -1)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(true)
        }
    }

    // ---- navigationControl ------------------------------------------------

    // Named defaults are the point: each test overrides the one field
    // it varies.
    @Suppress("LongParameterList")
    private fun nav(
        distance: Int = 550,
        eta: Int = 12,
        remaining: Int = 4200,
        pictogram: Int = 7,
        rows: Int = 1,
        active: Boolean = true,
    ) = NavStep(distance, eta, remaining, pictogram, "ignored", rows, active)

    @Test
    fun `baseline control frame`() {
        // 550 = 0x0226, 12 = 0x000C, 4200 = 0x001068.
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C 00 10 68 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav()),
        )
    }

    @Test
    fun `remaining distance of zero reuses distance to turn`() {
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C 00 02 26 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(remaining = 0)),
        )
    }

    @Test
    fun `negative remaining distance reuses distance to turn`() {
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C 00 02 26 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(remaining = -5)),
        )
    }

    @Test
    fun `remaining fallback carries the unsaturated distance when the 16-bit field saturated`() {
        // Pins existing behaviour: distance 70000 saturates bytes 2-3 to FFFF,
        // but the fallback copies the raw 70000 = 0x011170 into bytes 6-8.
        assertArrayEquals(
            hex("5A 4E FF FF 00 0C 01 11 70 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(distance = 70000, remaining = 0)),
        )
    }

    @Test
    fun `negative distance with no remaining distance writes zero in both fields`() {
        assertArrayEquals(
            hex("5A 4E 00 00 00 0C 00 00 00 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(distance = -1, remaining = 0)),
        )
    }

    @Test
    fun `remaining distance of exactly 0xFFFF`() {
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C 00 FF FF 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(remaining = 0xFFFF)),
        )
    }

    @Test
    fun `remaining distance above 0xFFFF uses the third byte`() {
        // 0x10000, and 100000 = 0x0186A0.
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C 01 00 00 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(remaining = 0x10000)),
        )
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C 01 86 A0 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(remaining = 100000)),
        )
    }

    @Test
    fun `remaining distance at and above 0xFFFFFF saturates`() {
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C FF FF FF 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(remaining = 0xFFFFFF)),
        )
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C FF FF FF 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(remaining = 0x1000000)),
        )
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C FF FF FF 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(remaining = Int.MAX_VALUE)),
        )
    }

    @Test
    fun `distance to turn around the 16-bit ceiling`() {
        assertArrayEquals(
            hex("5A 4E FF FE 00 0C 00 10 68 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(distance = 0xFFFE)),
        )
        assertArrayEquals(
            hex("5A 4E FF FF 00 0C 00 10 68 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(distance = 0xFFFF)),
        )
        assertArrayEquals(
            hex("5A 4E FF FF 00 0C 00 10 68 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(distance = 0x10000)),
        )
    }

    @Test
    fun `eta clamps to the 16-bit range`() {
        assertArrayEquals(
            hex("5A 4E 02 26 00 00 00 10 68 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(eta = -1)),
        )
        assertArrayEquals(
            hex("5A 4E 02 26 FF FF 00 10 68 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(eta = 70000)),
        )
        // 300 = 0x012C.
        assertArrayEquals(
            hex("5A 4E 02 26 01 2C 00 10 68 07 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(eta = 300)),
        )
    }

    @Test
    fun `pictogram id below zero clamps to zero`() {
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C 00 10 68 00 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(pictogram = -1)),
        )
    }

    @Test
    fun `pictogram id above 255 clamps to 0xFF instead of wrapping`() {
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C 00 10 68 FF 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(pictogram = 256)),
        )
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C 00 10 68 FF 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(pictogram = 300)),
        )
    }

    @Test
    fun `pictogram ids with no table entry pass through unchanged`() {
        // Pins existing behaviour: the builder does not consult Pictograms.
        // 200 = 0xC8.
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C 00 10 68 C8 01 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(pictogram = 200)),
        )
    }

    @Test
    fun `inactive step clears byte 11 and nothing else`() {
        assertArrayEquals(
            hex("5A 4E 02 26 00 0C 00 10 68 07 01 00 00*7 FF"),
            PacketBuilder.navigationControl(nav(active = false)),
        )
    }

    @Test
    fun `alternate control data id changes byte 1 only`() {
        assertArrayEquals(
            hex("5A 49 02 26 00 0C 00 10 68 07 02 01 00*7 FF"),
            PacketBuilder.navigationControl(nav(rows = 2), OutboundId.NAVIGATION_CONTROL_2),
        )
    }

    @Test
    fun `street name never reaches the control frame`() {
        val a = PacketBuilder.navigationControl(NavStep(550, 12, 4200, 7, "MG Road"))
        val b = PacketBuilder.navigationControl(NavStep(550, 12, 4200, 7, ""))
        assertArrayEquals(a, b)
    }

    @Test
    fun `both drivers build the same control frame as the builder`() {
        val expected = hex("5A 4E 02 26 00 0C 00 10 68 07 01 01 00*7 FF")
        assertArrayEquals(expected, NtorqDriver().buildNavControl(nav()))
        assertArrayEquals(expected, JupiterDriver(VehicleModel.JUPITER_110).buildNavControl(nav()))
    }

    // ---- textRow and navigationText, side by side -------------------------

    // "Example Road" = 45 78 61 6D 70 6C 65 20 52 6F 61 64 (12 bytes).

    @Test
    fun `navigationText full frame`() {
        assertArrayEquals(
            hex("5B 4F 45 78 61 6D 70 6C 65 20 52 6F 61 64 00*5 FF"),
            PacketBuilder.navigationText("Example Road"),
        )
    }

    @Test
    fun `textRow with the navigation id gives the identical frame`() {
        assertArrayEquals(
            hex("5B 4F 45 78 61 6D 70 6C 65 20 52 6F 61 64 00*5 FF"),
            PacketBuilder.textRow(OutboundId.NAVIGATION_TEXT, "Example Road"),
        )
    }

    @Test
    fun `textRow full frames for row 1 and row 2`() {
        assertArrayEquals(
            hex("5B 4C 45 78 61 6D 70 6C 65 20 52 6F 61 64 00*5 FF"),
            PacketBuilder.textRow(OutboundId.TEXT_ROW1, "Example Road"),
        )
        assertArrayEquals(
            hex("5B 63 45 78 61 6D 70 6C 65 20 52 6F 61 64 00*5 FF"),
            PacketBuilder.textRow(OutboundId.TEXT_ROW2, "Example Road"),
        )
    }

    @Test
    fun `navigationText second line full frame`() {
        assertArrayEquals(
            hex("5B 50 45 78 61 6D 70 6C 65 20 52 6F 61 64 00*5 FF"),
            PacketBuilder.navigationText("Example Road", OutboundId.NAVIGATION_TEXT_ALT),
        )
    }

    @Test
    fun `a thirty character string fills bytes 2 to 18 through both builders`() {
        val text = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123"
        assertArrayEquals(
            hex("5B 4F 41 42 43 44 45 46 47 48 49 4A 4B 4C 4D 4E 4F 50 51 FF"),
            PacketBuilder.navigationText(text),
        )
        assertArrayEquals(
            hex("5B 4F 41 42 43 44 45 46 47 48 49 4A 4B 4C 4D 4E 4F 50 51 FF"),
            PacketBuilder.textRow(OutboundId.NAVIGATION_TEXT, text),
        )
    }

    @Test
    fun `empty text gives seventeen zero bytes through both builders`() {
        assertArrayEquals(hex("5B 4F 00*17 FF"), PacketBuilder.navigationText(""))
        assertArrayEquals(hex("5B 4F 00*17 FF"), PacketBuilder.textRow(OutboundId.NAVIGATION_TEXT, ""))
        assertArrayEquals(hex("5B 4C 00*17 FF"), PacketBuilder.textRow(OutboundId.TEXT_ROW1, "   "))
    }

    @Test
    fun `a space on the 17th column leaves byte 18 zero through both builders`() {
        val text = "ABCDEFGHIJKLMNOP QRS"
        assertArrayEquals(
            hex("5B 4F 41 42 43 44 45 46 47 48 49 4A 4B 4C 4D 4E 4F 50 00 FF"),
            PacketBuilder.navigationText(text),
        )
        assertArrayEquals(
            hex("5B 4F 41 42 43 44 45 46 47 48 49 4A 4B 4C 4D 4E 4F 50 00 FF"),
            PacketBuilder.textRow(OutboundId.NAVIGATION_TEXT, text),
        )
    }

    @Test
    fun `textRow maxChars below seventeen shortens the text`() {
        assertArrayEquals(
            hex("5B 4C 45 78 61 6D 70 00*12 FF"),
            PacketBuilder.textRow(OutboundId.TEXT_ROW1, "Example Road", maxChars = 5),
        )
    }

    @Test
    fun `textRow maxChars above seventeen still writes only seventeen bytes`() {
        assertArrayEquals(
            hex("5B 4C 41 42 43 44 45 46 47 48 49 4A 4B 4C 4D 4E 4F 50 51 FF"),
            PacketBuilder.textRow(OutboundId.TEXT_ROW1, "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123", maxChars = 30),
        )
    }

    @Test
    fun `textRow maxChars above seventeen can leave a trailing space at byte 18`() {
        // Pins existing behaviour: with maxChars = 17 the space on column 17
        // is trimmed and byte 18 is 00; with maxChars = 30 the sanitiser keeps
        // the interior space and the frame copy cuts right after it, so byte
        // 18 is 0x20. navigationText has no such parameter.
        assertArrayEquals(
            hex("5B 4C 41 42 43 44 45 46 47 48 49 4A 4B 4C 4D 4E 4F 50 20 FF"),
            PacketBuilder.textRow(OutboundId.TEXT_ROW1, "ABCDEFGHIJKLMNOP QRS", maxChars = 30),
        )
        assertArrayEquals(
            hex("5B 4C 41 42 43 44 45 46 47 48 49 4A 4B 4C 4D 4E 4F 50 00 FF"),
            PacketBuilder.textRow(OutboundId.TEXT_ROW1, "ABCDEFGHIJKLMNOP QRS"),
        )
    }

    @Test
    fun `data id is truncated to one byte`() {
        // Pins existing behaviour: 0x14C -> 0x4C, no range check.
        assertArrayEquals(
            hex("5B 4C 48 69 00*15 FF"),
            PacketBuilder.textRow(0x14C, "Hi"),
        )
        assertArrayEquals(
            hex("5B 4F 48 69 00*15 FF"),
            PacketBuilder.navigationText("Hi", 0x14F),
        )
    }

    // ---- riderName and callerInfo ride on textRow -------------------------

    @Test
    fun `rider name full frame`() {
        // "Zaib" = 5A 61 69 62.
        assertArrayEquals(hex("5B 52 5A 61 69 62 00*13 FF"), PacketBuilder.riderName("Zaib"))
    }

    @Test
    fun `caller info with a name truncates the number at seventeen columns`() {
        // Pins existing behaviour: "Aarav <middle dot> +919876543210" folds to
        // "Aarav +919876543210" (19 chars) and is cut to "Aarav +9198765432",
        // losing the last two digits of the number.
        assertArrayEquals(
            hex("5B 43 41 61 72 61 76 20 2B 39 31 39 38 37 36 35 34 33 32 FF"),
            PacketBuilder.callerInfo("+919876543210", "Aarav"),
        )
    }

    @Test
    fun `caller info without a name is the bare number`() {
        // "+919876543210" = 2B 39 31 39 38 37 36 35 34 33 32 31 30 (13 bytes).
        val expected = hex("5B 43 2B 39 31 39 38 37 36 35 34 33 32 31 30 00*4 FF")
        assertArrayEquals(expected, PacketBuilder.callerInfo("+919876543210", null))
        assertArrayEquals(expected, PacketBuilder.callerInfo("+919876543210", ""))
        assertArrayEquals(expected, PacketBuilder.callerInfo("+919876543210", "   "))
    }

    @Test
    fun `caller info does not encode the call state`() {
        // Pins existing behaviour: every state value gives the same bytes.
        val expected = hex("5B 43 2B 39 31 39 38 37 36 35 34 33 32 31 30 00*4 FF")
        assertArrayEquals(expected, PacketBuilder.callerInfo("+919876543210", null, Command.CALL_RINGING))
        assertArrayEquals(expected, PacketBuilder.callerInfo("+919876543210", null, Command.CALL_ACCEPTED))
        assertArrayEquals(expected, PacketBuilder.callerInfo("+919876543210", null, Command.CALL_ENDED))
        assertArrayEquals(expected, PacketBuilder.callerInfo("+919876543210", null, Command.CALL_IDLE))
    }

    // ---- legacy mobile-data frame ----------------------------------------

    @Test
    fun `legacy no-clock mobile data full frames`() {
        // Dead code per its own KDoc; pinned so its removal is a visible,
        // deliberate change rather than a silent one. Signal and battery clamp
        // at 5 here (the live keepalive clamps at 9 and packs them together).
        val state = DashState(
            timeMillis = 0, batteryBars = 9, signalBars = 3, networkCode = 0x04,
            incomingCall = true, callMuted = true,
        )
        assertArrayEquals(
            hex("5B 4A 03 05 01 01 00 02 00 00 00 04 00*7 FF"),
            PacketBuilder.mobileDataLegacyNoClock(state),
        )
        assertArrayEquals(
            hex("5B 4A 03 05 01 01 00 02 00 00 00 04 01 00*6 FF"),
            PacketBuilder.mobileDataLegacyNoClock(state, ack = true),
        )
    }
}
