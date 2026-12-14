// Maneuver pictogram IDs.
//
// Transcribed from TVS Connect v8.14.1, com.tvsm.connect.utils.ManeuverUtils
// (classes7.dex), method getShortInstruction(int).
//
// That method has two branches. The first is gated on
// `KEYS.VEHICLETYPEID == "22"`. The second, reached when the vehicle type is
// anything else, is the mapping written out here — it is therefore the
// **non-vehicle-type-22** table and, pending hardware confirmation, the best
// available candidate for the Ntorq.
//
// The Jupiter report in the parent folder documents a *different* table for the
// Jupiter (e.g. 1 = "slight left down", 13 = "left branch off straight"). This
// table is the official app's own and is preferred over the inherited one.
// See docs/NAVIGATION.md for the side-by-side.

package dev.tvsopen.protocol

/**
 * One cluster pictogram. [id] is the byte sent in the navigation control
 * packet; [label] is the official app's own string resource name, which keeps
 * the two in sync when the cluster or the app changes.
 */
internal data class Pictogram(
    val id: Int,
    val label: String,
    /** Roundabout exit bearings are angles; others are null. */
    val roundaboutExitDegrees: Int? = null,
)

object Pictograms {

    internal val ALL: List<Pictogram> = listOf(
        // --- basic turns ---
        Pictogram(0, "turn_left"),
        Pictogram(1, "sharp_left_turn"),
        Pictogram(2, "slight_left"),
        Pictogram(3, "turn_right"),
        Pictogram(4, "sharp_right_turn"),
        Pictogram(5, "slight_right"),
        Pictogram(6, "make_a_u_turn"),
        Pictogram(7, "continue_straight"),
        Pictogram(8, "destination"),

        // --- slip roads ---
        Pictogram(9, "exit_highway"),
        Pictogram(10, "enter_highway"),

        // --- junctions and forks ---
        Pictogram(11, "take_next_left"),
        Pictogram(12, "take_next_right"),
        Pictogram(13, "left_at_junction"),
        Pictogram(14, "right_at_junction"),
        Pictogram(15, "left_at_fork"),
        Pictogram(16, "right_at_fork"),
        Pictogram(17, "sharp_left_at_junciton"),
        Pictogram(18, "sharp_right_at_junciton"),
        Pictogram(19, "take_left_at_junction"),
        Pictogram(20, "take_right_at_junction"),
        Pictogram(21, "continue_straight"),   // duplicate of 7 upstream
        Pictogram(22, "continue_left"),
        Pictogram(23, "left_after_right_curve"),
        Pictogram(24, "continue_right"),
        Pictogram(25, "right_after_left_curve"),

        // --- ferries ---
        Pictogram(36, "take_ferry"),
        Pictogram(37, "leave_ferry"),

        // --- compass bearings ---
        Pictogram(50, "head_north"),
        Pictogram(51, "head_northeast"),
        Pictogram(52, "head_east"),
        Pictogram(53, "head_southeast"),
        Pictogram(54, "head_south"),
        Pictogram(55, "head_southwest"),
        Pictogram(56, "head_west"),
        Pictogram(57, "head_northwest"),

        // --- roundabout exits (India drives left, so these run clockwise) ---
        Pictogram(65, "roundabout_exit_at_45", 45),
        Pictogram(66, "roundabout_exit_at_90", 90),
        Pictogram(67, "roundabout_exit_at_135", 135),
        Pictogram(68, "roundabout_exit_at_180", 180),
        Pictogram(69, "roundabout_exit_at_225", 225),
        Pictogram(70, "roundabout_exit_at_270", 270),
        Pictogram(71, "roundabout_exit_at_315", 315),

        // --- highway (separate default branch upstream) ---
        Pictogram(34, "exit_highway"),
        Pictogram(35, "enter_highway"),
    )

    private val byId = ALL.associateBy { it.id }

    /**
     * `41` is special-cased twice upstream, ahead of the switch, and is handled
     * in *both* vehicle-type branches — evidence it is a U-turn that was later
     * given its own id.
     */
    internal val U_TURN_LEGACY = Pictogram(41, "make_a_u_turn")

    /**
     * Id to send when the maneuver is genuinely unknown.
     *
     * `continue_straight` (7) in the official table. A wrong-but-plausible arrow
     * is worse than an honest straight-on at a junction the rider has to read
     * anyway, and the text line carries the real instruction regardless.
     */
    const val STRAIGHT = 7

    internal fun forId(id: Int): Pictogram? = byId[id] ?: if (id == U_TURN_LEGACY.id) U_TURN_LEGACY else null

    fun label(id: Int): String = forId(id)?.label ?: "continue_straight"

    /** Known ids, for the calibration UI to enumerate. */
    internal val ids: List<Int> = (ALL.map { it.id } + U_TURN_LEGACY.id).distinct().sorted()
}

/**
 * Named pictogram ids, so call sites say what they send instead of a bare
 * number. One constant per entry of [Pictograms.ALL], plus the legacy U-turn.
 *
 * The catalogue stays the source of the upstream names (typos included); this
 * object only names the numbers. Where upstream reuses a name for two ids
 * (7/21, 9/34, 10/35) the later id carries its number as a suffix.
 * `PictogramIdTest` pins every constant to its number and catalogue label.
 */
