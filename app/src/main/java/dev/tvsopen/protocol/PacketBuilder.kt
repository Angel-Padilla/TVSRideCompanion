// Outbound packet builders.
//
// Layouts transcribed from TVS Connect v8.14.1,
// com.tvs.bluetooth.core.utils.BlePacketsProvider (classes7/12.dex) and
// com.tvs.bluetooth.core.utils.BluetoothConstants.
//
// Only what is needed to get a cluster talking and show navigation is
// implemented. Everything here is Confidence.INHERITED_UNVERIFIED or worse
// until exercised on hardware — see docs/CAPTURE.md.

package dev.tvsopen.protocol

/**
 * Outbound data IDs. These are a different namespace from the inbound ids in
 * the frame tables ([NtorqFrames], [JupiterFrames]); the official app keeps
 * them in `BluetoothConstants`.
 */
object OutboundId {
    /** "Mobile data" keepalive / find-my-scooter. */
    const val MOBILE_DATA = 0x4A
    /** Navigation control (the arrow + distances). */
    const val NAVIGATION_CONTROL = 0x4E
    /** Alternate navigation control. */
    const val NAVIGATION_CONTROL_2 = 0x49
    /** Navigation text row 1 (`DATA_ID_NAVIGATIONDATA1` in the reference app). */
    const val NAVIGATION_TEXT = 0x4F
    /** Navigation text row 2 (`DATA_ID_NAVIGATIONDATA2`). */
    const val NAVIGATION_TEXT_ALT = 0x50
    /** Caller info. */
    const val CALLER = 0x43
    /** SMS / notification text. */
    const val SMS = 0x53
    /** Text row 1. */
    const val TEXT_ROW1 = 0x4C
    /** Text row 2 (also the artist-name packet upstream). */
    const val TEXT_ROW2 = 0x63
    /** Rider name shown by the cluster greeting. Official `DATA_ID_52`. */
    const val RIDER_NAME = 0x52
    /** Same id as [TEXT_ROW2]. */
    const val ARTIST_NAME = TEXT_ROW2
    /** Jupiter pictogram-by-name. Same id as [NAVIGATION_TEXT_ALT]; see `ClusterFrames.pictogram`. */
    const val PICTOGRAM = NAVIGATION_TEXT_ALT
    /** First-connection user id. */
    const val USER_ID = 0x22
    /** Music play/pause state. */
    const val PLAY_PAUSE_STATE = 0x60
    /** Calibration write. */
    const val CALIBRATION = 0x73
    /** Vehicle control (brightness). Sent under a `0x5A` lead, unlike the ids above. */
    const val VEHICLE_CONTROL = 0xF1
}

/** Call-state values passed to the caller-info builders. */
object Command {
    const val CALL_RINGING = 0
    const val CALL_ACCEPTED = 1
    const val CALL_ENDED = 5
    const val CALL_IDLE = -1
}

/**
 * Builds outbound frames.
 *
 * Every frame the cluster accepts is start byte, data id, a payload, and a
 * `0xFF` terminator, padded to a fixed length. Most builders write no
 * checksum (the official builder never does); the few that carry one say so
 * in their own docs. The exact lengths are model-specific; the ones below
 * follow the keepalive shape and are the sizes most consistent with
 * `BlePacketsProvider`.
 */
object PacketBuilder {

    /**
     * Keepalive — **legacy layout without a clock**, transcribed from
     * `BlePacketsProvider` in the official APK. Superseded by [Keepalive]:
     * it writes zeros at [6..9] and [12..14], which reset the cluster clock
     * every two seconds. Kept only as a transcription reference for the
     * bytes that did not move; do not wire it back up.
     *
     * Verified with REA against `BlePacketsProvider`.
     *
     * All three official variants (`returnMobilePacket`,
     * `returnValidMobilePacket`, `returnMobilePacketWithACK`) build:
     *
     * ```
     * [0]      0x5B                    start byte
     * [1]      0x4A                    mobile data
     * [2]      signal / network level   0 if no SIM
     * [3]      battery                 from shared prefs
     * [4]      incoming call status
     * [5]      call mute state
     * [6]      packet validity         0 / 1 / 2
     * [7]      0x02
     * [8..10]  zero
     * [11]     network type
     * [12..18] zero                    (0x01 at [12] in the ACK variant)
     * [19]     0xFF                    end byte
     * ```
     *
     * **There is no checksum byte.** The official builder never writes one.
     * The ACK variant differs only by setting [12] = 0x01.
     */
    internal fun mobileDataLegacyNoClock(state: DashState, ack: Boolean = false): ByteArray {
        val b = ByteArray(Wire.FRAME_SIZE)
        b[0] = StartId.B5.toByte()
        b[1] = OutboundId.MOBILE_DATA.toByte()
        b[2] = state.signalBars.coerceIn(0, 5).toByte()
        b[3] = state.batteryBars.coerceIn(0, 5).toByte()
        b[4] = if (state.incomingCall) 1 else 0
        b[5] = if (state.callMuted) 1 else 0
        b[6] = 0
        b[7] = 0x02
        b[8] = 0; b[9] = 0; b[10] = 0
        b[11] = state.networkCode.toByte()
        if (ack) b[12] = 0x01
        b[Wire.END_INDEX] = Wire.END.toByte()
        return b
    }

