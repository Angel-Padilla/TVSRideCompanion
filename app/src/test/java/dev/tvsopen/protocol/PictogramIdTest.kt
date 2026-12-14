package dev.tvsopen.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

// Pins every PictogramId constant to its wire number and to the catalogue
// label for that number. The numbers are literals on purpose: the constants
// replaced bare numbers at the call sites, and this is what proves each name
// still means the byte it replaced.
class PictogramIdTest {

    private val pins: List<Triple<Int, Int, String>> = listOf(
        Triple(PictogramId.TURN_LEFT, 0, "turn_left"),
        Triple(PictogramId.SHARP_LEFT, 1, "sharp_left_turn"),
        Triple(PictogramId.SLIGHT_LEFT, 2, "slight_left"),
        Triple(PictogramId.TURN_RIGHT, 3, "turn_right"),
        Triple(PictogramId.SHARP_RIGHT, 4, "sharp_right_turn"),
        Triple(PictogramId.SLIGHT_RIGHT, 5, "slight_right"),
        Triple(PictogramId.U_TURN, 6, "make_a_u_turn"),
        Triple(PictogramId.CONTINUE_STRAIGHT, 7, "continue_straight"),
        Triple(PictogramId.DESTINATION, 8, "destination"),
        Triple(PictogramId.EXIT_HIGHWAY, 9, "exit_highway"),
        Triple(PictogramId.ENTER_HIGHWAY, 10, "enter_highway"),
        Triple(PictogramId.TAKE_NEXT_LEFT, 11, "take_next_left"),
        Triple(PictogramId.TAKE_NEXT_RIGHT, 12, "take_next_right"),
        Triple(PictogramId.LEFT_AT_JUNCTION, 13, "left_at_junction"),
        Triple(PictogramId.RIGHT_AT_JUNCTION, 14, "right_at_junction"),
        Triple(PictogramId.LEFT_AT_FORK, 15, "left_at_fork"),
        Triple(PictogramId.RIGHT_AT_FORK, 16, "right_at_fork"),
        Triple(PictogramId.SHARP_LEFT_AT_JUNCTION, 17, "sharp_left_at_junciton"),
        Triple(PictogramId.SHARP_RIGHT_AT_JUNCTION, 18, "sharp_right_at_junciton"),
        Triple(PictogramId.TAKE_LEFT_AT_JUNCTION, 19, "take_left_at_junction"),
        Triple(PictogramId.TAKE_RIGHT_AT_JUNCTION, 20, "take_right_at_junction"),
        Triple(PictogramId.CONTINUE_STRAIGHT_21, 21, "continue_straight"),
        Triple(PictogramId.CONTINUE_LEFT, 22, "continue_left"),
        Triple(PictogramId.LEFT_AFTER_RIGHT_CURVE, 23, "left_after_right_curve"),
        Triple(PictogramId.CONTINUE_RIGHT, 24, "continue_right"),
        Triple(PictogramId.RIGHT_AFTER_LEFT_CURVE, 25, "right_after_left_curve"),
        Triple(PictogramId.EXIT_HIGHWAY_34, 34, "exit_highway"),
        Triple(PictogramId.ENTER_HIGHWAY_35, 35, "enter_highway"),
        Triple(PictogramId.TAKE_FERRY, 36, "take_ferry"),
        Triple(PictogramId.LEAVE_FERRY, 37, "leave_ferry"),
        Triple(PictogramId.U_TURN_LEGACY, 41, "make_a_u_turn"),
        Triple(PictogramId.HEAD_NORTH, 50, "head_north"),
        Triple(PictogramId.HEAD_NORTHEAST, 51, "head_northeast"),
        Triple(PictogramId.HEAD_EAST, 52, "head_east"),
        Triple(PictogramId.HEAD_SOUTHEAST, 53, "head_southeast"),
        Triple(PictogramId.HEAD_SOUTH, 54, "head_south"),
        Triple(PictogramId.HEAD_SOUTHWEST, 55, "head_southwest"),
        Triple(PictogramId.HEAD_WEST, 56, "head_west"),
        Triple(PictogramId.HEAD_NORTHWEST, 57, "head_northwest"),
        Triple(PictogramId.ROUNDABOUT_EXIT_45, 65, "roundabout_exit_at_45"),
        Triple(PictogramId.ROUNDABOUT_EXIT_90, 66, "roundabout_exit_at_90"),
        Triple(PictogramId.ROUNDABOUT_EXIT_135, 67, "roundabout_exit_at_135"),
        Triple(PictogramId.ROUNDABOUT_EXIT_180, 68, "roundabout_exit_at_180"),
        Triple(PictogramId.ROUNDABOUT_EXIT_225, 69, "roundabout_exit_at_225"),
        Triple(PictogramId.ROUNDABOUT_EXIT_270, 70, "roundabout_exit_at_270"),
        Triple(PictogramId.ROUNDABOUT_EXIT_315, 71, "roundabout_exit_at_315"),
    )

    @Test
    fun `every constant is the number it replaced`() {
        for ((constant, number, _) in pins) assertEquals(number, constant)
    }

    @Test
    fun `every constant names its catalogue entry`() {
        for ((constant, _, label) in pins) assertEquals(label, Pictograms.forId(constant)?.label)
    }

    @Test
    fun `constants cover the whole catalogue and nothing else`() {
        assertEquals(Pictograms.ids, pins.map { it.first }.sorted())
    }

    @Test
    fun `the unknown-maneuver fallback is continue straight`() {
        assertEquals(Pictograms.STRAIGHT, PictogramId.CONTINUE_STRAIGHT)
        assertEquals(Pictograms.U_TURN_LEGACY.id, PictogramId.U_TURN_LEGACY)
    }
}
