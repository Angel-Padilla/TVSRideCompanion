package dev.tvsopen.nav

/**
 * One turn-by-turn instruction, normalised across map providers.
 */
data class NavInstruction(
    /** "Turn left", "Roundabout, exit 2", … — the maneuver. */
    val title: String,
    /** "Onto NH44" — the street. */
    val street: String,
    /** Metres to the maneuver; -1 when unknown. */
    val distanceMeters: Int,
    val etaMinutes: Int = 0,
    /** Resolved cluster pictogram id, or null when unresolved. */
    val pictogram: Int?,
    val provider: String,
) {
    /**
     * Best single line for this cluster's display.
     *
     * The maneuver first, the street second. The provider that is actually in
     * use here (`com.tvsm.connect`) posts the maneuver as the title and trip
     * metrics (`"2.32 km • 3 min • 11:40 AM ETA"`) as the text — preferring the
     * street therefore showed an ETA fragment where the turn instruction
     * belongs, on both lines at once. The Google Maps shape is the mirror:
     * its title is distance-only (`"550 m"`), so [NavParsing] leaves the
     * maneuver empty and this falls through to the street, which is the road.
     *
     * The raw instruction is compressed to short codes ([NavShortCodes]) so a
     * 10/12-character row fits far more, prefixed with an ASCII arrow for
     * glanceability, and rolled ([RollingText]) when it still overflows so the
     * tail scrolls into view instead of being clipped. [tick] advances once
     * per bridge send; pass 0 for a static snapshot.
     *
     * The 17-byte payload is still sent; the bytes beyond the row are
     * zero-padded and the `0xFF` terminator stays at index 19, because that is
     * the frame shape the cluster expects. Only the character count changed.
     */
    fun displayLine(maxChars: Int = RowChars.NTORQ, tick: Int = 0): String {
        val combined = listOf(title, street)
            .firstOrNull { it.isNotBlank() } ?: "Navigating"
        val compressed = NavShortCodes.compress(combined)
        val arrow = NavShortCodes.asciiArrow(pictogram)
        val full = if (arrow.isNotEmpty()) "$arrow $compressed" else compressed
        return RollingText.window(full, maxChars, tick)
    }

    /** Line 1: the maneuver only, with its arrow. Place names belong on line 2. */
    fun maneuverLine(maxChars: Int = RowChars.NTORQ_LINE_1, tick: Int = 0): String {
        // Maps often posts only a distance as the title. Line 1 still has to
        // say something; never fall back to the street, that belongs on line 2.
        val maneuver = title.takeIf { it.isNotBlank() } ?: "GO"
        val compressed = NavShortCodes.compress(maneuver)
        val arrow = NavShortCodes.asciiArrow(pictogram)
        val full = if (arrow.isNotEmpty()) "$arrow $compressed".trim() else compressed
        return RollingText.window(full, maxChars, tick)
    }

    /** Line 2: the place/street, with ETA and distance when known. */
    fun streetLine(maxChars: Int = RowChars.NTORQ_LINE_2, tick: Int = 0): String {
        // Fit only the place name. Applying the dictionary to the combined
        // metrics line abbreviated "Example Road" into an initial and lost the
        // street entirely on a 12-character row.
        val place = NavShortCodes.fitStreet(street, maxChars)
        val raw = listOf(
            place,
            if (etaMinutes > 0) "ETA ${etaMinutes}m" else "",
            if (distanceMeters >= 1000)
                "${distanceMeters / 1000}Km ${distanceMeters % 1000}m"
            else if (distanceMeters > 0) "${distanceMeters}m" else "",
        ).filter { it.isNotEmpty() }.joinToString(" ")
        return RollingText.window(NavShortCodes.compress(raw), maxChars, tick)
    }

    /**
     * The ETA / distance line, in TVS's own rendering.
     *
     * `10Km 700m` for multi-kilometre distances (as the manual prints it),
     * plain metres below that. Truncated to the row: without the take, a
     * `"ETA 3m 2Km 320m"` line overran the 10-character maneuver row and the
     * cluster clipped the distance off the end. Rolls like [displayLine] when
     * it still overflows.
     */
    fun metricsLine(maxChars: Int = RowChars.NTORQ_LINE_1, tick: Int = 0): String {
        val d = when {
            // -1 is NavParsing's "unknown distance" sentinel. Never ship it as
            // "-1m", and never turn it into an invented "0m" on the cluster.
            distanceMeters < 0 -> ""
            distanceMeters >= 1000 -> "${distanceMeters / 1000}Km ${distanceMeters % 1000}m"
            else -> "${distanceMeters}m"
        }
        val raw = listOf(
            if (etaMinutes > 0) "ETA ${etaMinutes}m" else "",
            d,
        ).filter { it.isNotEmpty() }.joinToString(" ")
        return RollingText.window(NavShortCodes.compress(raw), maxChars, tick)
    }
}