    /**
     * Navigation control: distance, ETA, remaining distance, pictogram.
     *
     * Transcribed from `BleNavigationPacketBuilder.buildControlPacket` in the
     * working third-party Jupiter app — a *proven* layout, not an inference:
     *
     * ```
     * [0]  0x5A      start byte (90, START_BYTE_CONTROL)
     * [1]  0x4E      navigation control (78)
     * [2..3] distance to turn, metres   big-endian, saturating 16-bit
     * [4..5] remaining time, minutes    big-endian 16-bit
     * [6..8] remaining distance, metres big-endian 24-bit (falls back to distance if <= 0)
     * [9]  maneuver id (pictogram)
     * [10] text rows in use (1)
     * [11] active flag (1/0)
     * [12..18] zero
     * [19] 0xFF terminator
     * ```
     *
     * **Big-endian.** An earlier revision built these three fields
     * little-endian, from a report transcription. The Scoot protocol spec
     * (dex-derived, and consistent with every other multi-byte field in this
     * protocol) has them big-endian, and the vendor's own `DataParser` is
     * big-endian throughout. The little-endian form is superseded; this is
     * still unverified on the cluster itself, so it is the first thing a live
     * navigation capture should confirm.
     *
     * **No checksum.** The control frame does not carry one.
     *
     * Distance and remaining-distance saturate rather than wrap: >= 65535 m
     * writes 0xFFFF, and remaining-distance <= 0 reuses distance-to-turn.
     */
    internal fun navigationControl(
        nav: NavStep,
        dataId: Int = OutboundId.NAVIGATION_CONTROL,
    ): ByteArray {
        val b = ByteArray(Wire.FRAME_SIZE)
        b[0] = StartId.A5.toByte()
        b[1] = dataId.toByte()

        val d = nav.distanceToTurnMeters
        if (d >= 0xFFFF) {
            b[2] = 0xFF.toByte(); b[3] = 0xFF.toByte()
        } else {
            // Clamped at 0: the field is unsigned, so a negative distance would
            // write 0xFFFF — the *maximum*, i.e. "turn in 65 km" rather than
            // "unknown". Anything negative means unknown and becomes 0.
            putUInt16(b, 2, d.coerceIn(0, 0xFFFF))
        }

        putUInt16(b, 4, nav.etaMinutes.coerceIn(0, 0xFFFF))

        var remaining = nav.remainingDistanceMeters
        if (remaining <= 0) remaining = d
        putUInt24(b, 6, remaining.coerceIn(0, 0xFFFFFF))

        b[9] = nav.pictogram.coerceIn(0, 0xFF).toByte()
        // Upstream hardcodes one text row, but NavStep carries the count, so use
        // it. Ignoring the field made "rows" a lie that no caller could correct.
        // The wire value is a row count, 1 or 2; clamp to that domain instead
        // of letting a stray 3..255 reach the cluster.
        b[10] = nav.rows.coerceIn(1, 2).toByte()
        b[11] = if (nav.active) 1 else 0
        // [12..18] remain zero
        b[Wire.END_INDEX] = Wire.END.toByte()
        return b
    }

    // Characters kept as-is besides ASCII letters and digits. Everything else
    // (appositive dash, slash, comma, full stop and the rest) folds to a
    // space: all render as a gap, and a gap reads correctly where an 'X' read
    // as corruption.
    //
    // '-' and '+' are deliberately **kept**, not folded. '-' separates the
    // two halves of "NH-44" and folding it gives "NH 44", which is a
    // different road name; and dropping '+' from "+919876543210" silently
    // turns an international number into a local one, which is exactly
    // wrong for caller ID. Both are ASCII printable and very likely
    // renderable, though that is **unverified on the cluster** — worth
    // confirming on the next live session.
    //
    // '<', '>' and '^' are kept for the same reason: they are the nav
    // arrow prefixes ("<-", "->", ">>", "^") that NavShortCodes puts in
    // front of every maneuver line. ASCII printable like '-' and '+', but
    // likewise unverified until seen rendering on hardware.
    private const val KEPT_PUNCTUATION = "+-<>^"

