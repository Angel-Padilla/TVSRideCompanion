// The keepalive, rebuilt from the official app rather than from a report.
//
// The wrong-clock bug was here. `mobileData()` wrote zeros at [6..9] and
// [12..14], where the official `0x4A` carries hour, minute, second, AM/PM and
// the date. A cluster that gets a keepalive every two seconds containing a zero
// clock has no reason to keep its own — so it drifted, and the dash showed the
// wrong time. Nothing looked broken: the link was up, telemetry was live, and
// the app was "working".
//
// The layout below is transcribed from `U399DataSenderToCluster.sendMobileData`
// in com.tvsm.connect 2.13.0 (the same package the newer APK ships as), read
// from the concatenated byte arrays in source order:
//
//   bArr {0x5B, 0x4A}
//   bArr3    signal+battery, two decimal digits packed via hex2decimal
//   bArr4[0] call state, posted asynchronously
//   bArr5    {0}
//   bArr6    {2}
//   bArr8    HOUR      Calendar.HOUR, "0" becomes "12"
//   bArr9    MINUTE    Calendar.MINUTE
//   bArr10   SECOND    Calendar.SECOND
//   bArr11   AM/PM     Calendar.AM_PM == 0 ? 0 : 1
//   bArr7    missed calls
//   bArr12   {0}
//   date     DAY_OF_MONTH, MONTH+1, YEAR mod 100
//   {0, 0, 0, 0}
//   bArr2    {0xFF}
//
// Two details worth stating because they are easy to get wrong and invisible
// afterwards:
//
// 1. **Hour is 12-hour, and midnight is 12, not 0.** `Calendar.HOUR` already
//    returns 0-11; the official code rewrites a literal "0" to "12" and
//    zero-pads single digits before parsing. Sending `HOUR_OF_DAY` here would
//    put 19 on a cluster expecting 7.
// 2. **No checksum.** Byte 18 is zero. The enriched layout inherited from the
//    third-party Jupiter report wrote a checksum there; the official builder does
//    not, so a checksum byte is very likely what a cluster reads as a corrupt
//    keepalive.

package dev.tvsopen.protocol

import java.util.Calendar

/** The `0x5B 0x4A` keepalive, laid out as the official app builds it. */
internal object Keepalive {

    /**
     * Pack signal and battery into one byte, the way `hex2decimal` does.
     *
     * Upstream concatenates the two as decimal *strings* and parses the pair as
     * hex — `signal=3, battery=4` becomes `"34"` then `0x34`. That is why this is
     * nibble arithmetic rather than `(signal shl 4) or battery`: identical
     * result, but the upstream route explains the value and needs no separate
     * justification.
     */
    private fun packSignalBattery(signalBars: Int, batteryBars: Int): Byte {
        val digits = "${signalBars.coerceIn(0, 9)}${batteryBars.coerceIn(0, 9)}"
        // Two hex characters by construction, so this cannot throw for the
        // ranges above; guarded anyway because a future caller might widen them.
        return runCatching { Integer.parseInt(digits, 16).toByte() }.getOrDefault(0)
    }

    /**
     * 12-hour clock as the cluster expects it.
     *
     * `Calendar.HOUR` gives 0..11. Upstream rewrites "0" to "12" so the dash
     * reads 12 rather than 0 at midnight and midnight-noon.
     */
    private fun hour12(cal: Calendar): Int {
        val hour = cal.get(Calendar.HOUR)
        return if (hour == 0) 12 else hour
    }

