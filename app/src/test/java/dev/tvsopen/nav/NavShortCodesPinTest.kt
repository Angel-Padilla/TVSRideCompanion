package dev.tvsopen.nav

import org.junit.Assert.assertEquals
import org.junit.Test

// Characterisation pins for NavShortCodes.
//
// Every expected value here was produced by the code as it stood BEFORE the
// per-call Regex constructions in fitStreet were hoisted to precompiled vals
// and before the pictogram numbers became named constants. They are not a
// statement of what the output should be, only of what the cluster has been
// receiving: text shown on the cluster is a behaviour. A failing pin means the
// wire text changed.
class NavShortCodesPinTest {

    private class Fit(val input: String, val max: Int, val expected: String)

    private val fitStreetPins = listOf(
        Fit("Gandhi NATIONAL HIGHWAY 4", 12, "Gandhi NH 4"),
        Fit("Gandhi STATE HIGHWAY 4", 12, "Gandhi SH 4"),
        Fit("Gandhi EXPRESSWAY 4", 12, "Gandhi EXPWY 4"),
        Fit("Gandhi HIGHWAY 4", 12, "Gandhi HWY 4"),
        Fit("Gandhi AVENUE 4", 12, "Gandhi AVE 4"),
        Fit("Gandhi JUNCTION 4", 12, "Gandhi JN 4"),
        Fit("Gandhi CIRCLE 4", 12, "Gandhi CIR 4"),
        Fit("Gandhi SERVICE 4", 12, "Gandhi SVC 4"),
        Fit("Gandhi FLYOVER 4", 12, "Gandhi FLYOVR 4"),
        Fit("Gandhi BRIDGE 4", 12, "Gandhi BR 4"),
        Fit("Gandhi SECTOR 4", 12, "Gandhi SEC 4"),
        Fit("Gandhi NAGAR 4", 12, "Gandhi NGR 4"),
        Fit("Gandhi CROSS 4", 12, "Gandhi X 4"),
        Fit("Gandhi STREET 4", 12, "Gandhi ST 4"),
        Fit("Gandhi ROAD 4", 12, "Gandhi RD 4"),
        Fit("Gandhi MARG 4", 12, "Gandhi MG 4"),
        Fit("Gandhi MAIN 4", 12, "Gandhi MN 4"),
        Fit("Gandhi LANE 4", 12, "Gandhi LN 4"),
        Fit("Gandhi SOUTH 4", 12, "Gandhi S 4"),
        Fit("Gandhi NORTH 4", 12, "Gandhi N 4"),
        Fit("Gandhi EAST 4", 12, "Gandhi E 4"),
        Fit("Gandhi WEST 4", 12, "Gandhi W 4"),
        Fit("national highway", 12, "NH"),
        Fit("state highway", 12, "SH"),
        Fit("expressway", 12, "EXPWY"),
        Fit("highway", 12, "HWY"),
        Fit("avenue", 12, "AVE"),
        Fit("junction", 12, "JN"),
        Fit("circle", 12, "CIR"),
        Fit("service", 12, "SVC"),
        Fit("flyover", 12, "FLYOVR"),
        Fit("bridge", 12, "BR"),
        Fit("sector", 12, "SEC"),
        Fit("nagar", 12, "NGR"),
        Fit("cross", 12, "X"),
        Fit("street", 12, "ST"),
        Fit("road", 12, "RD"),
        Fit("marg", 12, "MG"),
        Fit("main", 12, "MN"),
        Fit("lane", 12, "LN"),
        Fit("south", 12, "S"),
        Fit("north", 12, "N"),
        Fit("east", 12, "E"),
        Fit("west", 12, "W"),
        Fit("", 12, ""),
        Fit(" ", 12, ""),
        Fit("MG Road", 12, "MG RD"),
        Fit("mg road", 12, "mg RD"),
        Fit("Mg RoAd", 12, "Mg RD"),
        Fit("José Martí Avenue", 12, "Jos Mart AVE"),
        Fit("Avenida de los Insurgentes Sur", 12, "Avenida de los Insurgentes Sur"),
        Fit("Straße des 17. Juni", 12, "Stra e des 17 Juni"),
        Fit("महात्मा गांधी मार्ग", 12, ""),
        Fit("Old Airport Road", 10, "Old Airport RD"),
        Fit("Old Airport Road", 0, "Old Airport RD"),
        Fit("Old Airport Road", -1, "Old Airport RD"),
        Fit("Twelve Chars", 12, "Twelve Chars"),
        Fit("Thirteen Char", 12, "Thirteen Char"),
        Fit("Outer Ring Road - Service Road", 12, "Outer Ring RD SVC RD"),
        Fit("National Highway 44", 12, "NH 44"),
        Fit("national highway 44, State Highway 17", 17, "NH 44 SH 17"),
        Fit("NH-44 (Bengaluru–Hyderabad Highway)", 12, "NH 44 Bengaluru Hyderabad HWY"),
        Fit("Crossroads Mainland Roadside", 12, "Crossroads Mainland Roadside"),
        Fit("5th Cross, 3rd Main, Sector-7", 12, "5th X 3rd MN SEC 7"),
        Fit("North-East Expressway", 12, "N E EXPWY"),
        Fit("South West Street Lane", 12, "S W ST LN"),
        Fit("St. Mary's Road", 12, "St Mary s RD"),
        Fit("Road_Road", 12, "RD RD"),
        Fit("  Double   Space\tTab Nagar  ", 12, "Double Space Tab NGR"),
        Fit("East West", 12, "E W"),
        Fit("ROAD ROAD road", 12, "RD RD RD"),
        Fit("Service Road Flyover Bridge Junction Circle", 12, "SVC RD FLYOVR BR JN CIR"),
        Fit("Marg\$1 Main", 12, "MG 1 MN"),
        Fit("100 Feet Road", 12, "100 Feet RD"),
    )

