// Parsing of maps-app navigation notifications.
//
// Split out of `MapsNotificationListener` for one reason: everything here is
// pure, and the bugs in it are arithmetic-shaped — a provider puts the distance
// somewhere you did not look, a unit you did not handle, a time in a format you
// did not parse. Those are exactly the bugs that survive an on-device smoke test
// because the app still *shows* something, just the wrong thing.
//
// So this is a plain object with no Android types in its signatures, and
// `NavParsingTest` pins the cases that actually occurred on hardware.
//
// The provider formats are not a spec; they were observed. Google Maps during
// live navigation on 2026-10-12:
//
//   EXTRA_TITLE     "550 m"                  <- distance, not a maneuver
//   EXTRA_TEXT      "Example Road"
//   EXTRA_SUB_TEXT  "1:58 PM"                <- arrival clock, not a duration
//
// Earlier providers are assumed, not observed: most put the distance in the
// text and a duration in the ETA slot. Both shapes are accepted because only
// one of them can be right for a given app and we cannot test the rest yet.

package dev.tvsopen.nav

import dev.tvsopen.protocol.ManeuverResolver
import java.util.Locale

/** Result of reading one navigation notification. */
data class ParsedNav(
    /** The maneuver, or empty when the provider's title was only a distance. */
    val maneuver: String,
    /** Where the provider put the instruction. */
    val street: String,
    /** Metres to the maneuver; -1 when the notification carried no distance. */
    val distanceMeters: Int,
    val etaMinutes: Int,
    val pictogram: Int?,
)

// Notification classification lives in NotificationClassifier, called from
// MapsNotificationListener. The former classify() helpers here were unused, read a
// non-existent MessagingStyle key, and their nav branch would have reintroduced
// the false positives the listener now guards against.

object NavParsing {

    /**
     * `1,000 m` is a thousands separator, `2,3 km` a decimal comma. Treat a
     * comma followed by exactly three digits (and no decimal point) as
     * thousands; everything else keeps the European decimal-comma reading.
     * Without this, "1,000 m" parsed as 1 m — a 1000x error.
     */
    private fun parseNumber(raw: String): Double? {
        val normalised = if (',' in raw && '.' !in raw &&
            raw.substringAfter(',').length == 3) {
            raw.replace(",", "")
        } else {
            raw.replace(',', '.')
        }
        return normalised.toDoubleOrNull()
    }

    /**
     * `150 m`, `1.5 km`, `850m`, `2,3 km` — providers vary on punctuation.
     *
     * The unit alternatives are **longest first, and that is load-bearing**.
     * Regex alternation is ordered and tries `m` before `mi`, so
     * `(m|km|mi|ft)` matches the `m` of `"1 mi"` and a mile is read as one
     * metre — a 1600x error that looks entirely plausible in the UI. `mi` has
     * to be attempted before `m`.
     *
     * The trailing lookahead is load-bearing for the same reason in reverse.
     * Longest-first makes `"1 min"` match `mi` — the first two letters of
     * "min" — so "Drive 1 min (450 m)" parsed as one **mile** (1609 m) and the
     * real 450 m later in the string was never reached. Observed live:
     * Google Maps arrival notifications always contain "N min", so every one
     * of them decoded to a phantom ~1609 m turn distance. A unit must not be
     * followed by another letter; genuine units end at whitespace, punctuation
     * or end of string.
     */
    private val DISTANCE_RE =
        Regex("""(\d+(?:[.,]\d+)?)\s*(km|mi|ft|m)(?![A-Za-z])""", RegexOption.IGNORE_CASE)