    /** Build one keepalive from [state]. */
    fun build(
        state: DashState,
        missedCalls: Int = 0,
        /**
         * Overspeed-alert limit in km/h at byte 3. Jupiter's official sender
         * writes 120 by default (70 for Zest); the Ntorq sender leaves it zero
         * unless the rider configured an alert, so the default here stays 0.
         */
        overspeedLimitKph: Int = 0,
        /**
         * Ambient temperature at byte 4 as `value + 40`. Null leaves the byte
         * zero, which is what our Ntorq transcription of the official builder
         * contains; the Jupiter sender puts the ambient temperature (or 0 C,
         * i.e. 40, when unknown) there.
         */
        ambientTempC: Int? = null,
        /**
         * Byte 5. The Ntorq (U399) sender writes 2; the Jupiter sender
         * writes 0 there.
         */
        byte5: Int = 2,
        /**
         * Byte 11 network type. Null leaves the byte zero (the Ntorq
         * transcription); the Jupiter sender carries [DashState.networkCode].
         */
        networkCode: Int? = null,
        /**
         * Byte 4 value used when [ambientTempC] is null. The Jupiter sender
         * writes 40 (0 °C + 40) for "unknown"; the Ntorq builder writes 0.
         */
        ambientUnknownByte: Int = 0,
        /** Injectable for tests; defaults to the device's current time. */
        calendar: Calendar = Calendar.getInstance(),
    ): ByteArray {
        val b = ByteArray(Wire.FRAME_SIZE)
        b[0] = StartId.B5.toByte()
        b[1] = OutboundId.MOBILE_DATA.toByte()

        b[2] = packSignalBattery(state.signalBars, state.batteryBars)
        b[3] = overspeedLimitKph.coerceIn(0, 255).toByte()

        b[4] = ambientTempC?.let { (it.coerceIn(-40, 215) + 40).toByte() }
            ?: ambientUnknownByte.coerceIn(0, 255).toByte()
        b[5] = byte5.coerceIn(0, 255).toByte()

        // The clock. This block is the entire point of the rewrite.
        b[6] = hour12(calendar).toByte()
        b[7] = calendar.get(Calendar.MINUTE).toByte()
        b[8] = calendar.get(Calendar.SECOND).toByte()
        b[9] = if (calendar.get(Calendar.AM_PM) == Calendar.AM) 0 else 1

        b[10] = missedCalls.coerceIn(0, 255).toByte()
        b[11] = (networkCode ?: 0).coerceIn(0, 255).toByte()

        b[12] = calendar.get(Calendar.DAY_OF_MONTH).toByte()
        b[13] = (calendar.get(Calendar.MONTH) + 1).toByte()
        // YEAR mod 100, by string: upstream takes substring(2) of the 4-digit
        // year, so 2026 -> 26. Modulo gives the same answer without allocating.
        b[14] = (calendar.get(Calendar.YEAR) % 100).toByte()

        // [15..16] stay zero. [17] is the find-my-scooter flag: one for the
        // handful of packets after the rider taps the button, which is what the
        // cluster uses to flash the indicators and beep. It was never written,
        // so the find-my feature sent ordinary keepalives and did nothing.
        b[17] = if (state.findMyScooter) 1 else 0
        // [18] stays zero. Notably NOT a checksum — see the file comment.
        b[Wire.END_INDEX] = Wire.END.toByte()
        return b
    }

    /**
     * Build the U368 (`Ronin 225`) `5B 4A` phone-status / clock heartbeat,
     * transcribed from `U368SendDataToCluster.sendMobileData` (TVS Connect
     * LATAM 4.5.0) and corroborated byte-for-byte against the parked BLE snoop
     * trace (`5B 4A 43 78 00 00 11 30 14 11 00 00 0E 0C 1A 00 00 00 00 FF`).
     */
    fun buildU368(
        state: DashState,
        calendar: Calendar = Calendar.getInstance(),
    ): ByteArray {
        val b = ByteArray(Wire.FRAME_SIZE)
        b[0] = StartId.B5.toByte()
        b[1] = OutboundId.MOBILE_DATA.toByte()
        b[2] = packSignalBattery(
            state.signalBars.coerceIn(0, U368_BAR_MAX),
            state.batteryBars.coerceIn(0, U368_BAR_MAX),
        )
        b[3] = U368_DEFAULT_OVERSPEED_KPH.toByte()
        b[6] = (if (state.is24Hour) calendar.get(Calendar.HOUR_OF_DAY) else hour12(calendar)).toByte()
        b[7] = calendar.get(Calendar.MINUTE).toByte()
        b[8] = calendar.get(Calendar.SECOND).toByte()
        b[9] = u368MeridiemByte(calendar, state.is24Hour).toByte()
        b[12] = calendar.get(Calendar.DAY_OF_MONTH).toByte()
        b[13] = (calendar.get(Calendar.MONTH) + 1).toByte()
        b[14] = (calendar.get(Calendar.YEAR) % 100).toByte()
        // Bytes 4..5, 10..11, 15..18 stay zero (no outbound checksum on U368).
        b[Wire.END_INDEX] = Wire.END.toByte()
        return b
    }

    private fun u368MeridiemByte(calendar: Calendar, is24Hour: Boolean): Int {
        val pm = calendar.get(Calendar.AM_PM) != Calendar.AM
        return when {
            is24Hour && pm -> U368_24H_PM
            is24Hour -> U368_24H_AM
            pm -> 1
            else -> 0
        }
    }

    private const val U368_BAR_MAX = 4
    private const val U368_DEFAULT_OVERSPEED_KPH = 120
    private const val U368_24H_AM = 0x10
    private const val U368_24H_PM = 0x11
}