    private val compressPins = listOf(
        "" to "",
        " " to "",
        "Turn left" to "LFT",
        "TURN LEFT" to "LFT",
        "turn Left onto MG Road" to "LFT to MG Rd",
        "Turn right onto José Martí Avenue" to "RGT to José Martí Ave",
        "Turn sharp left" to "SHL",
        "Sharp right" to "SHR",
        "Turn slight left" to "SLF",
        "Slight right" to "SRG",
        "Keep left" to "SLF",
        "Keep right" to "SRG",
        "At the fork, keep left" to "FRK-L",
        "Fork keep right" to "FRK-R",
        "Make a U-turn" to "UTN",
        "Make a U turn" to "UTN",
        "Take U-turn" to "UTN",
        "u turn" to "UTN",
        "Destination is on the left" to "ARR-L",
        "Destination on the right" to "ARR-R",
        "Your destination is on the right." to "Your ARR-R",
        "You have arrived" to "ARR",
        "Arrive at destination" to "ARR DEST",
        "At the roundabout, take the second exit" to "RND, RND-2",
        "Take the 3rd exit onto NH44" to "RND-3 to NH44",
        "Roundabout, exit 2" to "RND, EXT 2",
        "Take the first exit" to "RND-1",
        "Take the 12 exit" to "RND-12",
        "sixth exit" to "sixth EXT",
        "Take the ramp" to "RMP",
        "Take ramp" to "RMP",
        "Slip road" to "RMP",
        "Take the exit" to "EXT",
        "Take exit 12B" to "EXT 12B",
        "Continue straight" to "STR",
        "Go straight" to "STR",
        "Continue onto Example Road" to "STR to Example Rd",
        "Merge onto National Highway 44" to "MRG to National Hwy 44",
        "Take the ferry" to "FRY",
        "Head north" to "N",
        "Head south on 5th Avenue" to "S on 5th Ave",
        "Head east" to "E",
        "Head west toward Main Street" to "W twd Main St",
        "Turn left then turn right" to "LFT > RGT",
        "In 200 meters turn left" to "200 m LFT",
        "In 1.5 kilometers, take the exit" to "1.5 km, EXT",
        "2 kilometres" to "2 km",
        "1 kilometer" to "1 km",
        "1 meter" to "1 m",
        "25 minutes" to "25 m",
        "1 minute" to "1 m",
        "5 mins" to "5 m",
        "2 hours" to "2 h",
        "1 hour" to "1 h",
        "3 hrs" to "3 h",
        "ETA 3m 2Km 320m" to "ETA 3m 2Km 320m",
        "ETA 12m 450m" to "ETA 12m 450m",
        "Outer Ring Road - Service Road" to "Outer Ring Rd - Service Rd",
        "A -- B --- C" to "B - C",
        "-Lead and trail-" to "Lead and trail",
        "<b>Turn left</b> onto <wbr/>Main St" to "LFT to Main St",
        "Towards the Boulevard Drive Lane Circle Court Place" to "twd Blvd Dr Ln Cir Ct Pl",
        "North South East West" to "N S E W",
        "Enter the roundabout" to "RND",
        "Make a sharp right turn" to "SHR",
        "Waypoint" to "WPT",
        "Depart" to "DPR",
        "Gira a la izquierda" to "IZQ",
        "Gira a la derecha en Calle 13" to "DER en Cll 13",
        "Gira muy a la izquierda" to "M-IZQ",
        "Muy a la derecha" to "M-DER",
        "Ligeramente a la derecha" to "L-DER",
        "Mantente a la izquierda" to "L-IZQ",
        "Vuelta en U" to "UTN",
        "Giro en U" to "UTN",
        "Cambio de sentido" to "UTN",
        "Retorno" to "UTN",
        "Dirígete hacia el norte" to "HACIA el norte",
        "Dirigete" to "HACIA",
        "Continúa recto" to "RECTO",
        "Sigue recto" to "RECTO",
        "Continua por Avenida Insurgentes" to "SIGUE Av Insurgentes",
        "Continúa" to "SIGUE",
        "En la rotonda, toma la salida" to "En la RND, SAL",
        "Glorieta" to "RND",
        "Has llegado" to "LLEG",
        "Carrera 7 Diagonal 4 Transversal 9 Autopista Norte" to "Cra 7 Dg 4 Tv 9 Autop Norte",
        "LFT" to "LFT",
        "RND-2" to "RND-2",
        "ARR-L" to "ARR-L",
        "<- LFT to MG Rd" to "<- LFT to MG Rd",
        "Left." to "LFT",
        "Exit" to "EXT",
        "left" to "LFT",
        "RIGHT" to "RGT",
        "Example Road ETA 5m 1Km 200m" to "Example Rd ETA 5m 1Km 200m",
        "Straße des 17. Juni" to "Straße des 17. Juni",
        "महात्मा गांधी मार्ग" to "महात्मा गांधी मार्ग",
    )