    /** `1 min`, `25 mins`, `1 hr`, `2 hours`, `1 h 25 min`, `2 horas`. */
    private val ETA_RE = Regex(
        """(\d+)\s*(min|mins|minute|minutes|minuto|minutos|hr|hrs|hour|hours|hora|horas|h)(?![A-Za-z])""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Arrival clock, including Spanish `Llegada: 11:53 a.m.` with narrow
     * spaces, a trailing `ETA` after the meridiem (`4:16 AM ETA`), and
     * 24-hour clocks (`23:30`, no meridiem).
     */
    private val CLOCK_RE = Regex(
        """^\s*(?:(?:Llegada|ETA)\s*:?\s*)?(\d{1,2}):(\d{2})(?:[\s\u00A0\u202F]*([AaPp])\.?[Mm]\.?)?(?:\s+ETA)?\s*$""",
        RegexOption.IGNORE_CASE,
    )

    /** Remaining distance from a ProgressStyle notification, when no unit text exists. */
    fun distanceFromProgress(progress: Int, progressMax: Int): Int {
        if (progress < 0 || progressMax <= 0) return -1
        return (progressMax - progress).coerceAtLeast(0)
    }

    /**
     * Parse the four notification string fields.
     *
     * [title] is searched for a distance as well as [text] and [bigText],
     * because Google Maps puts it there and nowhere else — searching only the
     * text meant `distanceMeters` stayed -1 for an entire journey.
     */
    fun parse(
        title: String,
        text: String,
        bigText: String,
        subText: String,
        nowMinutes: Int = nowMinutes(),
        progress: Int = -1,
        progressMax: Int = -1,
    ): ParsedNav {
        val distance = extractDistance(title, text, bigText, subText)
            .takeIf { it >= 0 }
            ?: distanceFromProgress(progress, progressMax)
        // The TVS provider puts trip metrics ("2.32 km • 3 min • 11:40 AM
        // ETA") in `text` and the street inside the title maneuver. Taking
        // the metrics as the street garbled line 2 ("2 32 km 3 mi...") and
        // reset its rolling tick on every repost, because the remaining-
        // distance digits change constantly. A metrics-shaped field is not
        // a street; skip it and let the line carry ETA/distance only.
        val street = listOf(text, bigText, subText)
            .firstOrNull { it.isNotBlank() && !isTripMetrics(it) }
            .orEmpty()
        // Having found the distance in the title, do not then display the title
        // as the maneuver: "550 m" is not an instruction.
        val maneuver = title.trim().takeUnless { isDistanceOnly(it) }.orEmpty()
        return ParsedNav(
            maneuver = maneuver,
            street = street,
            distanceMeters = distance,
            etaMinutes = extractEtaMinutesAt(nowMinutes, subText, bigText, text, title),
            // Tier 2 resolution: the cluster icon table is closed, so fall back
            // to the words when the provider gives us no usable icon.
            // Prefer the maneuver: an arrival-clock sub-text must not override
            // the live turn with a destination pictogram.
            pictogram = ManeuverResolver.fromText(maneuver)
                ?: ManeuverResolver.fromText(street),
        )
    }

    fun extractDistance(vararg texts: String?): Int {
        for (t in texts) {
            if (t.isNullOrBlank()) continue
            val m = DISTANCE_RE.find(t) ?: continue
            val value = parseNumber(m.groupValues[1]) ?: continue
            return when (m.groupValues[2].lowercase(Locale.ROOT)) {
                "km" -> (value * 1000).toInt()
                "mi" -> (value * 1609).toInt()
                "ft" -> (value * 0.3048).toInt()
                else -> value.toInt()
            }
        }
        return -1
    }

    /**
     * [nowMinutes] has to be a parameter of the implementation rather than a
     * defaulted one on this signature: Kotlin only permits a default *after* a
     * `vararg` when it is passed by name, and the call site here is a spread of
     * provider fields. So the public entry point reads the clock and delegates.
     */
    fun extractEtaMinutes(vararg texts: String?): Int = extractEtaMinutesAt(nowMinutes(), *texts)

    /**
     * Duration first, then a wall-clock arrival time.
     *
     * The order matters: a notification carrying both is a duration, and
     * reinterpreting "25 min" as a clock would be nonsense.
     */
    fun extractEtaMinutesAt(nowMinutes: Int, vararg texts: String?): Int {
        for (t in texts) {
            if (t.isNullOrBlank()) continue

            // Every unit in the string is summed, not just the first match.
            // Google Maps writes the ETA as "6 hr 22 min · 302 km · 4:16 AM
            // ETA"; `find` stopped at "6 hr" and reported 6 h, dropping 22 min
            // off every long trip. A nav ETA is one duration written across
            // several units, so the units add up rather than compete.
            val total = ETA_RE.findAll(t)
                .mapNotNull { m ->
                    val n = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                    when (m.groupValues[2].lowercase(Locale.ROOT)) {
                        "hr", "hrs", "hour", "hours", "hora", "horas", "h" -> n * 60
                        else -> n
                    }
                }
                .sum()
            if (total > 0) return total

            val clock = minutesUntilClock(t, nowMinutes)
            if (clock >= 0) return clock
        }
        return 0
    }

    /**
     * True when [s] is a whole trip-metrics string (`2.32 km • 3 min •
     * 11:40 AM ETA`) rather than a street name: it starts with a digit and
     * carries both an ETA marker and a distance or duration unit. Street
     * names that happen to start with a number ("5th Avenue") have no ETA
     * marker and stay streets.
     */
    fun isTripMetrics(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty() || !t[0].isDigit()) return false
        if (!t.contains("ETA", ignoreCase = true)) return false
        return DISTANCE_RE.containsMatchIn(t) || ETA_RE.containsMatchIn(t)
    }

    /**
     * True when the string is nothing *but* a distance, e.g. `550 m`.
     *
     * Both ends are checked, and that is the point. `find` alone is not enough:
     * in `"turn right in 550 m"` the match also ends at the final character, so
     * an end-anchored test would classify a genuine instruction as a distance
     * and discard the maneuver. Requiring index 0 as well is what separates
     * them.
     */
    fun isDistanceOnly(s: String): Boolean {
        val t = s.trim()
        if (t.isEmpty()) return true
        val m = DISTANCE_RE.find(t) ?: return false
        return m.range.first == 0 && m.range.last == t.lastIndex
    }

    /**
     * Minutes until a wall-clock arrival time, or -1 if this is not one.
     *
     * Rolls over at midnight rather than going negative. [nowMinutes] is a
     * parameter, not a call to the clock, so this is testable and does not
     * silently change answer depending on when the suite runs.
     */
    fun minutesUntilClock(clock: String, nowMinutes: Int): Int {
        val m = CLOCK_RE.find(clock) ?: return -1
        var hour = m.groupValues[1].toIntOrNull() ?: return -1
        val minute = m.groupValues[2].toIntOrNull() ?: return -1
        val meridiem = m.groupValues[3]
        if (meridiem.equals("p", ignoreCase = true) && hour < 12) hour += 12
        if (meridiem.equals("a", ignoreCase = true) && hour == 12) hour = 0
        if (hour > 23 || minute > 59) return -1
        val delta = hour * 60 + minute - nowMinutes
        return if (delta < 0) delta + 24 * 60 else delta
    }

    private fun nowMinutes(): Int {
        val c = java.util.Calendar.getInstance()
        return c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE)
    }
}