object PictogramId {
    // --- basic turns ---
    const val TURN_LEFT = 0
    const val SHARP_LEFT = 1
    const val SLIGHT_LEFT = 2
    const val TURN_RIGHT = 3
    const val SHARP_RIGHT = 4
    const val SLIGHT_RIGHT = 5
    const val U_TURN = 6
    const val CONTINUE_STRAIGHT = 7
    const val DESTINATION = 8

    // --- slip roads ---
    const val EXIT_HIGHWAY = 9
    const val ENTER_HIGHWAY = 10

    // --- junctions and forks ---
    const val TAKE_NEXT_LEFT = 11
    const val TAKE_NEXT_RIGHT = 12
    const val LEFT_AT_JUNCTION = 13
    const val RIGHT_AT_JUNCTION = 14
    const val LEFT_AT_FORK = 15
    const val RIGHT_AT_FORK = 16
    const val SHARP_LEFT_AT_JUNCTION = 17
    const val SHARP_RIGHT_AT_JUNCTION = 18
    const val TAKE_LEFT_AT_JUNCTION = 19
    const val TAKE_RIGHT_AT_JUNCTION = 20
    const val CONTINUE_STRAIGHT_21 = 21
    const val CONTINUE_LEFT = 22
    const val LEFT_AFTER_RIGHT_CURVE = 23
    const val CONTINUE_RIGHT = 24
    const val RIGHT_AFTER_LEFT_CURVE = 25

    // --- highway (separate default branch upstream) ---
    const val EXIT_HIGHWAY_34 = 34
    const val ENTER_HIGHWAY_35 = 35

    // --- ferries ---
    const val TAKE_FERRY = 36
    const val LEAVE_FERRY = 37

    // --- legacy U-turn, see [Pictograms.U_TURN_LEGACY] ---
    const val U_TURN_LEGACY = 41

    // --- compass bearings ---
    const val HEAD_NORTH = 50
    const val HEAD_NORTHEAST = 51
    const val HEAD_EAST = 52
    const val HEAD_SOUTHEAST = 53
    const val HEAD_SOUTH = 54
    const val HEAD_SOUTHWEST = 55
    const val HEAD_WEST = 56
    const val HEAD_NORTHWEST = 57

    // --- roundabout exits, by exit bearing in degrees ---
    const val ROUNDABOUT_EXIT_45 = 65
    const val ROUNDABOUT_EXIT_90 = 66
    const val ROUNDABOUT_EXIT_135 = 67
    const val ROUNDABOUT_EXIT_180 = 68
    const val ROUNDABOUT_EXIT_225 = 69
    const val ROUNDABOUT_EXIT_270 = 70
    const val ROUNDABOUT_EXIT_315 = 71
}

/**
 * Text-keyword fallback.
 *
 * Cluster pictograms are a closed set that changes between model generations
 * and app releases, so a byte table alone is brittle. When a provider gives us
 * instruction text but we cannot map its icon, we resolve from the words. This
 * is the second tier of the two-tier resolution described in the Jupiter
 * report, applied per model.
 */
object ManeuverResolver {

    private val COMBINING_MARKS = Regex("\\p{Mn}+")