    // Run of anything that folds to a space.
    private val SPACE_RUN = Regex(" +")

    // NFD + strip combining marks so accented Latin letters fold to ASCII
    // letters on the cluster rather than becoming spaces.
    private val COMBINING_MARKS = Regex("\\p{Mn}+")

    /**
     * Sanitise text for the cluster display.
     *
     * Derived from `BluetoothUtil.createMobileToClusterArray` in the official
     * APK, but not a literal transcription of it:
     *
     * 1. The text is NFD-normalised and combining marks are stripped, so
     *    accented Latin letters fold to their base letter.
     * 2. Each emoji or symbol code point becomes one `X` — one per code point,
     *    not one per run. The class covers `\p{So}`, `\p{Cn}`, U+1F300-1F6FF,
     *    U+1F900-1F9FF, U+1FA70-1FAFF, U+2600-26FF and ZWJ.
     * 3. ASCII letters, digits and [KEPT_PUNCTUATION] are kept. Every other
     *    character becomes a space, and a run of them becomes a single space.
     * 4. The result is cut to [maxBytes] characters, trimmed, then UTF-8
     *    encoded.
     *
     * The cluster cannot render Indic or emoji glyphs. Indian street names are
     * routinely mixed-script, so step 3 is what keeps "NH-44 தென்" from turning
     * into mojibake on the dash.
     */
    internal fun sanitize(text: String, maxBytes: Int = 17): ByteArray {
        val decomposed = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFD)
        val asciiFolded = COMBINING_MARKS.replace(decomposed, "")
        // Replace each emoji/symbol code point with one 'X'.
        //
        // Upstream writes this in two steps — emoji runs become '@', and then
        // every character outside `[A-Za-z0-9 ]` becomes 'X', which includes the
        // '@' just inserted. Here the 'X' is written directly; what matters is
        // that an emoji never reaches the cluster and never silently closes the
        // gap between two words. (A run of upstream's intermediate '@' through
        // our filter would fold to a space instead, which is how a prior
        // revision of this line produced "Hi there" from "Hi 🙂 there".)
        val symbolised = EMOJI_OR_SYMBOL.replace(asciiFolded, "X")

        val filtered = buildString(symbolised.length) {
            var lastWasSpace = false
            for (ch in symbolised) {
                val ok = (ch in 'A'..'Z') || (ch in 'a'..'z') ||
                    (ch in '0'..'9') || ch in KEPT_PUNCTUATION
                when {
                    ok -> {
                        append(ch)
                        lastWasSpace = false
                    }
                    // Any other separator becomes one space, never two in a row.
                    !lastWasSpace -> {
                        append(' ')
                        lastWasSpace = true
                    }
                }
            }
        }

        // After sanitising, `filtered` is pure ASCII, so this branch and the
        // byte-accurate one below are always equivalent. It was kept because
        // the check exists in the upstream helper and a future change to the
        // character filter must not silently make the ASCII path wrong.
        val clamped = if (isAsciiPrintable(filtered)) {
            filtered.take(maxBytes)
        } else {
            truncateToBytes(filtered, maxBytes)
        }

