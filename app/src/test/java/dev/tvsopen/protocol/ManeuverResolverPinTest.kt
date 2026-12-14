// Characterisation tests for ManeuverResolver's rule table and the Pictograms
// lookup (Pictogram.kt).
//
// One row per rule, in rule order, with at least one phrase per alternative
// that matters, then the ordering cases: phrases that match more than one rule
// and so pin which rule is consulted first. Expected ids are literals read off
// the rule table. Several results are plainly not what a rider would want;
// they are pinned as they are, and each such case says so.
//
// Accented input is written with \u escapes so nothing depends on how this
// file is encoded.

package dev.tvsopen.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManeuverResolverPinTest {

    private fun check(cases: List<Pair<String, Int?>>) {
        for ((phrase, expected) in cases) {
            assertEquals("\"$phrase\"", expected, ManeuverResolver.fromText(phrase))
        }
    }

    // ---- one test per rule, in table order -------------------------------

    @Test
    fun `rule 1 - u-turn is 41`() = check(
        listOf(
            "Make a U-turn" to 41,
            "Make a u turn" to 41,
            "uturn ahead" to 41,
            "Make a U" to 41,
            "Da la vuelta en U" to 41,
            "Giro en U" to 41,
            "Cambio de sentido" to 41,
            "Retorno" to 41,
        ),
    )

    @Test
    fun `rule 2 - second roundabout exit is 66`() = check(
        listOf(
            "At the roundabout, take the second exit" to 66,
            "At the roundabout, take the 2nd exit" to 66,
            "Take the 2nd exit at the roundabout" to 66,
            "Toma la segunda salida" to 66,
        ),
    )

    @Test
    fun `rule 3 - third roundabout exit is 67`() = check(
        listOf(
            "At the roundabout, take the third exit" to 67,
            "Take the 3rd exit at the roundabout" to 67,
            "Toma la tercera salida" to 67,
        ),
    )

    @Test
    fun `rule 4 - fourth roundabout exit is 68`() = check(
        listOf(
            "Roundabout, 4th exit" to 68,
            "Take the fourth exit at the roundabout" to 68,
        ),
    )

    @Test
    fun `rule 5 - fifth roundabout exit is 69`() = check(
        listOf(
            "Roundabout, 5th exit" to 69,
            "Take the fifth exit at the roundabout" to 69,
        ),
    )

    @Test
    fun `rule 6 - sixth roundabout exit is 70`() = check(
        listOf(
            "Roundabout, 6th exit" to 70,
            "Take the sixth exit at the roundabout" to 70,
        ),
    )

    @Test
    fun `rule 7 - seventh roundabout exit is 71`() = check(
        listOf(
            "Roundabout, 7th exit" to 71,
            "Take the seventh exit at the roundabout" to 71,
        ),
    )

    @Test
    fun `rule 8 - first exit is 65`() = check(
        listOf(
            "At the roundabout, take the first exit" to 65,
            "At the roundabout, take the 1st exit" to 65,
            "Take the first exit" to 65,              // no roundabout needed
            "Toma la primera salida" to 65,
            "Toma la 1a salida" to 65,
            "Toma la 1.a salida" to 65,
            "Toma la 1 salida" to 65,
        ),
    )

    @Test
    fun `rule 9 - a bare roundabout is 68`() = check(
        listOf(
            "Enter the roundabout" to 68,
            "En la rotonda" to 68,
            "Entra en la glorieta" to 68,
        ),
    )

    @Test
    fun `rule 10 - fork then left is 15`() = check(
        listOf(
            "At the fork, go left" to 15,
            "En la bifurcaci\u00F3n, a la izquierda" to 15,
        ),
    )

    @Test
    fun `rule 11 - fork then right is 16`() = check(
        listOf(
            "At the fork, go right" to 16,
            "En la bifurcaci\u00F3n, a la derecha" to 16,
        ),
    )

    @Test
    fun `rule 12 - a bare fork is 15`() = check(
        listOf(
            "Take the fork" to 15,
            "Toma la bifurcacion" to 15,
        ),
    )

    @Test
    fun `rule 13 - sharp left is 1`() = check(
        listOf(
            "Sharp left onto MG Rd" to 1,
            "Gira muy a la izquierda" to 1,
            "Giro cerrado a la izquierda" to 1,
        ),
    )

    @Test
    fun `rule 14 - slight or keep left is 2`() = check(
        listOf(
            "Slight left" to 2,
            "Keep left" to 2,
            "Gira ligeramente a la izquierda" to 2,
            "Mantente a la izquierda" to 2,
            "Usa el carril izquierdo" to 2,
        ),
    )

    @Test
    fun `rule 15 - sharp right is 4`() = check(
        listOf(
            "Sharp right onto MG Rd" to 4,
            "Gira muy a la derecha" to 4,
            "Giro cerrado a la derecha" to 4,
        ),
    )

    @Test
    fun `rule 16 - slight or keep right is 5`() = check(
        listOf(
            "Slight right" to 5,
            "Keep right" to 5,
            "Gira ligeramente a la derecha" to 5,
            "Mantente a la derecha" to 5,
            "Usa el carril derecho" to 5,
        ),
    )

    @Test
    fun `rule 17 - merge then left is 22`() = check(
        listOf("Merge to the left lane" to 22),
    )

    @Test
    fun `rule 18 - merge then right is 24`() = check(
        listOf("Merge to the right lane" to 24),
    )

    @Test
    fun `rule 19 - a bare merge is 14, the right-at-junction pictogram`() {
        // Pins existing behaviour: 14 is labelled right_at_junction.
        check(
            listOf(
                "Merge" to 14,
                "Incorporate onto the highway" to 14,
            ),
        )
        assertEquals("right_at_junction", Pictograms.label(14))
    }

    @Test
    fun `rule 20 - arrival is 8`() = check(
        listOf(
            "Arrive at MG Road" to 8,
            "You will arrive shortly" to 8,
            "You have arrived" to 8,
            "Arriving soon" to null,                  // "arrive" is a literal prefix; "arriving" lacks the e
            "Your destination is ahead" to 8,
            "Has llegado" to 8,
            "Llegar\u00E1s en 5 minutos" to 8,
            "Tu destino" to 8,
        ),
    )

    @Test
    fun `rule 21 - exit is 9`() = check(
        listOf(
            "Take the exit" to 9,
            "Exit 12B" to 9,
            "Toma la salida 4" to 9,
            "Sal por la A-6" to 9,
            "Salida 23" to 9,
            "earlier" to 9,
        ),
    )

    @Test
    fun `rule 22 - left is 0`() = check(
        listOf(
            "Turn left" to 0,
            "TURN LEFT" to 0,
            "Left onto MG Rd" to 0,
            "Gira a la izquierda" to 0,
            "A la izquierda" to 0,
        ),
    )

    @Test
    fun `rule 23 - right is 3`() = check(
        listOf(
            "Turn right" to 3,
            "Right onto MG Rd" to 3,
            "Gira a la derecha" to 3,
            "A la derecha" to 3,
        ),
    )

    @Test
    fun `rules 24 to 31 - compass headings`() = check(
        listOf(
            "Head northeast" to 51,
            "Head southeast" to 53,
            "Head southwest" to 55,
            "Head northwest" to 57,
            "Head north" to 50,
            "Head east" to 52,
            "Head south" to 54,
            "Head west" to 56,
            "head  north toward MG Rd" to 50,         // \s+ allows a double space
        ),
    )

    @Test
    fun `rule 32 - straight and continue are 7`() = check(
        listOf(
            "Go straight" to 7,
            "Continue" to 7,
            "Continue onto MG Rd" to 7,
            "Contin\u00FAa por la calle" to 7,
            "Sigue recto" to 7,
            "Todo recto" to 7,
            "Dir\u00EDgete al norte" to 7,
            "Dirigete al norte" to 7,
        ),
    )

    @Test
    fun `no rule matches`() = check(
        listOf(
            "Proceed to the route" to null,
            "MG Road" to null,
            "north" to null,                          // a heading needs "head"
            "Heading north" to null,                  // and "heading" is not "head"
            "Brighton Road" to null,                  // "right" needs a word boundary
        ),
    )

    @Test
    fun `null, empty and blank resolve to null`() {
        assertNull(ManeuverResolver.fromText(null))
        assertNull(ManeuverResolver.fromText(""))
        assertNull(ManeuverResolver.fromText("   "))
    }

    // ---- ordering: phrases that match more than one rule -----------------

    @Test
    fun `Head north on Exit Rd resolves to exit, not to the heading`() {
        // Pins existing behaviour: the exit rule (9) is consulted before the
        // compass rules, so a street named Exit wins over "head north" (50).
        assertEquals(9, ManeuverResolver.fromText("Head north on Exit Rd"))
    }

    @Test
    fun `Merge onto NH 66 resolves to the bare merge id 14`() {
        assertEquals(14, ManeuverResolver.fromText("Merge onto NH 66"))
    }

    @Test
    fun `any phrase containing the word earlier resolves to exit`() {
        // Pins existing behaviour: "earlier" is an alternative of the exit
        // rule, which sits above left, right, headings and straight.
        check(
            listOf(
                "Turn left earlier" to 9,
                "You will arrive 5 min earlier" to 8,   // arrival still outranks it
                "This route is 5 min earlier" to 9,
                "Continue straight, 2 min earlier" to 9,
                "Head west, earlier than planned" to 9,
                "Keep left, earlier" to 2,              // keep-left outranks it
            ),
        )
    }

    @Test
    fun `you turn reads as a u-turn`() {
        // Pins existing behaviour: the u-turn pattern has no word boundary, so
        // the "u turn" inside "you turn" matches and wins over left / right.
        check(
            listOf(
                "Then you turn left" to 41,
                "You turn right at the signal" to 41,
            ),
        )
    }

    @Test
    fun `1st exit phrased exit-first falls through to the generic roundabout`() {
        // Pins existing behaviour: rule 8 accepts "1st exit" only after the
        // word roundabout, and accepts the bare word "first exit" anywhere.
        // So the digit form with the exit first is 68, the word form 65.
        check(
            listOf(
                "Take the 1st exit at the roundabout" to 68,
                "Take the first exit at the roundabout" to 65,
                "At the roundabout, take the 1st exit" to 65,
            ),
        )
    }

    @Test
    fun `side named before the fork resolves to the left-fork id either way`() {
        // Pins existing behaviour: the fork-side rules need the side after the
        // word fork. With the side first, the bare fork rule answers 15 even
        // for "keep right".
        check(
            listOf(
                "Keep right at the fork" to 15,
                "Keep left at the fork" to 15,
                "At the fork, keep right" to 16,
            ),
        )
    }

    @Test
    fun `street names containing a keyword hijack the instruction`() {
        // Pins existing behaviour: rules match anywhere in the text.
        check(
            listOf(
                "Turn right onto Fork Rd" to 15,
                "Continue onto Roundabout Rd" to 68,
                "Turn left onto Destination Dr" to 8,
                "Head south on Left Bank Rd" to 0,
                "Continue on Straight St then turn right" to 3,
            ),
        )
    }

    @Test
    fun `roundabout outranks every turn and merge rule`() = check(
        listOf(
            "Slight left at the roundabout" to 68,
            "Turn right at the roundabout" to 68,
            "Merge left after the roundabout" to 68,
            "Make a U-turn at the roundabout" to 41,    // only the u-turn rule is above it
        ),
    )

    @Test
    fun `sharp and slight outrank merge, arrival, exit and the plain turn`() = check(
        listOf(
            "Sharp left then turn right" to 1,
            "Slight right to merge" to 5,
            "Keep left to take the exit" to 2,
            "Keep right, destination ahead" to 5,
        ),
    )

    @Test
    fun `arrival outranks exit, which outranks left, which outranks right`() = check(
        listOf(
            "Take exit 12 toward Destination Mall" to 8,
            "Destination will be on the right" to 8,
            "Exit on the right" to 9,
            "Turn left then turn right" to 0,
            "Turn right then turn left" to 0,           // left is checked first, whatever the word order
        ),
    )

    @Test
    fun `two ordinals in one phrase take the lower-numbered rule`() = check(
        listOf(
            "At the roundabout, take the third exit, not the second exit" to 66,
        ),
    )

    @Test
    fun `left and right outrank headings and straight`() = check(
        listOf(
            "Head northeast then turn left" to 0,
            "Continue straight then right" to 3,
            "Head north then continue" to 50,
        ),
    )

    // ---- Pictograms -------------------------------------------------------

    @Test
    fun `known pictogram ids are exactly these 46`() {
        assertEquals(
            listOf(
                0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19,
                20, 21, 22, 23, 24, 25, 34, 35, 36, 37, 41, 50, 51, 52, 53, 54, 55, 56, 57,
                65, 66, 67, 68, 69, 70, 71,
            ),
            Pictograms.ids,
        )
        assertEquals(45, Pictograms.ALL.size)
    }

    @Test
    fun `labels for the ids the resolver can return`() {
        assertEquals("make_a_u_turn", Pictograms.label(41))
        assertEquals("make_a_u_turn", Pictograms.label(6))
        assertEquals("turn_left", Pictograms.label(0))
        assertEquals("sharp_left_turn", Pictograms.label(1))
        assertEquals("slight_left", Pictograms.label(2))
        assertEquals("turn_right", Pictograms.label(3))
        assertEquals("sharp_right_turn", Pictograms.label(4))
        assertEquals("slight_right", Pictograms.label(5))
        assertEquals("continue_straight", Pictograms.label(7))
        assertEquals("destination", Pictograms.label(8))
        assertEquals("exit_highway", Pictograms.label(9))
        assertEquals("left_at_fork", Pictograms.label(15))
        assertEquals("right_at_fork", Pictograms.label(16))
        assertEquals("continue_left", Pictograms.label(22))
        assertEquals("continue_right", Pictograms.label(24))
        assertEquals("head_north", Pictograms.label(50))
        assertEquals("head_northwest", Pictograms.label(57))
        assertEquals("roundabout_exit_at_45", Pictograms.label(65))
        assertEquals("roundabout_exit_at_180", Pictograms.label(68))
        assertEquals("roundabout_exit_at_315", Pictograms.label(71))
    }

    @Test
    fun `duplicate labels and the upstream spelling are kept`() {
        // Pins existing behaviour: 7 and 21 share a label, 9/34 and 10/35
        // share labels, and "junciton" is the upstream resource spelling.
        assertEquals("continue_straight", Pictograms.label(21))
        assertEquals("exit_highway", Pictograms.label(34))
        assertEquals("enter_highway", Pictograms.label(10))
        assertEquals("enter_highway", Pictograms.label(35))
        assertEquals("sharp_left_at_junciton", Pictograms.label(17))
        assertEquals("sharp_right_at_junciton", Pictograms.label(18))
    }

    @Test
    fun `forId covers the legacy u-turn and is null for gaps`() {
        assertEquals(Pictogram(41, "make_a_u_turn"), Pictograms.forId(41))
        assertEquals(Pictogram(66, "roundabout_exit_at_90", 90), Pictograms.forId(66))
        assertEquals(Pictogram(0, "turn_left", null), Pictograms.forId(0))
        assertNull(Pictograms.forId(26))
        assertNull(Pictograms.forId(40))
        assertNull(Pictograms.forId(-1))
        assertNull(Pictograms.forId(255))
        assertEquals(7, Pictograms.STRAIGHT)
    }
}