    private val rules: List<Pair<Regex, Int>> = listOf(
        Regex(
            "u[- ]?turn|make a u|vuelta en u|giro en u|cambio de sentido|\\bretorno\\b",
            RegexOption.IGNORE_CASE,
        ) to Pictograms.U_TURN_LEGACY.id,
        // Ordinal roundabout exits before the first-exit rule: its bare
        // "exit ... roundabout" alternative used to swallow every ordinal
        // ("Take the second exit at the roundabout" resolved to 65).
        Regex(
            "\\broundabout\\b.*\\b(?:second|2nd)\\s+exit\\b|\\b(?:second|2nd)\\s+exit\\b.*\\broundabout\\b|\\bsegunda salida\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.ROUNDABOUT_EXIT_90,
        Regex(
            "\\broundabout\\b.*\\b(?:third|3rd)\\s+exit\\b|\\b(?:third|3rd)\\s+exit\\b.*\\broundabout\\b|\\btercera salida\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.ROUNDABOUT_EXIT_135,
        Regex(
            "\\broundabout\\b.*\\b(?:fourth|4th)\\s+exit\\b|\\b(?:fourth|4th)\\s+exit\\b.*\\broundabout\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.ROUNDABOUT_EXIT_180,
        Regex(
            "\\broundabout\\b.*\\b(?:fifth|5th)\\s+exit\\b|\\b(?:fifth|5th)\\s+exit\\b.*\\broundabout\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.ROUNDABOUT_EXIT_225,
        Regex(
            "\\broundabout\\b.*\\b(?:sixth|6th)\\s+exit\\b|\\b(?:sixth|6th)\\s+exit\\b.*\\broundabout\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.ROUNDABOUT_EXIT_270,
        Regex(
            "\\broundabout\\b.*\\b(?:seventh|7th)\\s+exit\\b|\\b(?:seventh|7th)\\s+exit\\b.*\\broundabout\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.ROUNDABOUT_EXIT_315,
        Regex(
            "\\broundabout\\b.*\\b(?:first|1st)\\s+exit\\b|\\bfirst exit\\b|\\bprimera salida\\b|\\b1\\.?a? salida\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.ROUNDABOUT_EXIT_45,
        Regex(
            "\\broundabout\\b|\\brotonda\\b|\\bglorieta\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.ROUNDABOUT_EXIT_180,
        // Fork-with-side before the generic slight/left rules below: "At the
        // fork, keep left" is a fork manoeuvre (15), not a slight left (2).
        Regex(
            "\\bfork\\b.*\\bleft\\b|\\bbifurcacion\\b.*\\bizquierda\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.LEFT_AT_FORK,
        Regex(
            "\\bfork\\b.*\\bright\\b|\\bbifurcacion\\b.*\\bderecha\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.RIGHT_AT_FORK,
        Regex("\\bfork\\b|\\bbifurcacion\\b", RegexOption.IGNORE_CASE) to PictogramId.LEFT_AT_FORK,
        Regex(
            "\\bsharp left\\b|\\bmuy a la izquierda\\b|\\bgiro cerrado a la izquierda\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.SHARP_LEFT,
        Regex(
            "\\bslight left\\b|\\bkeep left\\b|\\bligeramente a la izquierda\\b|\\bmantente a la izquierda\\b|\\bcarril izquierdo\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.SLIGHT_LEFT,
        Regex(
            "\\bsharp right\\b|\\bmuy a la derecha\\b|\\bgiro cerrado a la derecha\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.SHARP_RIGHT,
        Regex(
            "\\bslight right\\b|\\bkeep right\\b|\\bligeramente a la derecha\\b|\\bmantente a la derecha\\b|\\bcarril derecho\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.SLIGHT_RIGHT,
        Regex("\\bmerge\\b.*\\bleft\\b", RegexOption.IGNORE_CASE) to PictogramId.CONTINUE_LEFT,
        Regex("\\bmerge\\b.*\\bright\\b", RegexOption.IGNORE_CASE) to PictogramId.CONTINUE_RIGHT,
        Regex("\\bmerge\\b|\\bincorporate\\b", RegexOption.IGNORE_CASE) to PictogramId.RIGHT_AT_JUNCTION,
        // Destination and exit before the generic left/right rules below:
        // "Destination is on the left" is an arrival (8), not a turn (0), and
        // "Exit on the left" is an exit (9), not a turn (0).
        Regex(
            "\\barrive|\\bdestination\\b|\\byou have arrived\\b|\\bhas llegado\\b|\\bllegaras\\b|\\bdestino\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.DESTINATION,
        Regex(
            "\\bearlier\\b|\\bexit\\b|\\btoma la salida\\b|\\bsal por\\b|\\bsalida\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.EXIT_HIGHWAY,
        Regex(
            "\\bturn left\\b|\\bleft\\b|\\bgira a la izquierda\\b|\\bizquierda\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.TURN_LEFT,
        Regex(
            "\\bturn right\\b|\\bright\\b|\\bgira a la derecha\\b|\\bderecha\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.TURN_RIGHT,
        Regex("\\bhead\\s+northeast\\b", RegexOption.IGNORE_CASE) to PictogramId.HEAD_NORTHEAST,
        Regex("\\bhead\\s+southeast\\b", RegexOption.IGNORE_CASE) to PictogramId.HEAD_SOUTHEAST,
        Regex("\\bhead\\s+southwest\\b", RegexOption.IGNORE_CASE) to PictogramId.HEAD_SOUTHWEST,
        Regex("\\bhead\\s+northwest\\b", RegexOption.IGNORE_CASE) to PictogramId.HEAD_NORTHWEST,
        Regex("\\bhead\\s+north\\b", RegexOption.IGNORE_CASE) to PictogramId.HEAD_NORTH,
        Regex("\\bhead\\s+east\\b", RegexOption.IGNORE_CASE) to PictogramId.HEAD_EAST,
        Regex("\\bhead\\s+south\\b", RegexOption.IGNORE_CASE) to PictogramId.HEAD_SOUTH,
        Regex("\\bhead\\s+west\\b", RegexOption.IGNORE_CASE) to PictogramId.HEAD_WEST,
        Regex(
            "\\bstraight\\b|\\bcontinue\\b|\\bcontinua\\b|\\bsigue recto\\b|\\brecto\\b|\\bdirigete\\b|\\bdir[ií]gete\\b",
            RegexOption.IGNORE_CASE,
        ) to PictogramId.CONTINUE_STRAIGHT,
    )

    /** Returns a pictogram id, or null when nothing matches. */
    fun fromText(text: String?): Int? {
        val raw = text?.takeIf { it.isNotBlank() } ?: return null
        val t = COMBINING_MARKS.replace(
            java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD),
            "",
        )
        for ((re, id) in rules) if (re.containsMatchIn(t)) return id
        return null
    }
}