    // pictogram id, asciiArrow, uiArrow
    private val arrowPins: List<Triple<Int?, String, String>> = listOf(
        Triple(-1, "", ""),
        Triple(0, "<-", "\u2190"),
        Triple(1, "<<", "\u293C"),
        Triple(2, "<", "\u21B0"),
        Triple(3, "->", "\u2192"),
        Triple(4, ">>", "\u21C9"),
        Triple(5, ">", "\u21B1"),
        Triple(6, "U", "\u21A9"),
        Triple(7, "^", "\u2191"),
        Triple(8, "", "\u25CF"),
        Triple(9, "X", "\u2197"),
        Triple(10, "^", "\u2191"),
        Triple(11, "<-", "\u2190"),
        Triple(12, "->", "\u2192"),
        Triple(13, "<-", "\u2190"),
        Triple(14, "->", "\u2192"),
        Triple(15, "<-", "\u2190"),
        Triple(16, "->", "\u2192"),
        Triple(17, "<-", "\u2190"),
        Triple(18, "->", "\u2192"),
        Triple(19, "<-", "\u2190"),
        Triple(20, "->", "\u2192"),
        Triple(21, "^", "\u2191"),
        Triple(22, "<-", "\u2190"),
        Triple(23, "<-", "\u2190"),
        Triple(24, "->", "\u2192"),
        Triple(25, "->", "\u2192"),
        Triple(26, "", ""),
        Triple(27, "", ""),
        Triple(28, "", ""),
        Triple(29, "", ""),
        Triple(30, "", ""),
        Triple(31, "", ""),
        Triple(32, "", ""),
        Triple(33, "", ""),
        Triple(34, "X", "\u2197"),
        Triple(35, "^", "\u2191"),
        Triple(36, "", "\u26F4"),
        Triple(37, "", "\u26F4"),
        Triple(38, "", ""),
        Triple(39, "", ""),
        Triple(40, "", ""),
        Triple(41, "U", "\u21A9"),
        Triple(42, "", ""),
        Triple(43, "", ""),
        Triple(44, "", ""),
        Triple(45, "", ""),
        Triple(46, "", ""),
        Triple(47, "", ""),
        Triple(48, "", ""),
        Triple(49, "", ""),
        Triple(50, "^", "\u2191"),
        Triple(51, "^>", "\u2197"),
        Triple(52, ">>", "\u2192"),
        Triple(53, "v>", "\u2198"),
        Triple(54, "vv", "\u2193"),
        Triple(55, "v<", "\u2199"),
        Triple(56, "<<", "\u2190"),
        Triple(57, "^<", "\u2196"),
        Triple(58, "", ""),
        Triple(59, "", ""),
        Triple(60, "", ""),
        Triple(61, "", ""),
        Triple(62, "", ""),
        Triple(63, "", ""),
        Triple(64, "", ""),
        Triple(65, "O", "\u21BB"),
        Triple(66, "O", "\u21BB"),
        Triple(67, "O", "\u21BB"),
        Triple(68, "O", "\u21BB"),
        Triple(69, "O", "\u21BB"),
        Triple(70, "O", "\u21BB"),
        Triple(71, "O", "\u21BB"),
        Triple(72, "", ""),
        Triple(100, "", ""),
        Triple(null, "", ""),
    )

    @Test
    fun `fitStreet output is unchanged`() {
        for (p in fitStreetPins) {
            assertEquals("fitStreet(<${p.input}>, ${p.max})", p.expected, NavShortCodes.fitStreet(p.input, p.max))
        }
    }

    @Test
    fun `compress output is unchanged`() {
        for ((input, expected) in compressPins) {
            assertEquals("compress(<$input>)", expected, NavShortCodes.compress(input))
        }
    }

    @Test
    fun `compress stays idempotent on its own pinned output`() {
        for ((_, expected) in compressPins) {
            assertEquals("compress(<$expected>)", expected, NavShortCodes.compress(expected))
        }
    }

    @Test
    fun `asciiArrow is unchanged for every id`() {
        for ((id, ascii, _) in arrowPins) {
            assertEquals("asciiArrow($id)", ascii, NavShortCodes.asciiArrow(id))
        }
    }

    @Test
    fun `uiArrow is unchanged for every id`() {
        for ((id, _, ui) in arrowPins) {
            assertEquals("uiArrow($id)", ui, NavShortCodes.uiArrow(id))
        }
    }
}