        return clamped.replace(SPACE_RUN, " ").trim().toByteArray(Charsets.UTF_8)
    }

    /**
     * Whether [sanitize] produced something the cheap path can measure.
     *
     * Must stay in step with the character filter in [sanitize], including
     * [KEPT_PUNCTUATION] — when these two disagreed, every string containing a
     * '+' or a '-' silently fell through to the byte-accurate branch and came
     * out differently from the identical string without one. Five tests caught
     * it; the check is worth keeping only if it is kept correct.
     */
    private fun isAsciiPrintable(s: String): Boolean =
        s.all {
            (it in 'A'..'Z') || (it in 'a'..'z') || (it in '0'..'9') ||
                it == ' ' || it in KEPT_PUNCTUATION
        }

    /** Byte-accurate truncation that never splits a multibyte character. */
    private fun truncateToBytes(text: String, maxBytes: Int): String {
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < text.length) {
            // Iterate code points, not UTF-16 chars: encoding a lone
            // surrogate half yields '?' per half, mangling astral characters.
            val s = String(Character.toChars(text.codePointAt(i)))
            val size = s.toByteArray(Charsets.UTF_8).size
            // The official helper packs 17 *bytes* into a 17-character field,
            // so a multi-byte character would overrun and corrupt the
            // trailing terminator. Never exceed the budget.
            if (used + size > maxBytes) break
            sb.append(s)
            used += size
            i += s.length
        }
        return sb.toString()
    }

    private val EMOJI_OR_SYMBOL = Regex(
        "[\\p{So}\\p{Cn}" +
            "\\x{1F300}-\\x{1F6FF}" +
            "\\x{1F900}-\\x{1F9FF}" +
            "\\x{1FA70}-\\x{1FAFF}" +
            "\\x{2600}-\\x{26FF}" +
            "\\u200D]"
    )

    /**
     * One navigation text line.
     *
     * `0x5B 0x4F` (`DATA_ID_NAVIGATIONDATA1 == 79`) by default, `0x5B 0x50`
     * for the second line via [dataId]: 17 bytes of text zero-padded to fill,
     * `0xFF` terminator. **No checksum.**
     *
     * Text is passed through [sanitize]; the cluster rejects non-ASCII glyphs.
     * The frame shape is exactly [textRow] at its default width.
     */
    internal fun navigationText(text: String, dataId: Int = OutboundId.NAVIGATION_TEXT): ByteArray =
        textRow(dataId, text)

    /**
     * A row of plain text for caller ID / notifications.
     *
     * `0x5B 0x4C` (76) for row 1 and `0x5B 0x63` (99) for row 2, matching
     * `createMobileToClusterArray`. Same 17-byte sanitised payload.
     */
    fun textRow(dataId: Int, text: String, maxChars: Int = 17): ByteArray {
        val b = ByteArray(Wire.FRAME_SIZE)
        b[0] = StartId.B5.toByte()
        b[1] = dataId.toByte()
        val bytes = sanitize(text, maxChars)
        // Bound the copy by the destination, not by 17. `maxChars` above 17 used
        // to throw IndexOutOfBounds because 2 + 17 + 1 already reaches the
        // terminator at index 19.
        val n = minOf(bytes.size, b.size - 3)
        if (n > 0) bytes.copyInto(b, destinationOffset = 2, endIndex = n)
        b[Wire.END_INDEX] = Wire.END.toByte()
        return b
    }

    /**
     * [textRow] addressed by row index, as the drivers expose it: row 0 (or
     * below) is `0x5B 0x4C`, any higher row is `0x5B 0x63`.
     */
    internal fun textRowAt(row: Int, text: String): ByteArray =
        textRow(if (row <= 0) OutboundId.TEXT_ROW1 else OutboundId.TEXT_ROW2, text)

    /**
     * Rider-name frame for the cluster greeting.
     *
     * `0x5B 0x52`, 17 sanitised characters, zero-padded, `0xFF` terminator.
     * Transcribed from the official app three independent ways:
     * `BluetoothUtil.createRiderNameArray` inlines `{91, 82}` in its bytecode
     * (v2.13.0), the same builder's array-data payload in v8.14.1 reads
     * `[5B 52]`, and `NtorqMobileToCluster.sendRiderName` passes the name
     * through `createMobileToClusterArray(name, DATA_ID_52)` with
     * `DATA_ID_52 = 82` in `BluetoothConstants`.
     *
     * The sanitize path (not raw UTF-8) matches the current official builder.
     * Sent on every connect, like the official `sendInitialData`, and whenever
     * the saved name changes while connected.
     */
    internal fun riderName(name: String): ByteArray = textRow(OutboundId.RIDER_NAME, name)

    /**
     * Caller info text row: number and name.
     *
     * [state] is accepted for interface symmetry with the other drivers but
     * is **not encoded**: the Ntorq caller row is a plain text row with no
     * call-state byte, so ringing, idle and ended differ only in the text
     * sent (clearing uses a blank row, see `RideService.sendCallEnded`).
     */
    internal fun callerInfo(number: String, name: String?, state: Int = Command.CALL_RINGING): ByteArray {
        val text = if (name.isNullOrBlank()) number else "$name · $number"
        return textRow(OutboundId.CALLER, text)
    }

    // ---- big-endian helpers ----
    //
    // Every multi-byte protocol field is big-endian (the vendor DataParser, the
    // odometer, trip, RPM, ISS and the Jupiter nav control all agree). These
    // were little-endian; see navigationControl's note.

    private fun putUInt16(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v shr 8) and 0xFF).toByte()
        b[off + 1] = (v and 0xFF).toByte()
    }

    private fun putUInt24(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v shr 16) and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFF).toByte()
        b[off + 2] = (v and 0xFF).toByte()
    }
}
