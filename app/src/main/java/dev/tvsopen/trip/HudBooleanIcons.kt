package dev.tvsopen.trip

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.core.graphics.PathParser
import java.util.EnumMap
import java.util.Locale
import kotlin.math.min

/** Selectable ARGB color swatch for boolean HUD telltale ON/OFF states. */
data class HudColorSwatch(
    val id: String,
    val label: String,
    val argb: Int,
)

/**
 * Vector telltale icon definitions for boolean (`SignalKind.FLAG`) HUD widgets.
 *
 * Each entry corresponds 1:1 to a `24x24` `fill-rule="evenodd"` SVG asset under
 * `assets/hud_icons/<assetFile>`, with [pathData] kept identical to the asset's
 * `<path d="..."/>` geometry for zero-I/O Android [Canvas] rendering.
 */
enum class HudBooleanIcon(
    val assetFile: String,
    val label: String,
    val defaultOnArgb: Int,
    val pathData: String,
) {
    TURN_LEFT(
        assetFile = "turn_left.svg",
        label = "Left turn",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_GREEN,
        pathData =
            "M 3 12 L 11.5 4.5 V 9 H 21 V 15 H 11.5 V 19.5 Z",
    ),
    TURN_RIGHT(
        assetFile = "turn_right.svg",
        label = "Right turn",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_GREEN,
        pathData =
            "M 21 12 L 12.5 4.5 V 9 H 3 V 15 H 12.5 V 19.5 Z",
    ),
    NEUTRAL(
        assetFile = "neutral.svg",
        label = "Neutral",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_GREEN,
        pathData =
            "M 7 3 H 17 A 4 4 0 0 1 21 7 V 17 A 4 4 0 0 1 17 21 H 7 A 4 4 0 0 1 3 17 V 7 A 4 4 0 0 1 7 3 Z M " +
            "7.8 17 V 7 H 10.2 L 13.8 13.2 V 7 H 16.2 V 17 H 13.8 L 10.2 10.8 V 17 Z",
    ),
    HIGH_BEAM(
        assetFile = "high_beam.svg",
        label = "High beam",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_BLUE,
        pathData =
            "M 12 5 C 18.2 5 21.5 7.8 21.5 12 C 21.5 16.2 18.2 19 12 19 Q 10.4 12 12 5 Z M 13.4 7.2 Q 12.4 12 " +
            "13.4 16.8 C 17.4 16.7 19.4 14.8 19.4 12 C 19.4 9.2 17.4 7.3 13.4 7.2 Z M 2.5 5.5 H 9.5 V 7 H 2.5 " +
            "Z M 2.5 8.4 H 9 V 9.9 H 2.5 Z M 2.5 11.25 H 8.8 V 12.75 H 2.5 Z M 2.5 14.1 H 9 V 15.6 H 2.5 Z M " +
            "2.5 17 H 9.5 V 18.5 H 2.5 Z",
    ),
    LOW_FUEL(
        assetFile = "low_fuel.svg",
        label = "Low fuel",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_AMBER,
        pathData =
            "M 6 4 H 12 A 2 2 0 0 1 14 6 V 11.5 H 15.4 A 2.1 2.1 0 0 1 17.5 13.6 V 16.8 A 1.1 1.1 0 0 0 19.7 " +
            "16.8 V 10.2 L 17.2 7.7 L 18.5 6.4 L 21.5 9.4 V 16.8 A 2.9 2.9 0 0 1 15.7 16.8 V 13.6 A 0.4 0.4 0 " +
            "0 0 15.3 13.2 H 14 V 18.5 H 15 V 20.5 H 3 V 18.5 H 4 V 6 A 2 2 0 0 1 6 4 Z M 6 6 H 12 V 10.5 H 6 " +
            "Z",
    ),
    CHECK_ENGINE(
        assetFile = "check_engine.svg",
        label = "Check engine",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_AMBER,
        pathData =
            "M 8 4.5 H 15 V 6.3 H 12.5 V 8 H 16.5 L 18 9.8 H 19.7 V 8.8 H 21.5 V 17.2 H 19.7 V 15.5 H 18 V " +
            "18.5 H 9.5 L 7.8 16.5 H 5.5 V 13.6 H 4.2 V 16 H 2.5 V 9.5 H 4.2 V 11.8 H 5.5 V 9.5 H 8 V 8 H " +
            "10.5 V 6.3 H 8 Z M 7.5 11.3 V 14.7 H 8.7 L 10.3 16.6 H 16.1 V 13.7 H 18 V 11.6 H 16.9 L 15.6 9.9 " +
            "H 9.4 V 11.3 Z",
    ),
    ABS(
        assetFile = "abs.svg",
        label = "ABS",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_AMBER,
        pathData =
            "M 4.72 18.56 A 9.8 9.8 0 0 1 4.72 5.44 L 5.98 6.58 A 8.1 8.1 0 0 0 5.98 17.42 Z M 19.28 5.44 A " +
            "9.8 9.8 0 0 1 19.28 18.56 L 18.02 17.42 A 8.1 8.1 0 0 0 18.02 6.58 Z M 12 5.4 A 6.6 6.6 0 1 0 12 " +
            "18.6 A 6.6 6.6 0 1 0 12 5.4 Z M 12 7.3 A 4.7 4.7 0 1 0 12 16.7 A 4.7 4.7 0 1 0 12 7.3 Z M 14.94 " +
            "10.3 A 3.4 3.4 0 0 1 14.94 13.7 L 13.65 12.95 A 1.9 1.9 0 0 0 13.65 11.05 Z M 13.7 14.94 A 3.4 " +
            "3.4 0 0 1 10.3 14.94 L 11.05 13.65 A 1.9 1.9 0 0 0 12.95 13.65 Z M 9.06 13.7 A 3.4 3.4 0 0 1 " +
            "9.06 10.3 L 10.35 11.05 A 1.9 1.9 0 0 0 10.35 12.95 Z M 10.3 9.06 A 3.4 3.4 0 0 1 13.7 9.06 L " +
            "12.95 10.35 A 1.9 1.9 0 0 0 11.05 10.35 Z",
    ),
    BATTERY(
        assetFile = "battery.svg",
        label = "Battery",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_RED,
        pathData =
            "M 5.5 4.5 H 8.5 V 7 H 15.5 V 4.5 H 18.5 V 7 H 20 A 1.5 1.5 0 0 1 21.5 8.5 V 18 A 1.5 1.5 0 0 1 " +
            "20 19.5 H 4 A 1.5 1.5 0 0 1 2.5 18 V 8.5 A 1.5 1.5 0 0 1 4 7 H 5.5 Z M 5.2 12.4 H 9.4 V 14.1 H " +
            "5.2 Z M 15.85 11.05 H 17.55 V 12.4 H 18.9 V 14.1 H 17.55 V 15.45 H 15.85 V 14.1 H 14.5 V 12.4 H " +
            "15.85 Z",
    ),
    SIDE_STAND(
        assetFile = "side_stand.svg",
        label = "Side stand",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_AMBER,
        pathData =
            "M 6.2 4.5 L 20.5 7.8 L 19.9 10.2 L 15.8 9.25 L 9.2 18 H 11 V 20 H 3.5 V 18 H 6.3 L 12.9 9.2 L " +
            "12.1 8.4 L 5.6 6.9 Z M 14.3 7.15 A 0.95 0.95 0 1 0 14.3 9.05 A 0.95 0.95 0 1 0 14.3 7.15 Z",
    ),
    WARNING(
        assetFile = "warning.svg",
        label = "Warning",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_AMBER,
        pathData =
            "M 11.11 4.57 Q 12 3 12.89 4.57 L 20.61 18.23 Q 21.5 19.8 19.7 19.8 H 4.3 Q 2.5 19.8 3.39 18.23 Z " +
            "M 10.9 8.6 H 13.1 L 12.85 14.2 H 11.15 Z M 12 15.55 A 1.25 1.25 0 1 0 12 18.05 A 1.25 1.25 0 1 0 " +
            "12 15.55 Z",
    ),
    BRAKE(
        assetFile = "brake.svg",
        label = "Brake",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_RED,
        pathData =
            "M 4.72 18.56 A 9.8 9.8 0 0 1 4.72 5.44 L 5.98 6.58 A 8.1 8.1 0 0 0 5.98 17.42 Z M 19.28 5.44 A " +
            "9.8 9.8 0 0 1 19.28 18.56 L 18.02 17.42 A 8.1 8.1 0 0 0 18.02 6.58 Z M 12 5.4 A 6.6 6.6 0 1 0 12 " +
            "18.6 A 6.6 6.6 0 1 0 12 5.4 Z M 10.95 7.7 H 13.05 L 12.8 13.1 H 11.2 Z M 12 14.2 A 1.15 1.15 0 1 " +
            "0 12 16.5 A 1.15 1.15 0 1 0 12 14.2 Z",
    ),
    CLUTCH(
        assetFile = "clutch.svg",
        label = "Clutch",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_CYAN,
        pathData =
            "M 3 5.2 H 12.2 V 8.6 H 3 Z M 12.8 4.2 H 16.6 V 5.8 H 21 V 8 H 16.6 V 10.5 L 7.2 16.6 A 2 2 0 1 1 " +
            "5.6 14.4 L 12.8 9.6 Z M 14.7 7.95 A 0.85 0.85 0 1 0 14.7 9.65 A 0.85 0.85 0 1 0 14.7 7.95 Z",
    ),
    ELECTRIC_START(
        assetFile = "electric_start.svg",
        label = "Electric start",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_CYAN,
        pathData =
            "M 19.53 7.65 A 8.7 8.7 0 1 1 9.75 3.6 L 9.45 2.49 L 13.63 4.32 L 10.49 6.35 L 10.19 5.24 A 7 7 0 " +
            "1 0 18.06 8.5 Z M 13.1 6.6 L 8.9 12.5 H 12 L 10.9 17.4 L 15.1 11.5 H 12 Z",
    ),
    KILL_SWITCH(
        assetFile = "kill_switch.svg",
        label = "Kill switch",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_RED,
        pathData =
            "M 12 2.6 A 9.4 9.4 0 1 0 12 21.4 A 9.4 9.4 0 1 0 12 2.6 Z M 8.01 6.25 A 7 7 0 0 1 17.75 15.99 Z " +
            "M 15.99 17.75 A 7 7 0 0 1 6.25 8.01 Z",
    ),
    ENGINE_STARTED(
        assetFile = "engine_started.svg",
        label = "Engine started",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_GREEN,
        pathData =
            "M 20.87 15.67 L 15.67 20.87 L 8.33 20.87 L 3.13 15.67 L 3.13 8.33 L 8.33 3.13 L 15.67 3.13 L " +
            "20.87 8.33 Z M 13.4 5.8 L 8.3 12.7 H 11.9 L 10.6 18.2 L 15.7 11.3 H 12.1 Z",
    ),
    ENGINE_TEMP(
        assetFile = "engine_temp.svg",
        label = "Engine temp",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_AMBER,
        pathData =
            "M 10.7 4.8 A 1.3 1.3 0 0 1 13.3 4.8 V 5.2 H 16.2 V 6.6 H 13.3 V 7.8 H 16.2 V 9.2 H 13.3 V 10.4 H " +
            "16.2 V 11.8 H 13.3 V 12.7 A 2.5 2.5 0 1 1 10.7 12.7 Z M 3 14.7 Q 4.4 13.8 5.8 14.7 T 8.5 14.7 V " +
            "16.4 Q 7.15 17.3 5.8 16.4 T 3 16.4 Z M 15.5 14.7 Q 16.9 13.8 18.3 14.7 T 21 14.7 V 16.4 Q 19.65 " +
            "17.3 18.3 16.4 T 15.5 16.4 Z M 3 18.3 Q 5.25 17.3 7.5 18.3 T 12 18.3 T 16.5 18.3 T 21 18.3 V 20 " +
            "Q 18.75 21 16.5 20 T 12 20 T 7.5 20 T 3 20 Z",
    ),
    INTAKE_TEMP(
        assetFile = "intake_temp.svg",
        label = "Intake temp",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_AMBER,
        pathData =
            "M 2.5 6.2 Q 4.75 5.2 7 6.2 T 11.5 6.2 L 13.4 7.05 L 11.5 7.9 Q 9.25 8.9 7 7.9 T 2.5 7.9 Z M 2.5 " +
            "11 Q 4.75 10 7 11 T 11.5 11 L 13.4 11.85 L 11.5 12.7 Q 9.25 13.7 7 12.7 T 2.5 12.7 Z M 2.5 15.8 " +
            "Q 4.75 14.8 7 15.8 T 11.5 15.8 V 17.5 Q 9.25 18.5 7 17.5 T 2.5 17.5 Z M 16.2 5.3 A 1.3 1.3 0 0 1 " +
            "18.8 5.3 V 14.3 A 2.8 2.8 0 1 1 16.2 14.3 Z M 17.5 15.65 A 1.15 1.15 0 1 0 17.5 17.95 A 1.15 " +
            "1.15 0 1 0 17.5 15.65 Z",
    ),
    SPEED_SENSOR(
        assetFile = "speed_sensor.svg",
        label = "Speed sensor",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_AMBER,
        pathData =
            "M 4.11 18.13 A 9.3 9.3 0 1 1 19.89 18.13 L 18.19 17.07 A 7.3 7.3 0 1 0 5.81 17.07 Z M 6.5 13.85 " +
            "L 5.2 13.85 L 5.2 12.55 L 6.5 12.55 Z M 7.65 9.77 L 6.73 8.85 L 7.65 7.93 L 8.57 8.85 Z M 11.35 " +
            "7.7 L 11.35 6.4 L 12.65 6.4 L 12.65 7.7 Z M 17.5 12.55 L 18.8 12.55 L 18.8 13.85 L 17.5 13.85 Z " +
            "M 16.61 9.35 L 13.14 15.02 A 1.9 1.9 0 1 1 10.61 12.2 Z",
    ),
    GEAR_SENSOR(
        assetFile = "gear_sensor.svg",
        label = "Gear sensor",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_AMBER,
        pathData =
            "M 10.69 5.12 L 10.96 2.56 L 13.04 2.56 L 13.31 5.12 A 7 7 0 0 1 15.93 6.21 L 17.94 4.59 L 19.41 " +
            "6.06 L 17.79 8.07 A 7 7 0 0 1 18.88 10.69 L 21.44 10.96 L 21.44 13.04 L 18.88 13.31 A 7 7 0 0 1 " +
            "17.79 15.93 L 19.41 17.94 L 17.94 19.41 L 15.93 17.79 A 7 7 0 0 1 13.31 18.88 L 13.04 21.44 L " +
            "10.96 21.44 L 10.69 18.88 A 7 7 0 0 1 8.07 17.79 L 6.06 19.41 L 4.59 17.94 L 6.21 15.93 A 7 7 0 " +
            "0 1 5.12 13.31 L 2.56 13.04 L 2.56 10.96 L 5.12 10.69 A 7 7 0 0 1 6.21 8.07 L 4.59 6.06 L 6.06 " +
            "4.59 L 8.07 6.21 A 7 7 0 0 1 10.69 5.12 Z M 12 8.6 A 3.4 3.4 0 1 0 12 15.4 A 3.4 3.4 0 1 0 12 " +
            "8.6 Z",
    ),
    THROTTLE_VALVE(
        assetFile = "throttle_valve.svg",
        label = "Throttle valve",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_AMBER,
        pathData =
            "M 12 2.6 A 9.4 9.4 0 1 0 12 21.4 A 9.4 9.4 0 1 0 12 2.6 Z M 12 4.7 A 7.3 7.3 0 1 0 12 19.3 A 7.3 " +
            "7.3 0 1 0 12 4.7 Z M 12.21 9.86 L 14.85 6.49 L 16.66 7.9 L 14.02 11.28 A 2.15 2.15 0 0 1 11.79 " +
            "14.14 L 9.15 17.51 L 7.34 16.1 L 9.98 12.72 A 2.15 2.15 0 0 1 12.21 9.86 Z M 12 11.1 A 0.9 0.9 0 " +
            "1 0 12 12.9 A 0.9 0.9 0 1 0 12 11.1 Z",
    ),
    CAN_BUS(
        assetFile = "can_bus.svg",
        label = "CAN bus",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_RED,
        pathData =
            "M 3 3.5 H 8.5 V 8.5 H 6.6 V 10.9 H 10.5 L 9.7 12.7 H 3 V 10.9 H 4.9 V 8.5 H 3 Z M 4.6 5.1 H 6.9 " +
            "V 6.9 H 4.6 Z M 15.5 3.5 H 21 V 8.5 H 19.1 V 10.9 H 21 V 12.7 H 13.5 L 14.3 10.9 H 17.4 V 8.5 H " +
            "15.5 Z M 17.1 5.1 H 19.4 V 6.9 H 17.1 Z M 9.25 15.8 H 11.15 V 14 H 12.85 V 15.8 H 14.75 V 20.5 H " +
            "9.25 Z M 10.85 17.3 H 13.15 V 19 H 10.85 Z M 12.3 9.3 L 13.5 9.8 L 11.9 13.3 L 10.7 12.8 Z",
    ),
    ISG(
        assetFile = "isg.svg",
        label = "ISG",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_GREEN,
        pathData =
            "M 3.21 9.64 A 9.1 9.1 0 0 1 18.43 5.57 L 19.35 4.65 L 19.71 9.2 L 16.24 7.76 L 17.16 6.84 A 7.3 " +
            "7.3 0 0 0 4.95 10.11 Z M 20.79 14.36 A 9.1 9.1 0 0 1 5.57 18.43 L 4.65 19.35 L 4.29 14.8 L 7.76 " +
            "16.24 L 6.84 17.16 A 7.3 7.3 0 0 0 19.05 13.89 Z M 13.1 6.7 L 8.9 12.5 H 12 L 10.9 17.3 L 15.1 " +
            "11.5 H 12 Z",
    ),
    VOICE_ASSIST(
        assetFile = "voice_assist.svg",
        label = "Voice assist",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_BLUE,
        pathData =
            "M 9 6 A 3 3 0 0 1 15 6 V 10.5 A 3 3 0 0 1 9 10.5 Z M 5.2 10.5 H 7 A 5 5 0 0 0 17 10.5 H 18.8 A " +
            "6.8 6.8 0 0 1 12.9 17.24 V 19.2 H 15.5 V 21 H 8.5 V 19.2 H 11.1 V 17.24 A 6.8 6.8 0 0 1 5.2 10.5 " +
            "Z",
    ),
    LOCATION_TAG(
        assetFile = "location_tag.svg",
        label = "Location tag",
        defaultOnArgb = HudBooleanIcons.COLOR_ON_BLUE,
        pathData =
            "M 12 3 C 8.41 3 5.5 5.91 5.5 9.5 C 5.5 14.25 12 21 12 21 C 12 21 18.5 14.25 18.5 9.5 C 18.5 5.91 " +
            "15.59 3 12 3 Z M 12 6.9 A 2.6 2.6 0 1 0 12 12.1 A 2.6 2.6 0 1 0 12 6.9 Z",
    ),
}

/**
 * Signal-to-icon mapping, semantic automotive ON/OFF color resolution, user color
 * palettes, and zero-allocation scaled [Canvas] vector rendering for boolean signals.
 */
object HudBooleanIcons {
    const val ASSET_DIR = "hud_icons"
    const val VIEWBOX_SIZE = 24f
    const val DEFAULT_OFF_ARGB: Int = 0xFF5B616E.toInt()

    const val COLOR_ON_GREEN: Int = 0xFF05B169.toInt()
    const val COLOR_ON_BLUE: Int = 0xFF4D88FF.toInt()
    const val COLOR_ON_AMBER: Int = 0xFFF59E0B.toInt()
    const val COLOR_ON_RED: Int = 0xFFEF4444.toInt()
    const val COLOR_ON_CYAN: Int = 0xFF38BDF8.toInt()
    const val COLOR_ON_WHITE: Int = 0xFFFFFFFF.toInt()
    const val COLOR_ON_ORANGE: Int = 0xFFF97316.toInt()
    const val COLOR_ON_VIOLET: Int = 0xFFA78BFA.toInt()

    const val COLOR_OFF_CHARCOAL: Int = 0xFF334155.toInt()
    const val COLOR_OFF_DIM_WHITE: Int = 0x66FFFFFF
    const val COLOR_OFF_MUTED_GREEN: Int = 0x5505B169
    const val COLOR_OFF_MUTED_BLUE: Int = 0x554D88FF
    const val COLOR_OFF_MUTED_AMBER: Int = 0x55F59E0B
    const val COLOR_OFF_MUTED_RED: Int = 0x55EF4444

    val onColorPalette: List<HudColorSwatch> = listOf(
        HudColorSwatch("green", "Green", COLOR_ON_GREEN),
        HudColorSwatch("blue", "Blue", COLOR_ON_BLUE),
        HudColorSwatch("amber", "Amber", COLOR_ON_AMBER),
        HudColorSwatch("red", "Red", COLOR_ON_RED),
        HudColorSwatch("cyan", "Cyan", COLOR_ON_CYAN),
        HudColorSwatch("white", "White", COLOR_ON_WHITE),
        HudColorSwatch("orange", "Orange", COLOR_ON_ORANGE),
        HudColorSwatch("violet", "Violet", COLOR_ON_VIOLET),
    )

    val offColorPalette: List<HudColorSwatch> = listOf(
        HudColorSwatch("slate", "Slate", DEFAULT_OFF_ARGB),
        HudColorSwatch("charcoal", "Charcoal", COLOR_OFF_CHARCOAL),
        HudColorSwatch("dim_white", "Dim White", COLOR_OFF_DIM_WHITE),
        HudColorSwatch("muted_green", "Muted Green", COLOR_OFF_MUTED_GREEN),
        HudColorSwatch("muted_blue", "Muted Blue", COLOR_OFF_MUTED_BLUE),
        HudColorSwatch("muted_amber", "Muted Amber", COLOR_OFF_MUTED_AMBER),
        HudColorSwatch("muted_red", "Muted Red", COLOR_OFF_MUTED_RED),
    )

    private val u368SignalIcons: Map<String, HudBooleanIcon> = mapOf(
        "u368.10.voice_assist" to HudBooleanIcon.VOICE_ASSIST,
        "u368.10.location_tag" to HudBooleanIcon.LOCATION_TAG,
        "u368.11.engine_speed_sensor" to HudBooleanIcon.SPEED_SENSOR,
        "u368.11.gear_sensor" to HudBooleanIcon.GEAR_SENSOR,
        "u368.11.side_stand_sensor" to HudBooleanIcon.SIDE_STAND,
        "u368.11.can_error" to HudBooleanIcon.CAN_BUS,
        "u368.11.low_battery" to HudBooleanIcon.BATTERY,
        "u368.11.clutch_switch" to HudBooleanIcon.CLUTCH,
        "u368.11.brake_switch" to HudBooleanIcon.BRAKE,
        "u368.11.electric_start_switch" to HudBooleanIcon.ELECTRIC_START,
        "u368.11.side_stand" to HudBooleanIcon.SIDE_STAND,
        "u368.11.kill_switch" to HudBooleanIcon.KILL_SWITCH,
        "u368.11.es_switch" to HudBooleanIcon.ELECTRIC_START,
        "u368.11.tps_error" to HudBooleanIcon.THROTTLE_VALVE,
        "u368.11.rear_speed_sensor_error" to HudBooleanIcon.SPEED_SENSOR,
        "u368.11.engine_temp_sensor" to HudBooleanIcon.ENGINE_TEMP,
        "u368.11.front_speed_sensor_error" to HudBooleanIcon.SPEED_SENSOR,
        "u368.11.intake_temp_sensor" to HudBooleanIcon.INTAKE_TEMP,
        "u368.11.mil" to HudBooleanIcon.CHECK_ENGINE,
        "u368.11.isg_normal" to HudBooleanIcon.ISG,
        "u368.11.abs_normal" to HudBooleanIcon.ABS,
        "u368.11.neutral" to HudBooleanIcon.NEUTRAL,
        "u368.11.left_turn" to HudBooleanIcon.TURN_LEFT,
        "u368.11.right_turn" to HudBooleanIcon.TURN_RIGHT,
        "u368.11.high_beam" to HudBooleanIcon.HIGH_BEAM,
        "u368.11.ems_mil" to HudBooleanIcon.CHECK_ENGINE,
        "u368.11.abs_mil" to HudBooleanIcon.ABS,
        "u368.11.low_fuel" to HudBooleanIcon.LOW_FUEL,
        "u368.11.side_stand_telltale" to HudBooleanIcon.SIDE_STAND,
        "u368.11.general_warning" to HudBooleanIcon.WARNING,
        "u368.11.engine_started" to HudBooleanIcon.ENGINE_STARTED,
    )

    private val signalOnColorOverrides: Map<String, Int> = mapOf(
        "u368.11.abs_normal" to COLOR_ON_GREEN,
        "u368.11.isg_normal" to COLOR_ON_GREEN,
        "u368.11.abs_mil" to COLOR_ON_AMBER,
    )

    private val signalOffColorOverrides: Map<String, Int> = emptyMap()

    private val defaultInvertedSignals: Set<String> = setOf(
        "u368.11.kill_switch",
    )

    private val keywordRules: List<Pair<List<String>, HudBooleanIcon>> = listOf(
        listOf("left_turn", "turn_left", "left turn", "left indicator") to HudBooleanIcon.TURN_LEFT,
        listOf("right_turn", "turn_right", "right turn", "right indicator") to HudBooleanIcon.TURN_RIGHT,
        listOf("neutral") to HudBooleanIcon.NEUTRAL,
        listOf("high_beam", "high beam", "headlamp", "headlight") to HudBooleanIcon.HIGH_BEAM,
        listOf("low_fuel", "low fuel", "fuel") to HudBooleanIcon.LOW_FUEL,
        listOf("abs") to HudBooleanIcon.ABS,
        listOf("isg") to HudBooleanIcon.ISG,
        listOf("check_engine", "check engine", "ems_mil", "mil") to HudBooleanIcon.CHECK_ENGINE,
        listOf("battery", "volt") to HudBooleanIcon.BATTERY,
        listOf("side_stand", "side stand", "kickstand", "stand") to HudBooleanIcon.SIDE_STAND,
        listOf("kill_switch", "kill switch", "engine_off", "engine stop") to HudBooleanIcon.KILL_SWITCH,
        listOf("electric_start", "electric start", "es_switch", "es switch", "starter") to
            HudBooleanIcon.ELECTRIC_START,
        listOf("engine_started", "engine started", "engine running") to HudBooleanIcon.ENGINE_STARTED,
        listOf("intake_temp", "intake temp", "intake temperature", "air temp") to HudBooleanIcon.INTAKE_TEMP,
        listOf("engine_temp", "engine temp", "engine temperature", "coolant") to HudBooleanIcon.ENGINE_TEMP,
        listOf("speed_sensor", "speed sensor", "wheel_speed", "wheel speed") to HudBooleanIcon.SPEED_SENSOR,
        listOf("gear_sensor", "gear position", "gear") to HudBooleanIcon.GEAR_SENSOR,
        listOf("tps", "throttle") to HudBooleanIcon.THROTTLE_VALVE,
        listOf("can_error", "can_bus", "can bus", "can communication") to HudBooleanIcon.CAN_BUS,
        listOf("clutch") to HudBooleanIcon.CLUTCH,
        listOf("brake") to HudBooleanIcon.BRAKE,
        listOf("voice_assist", "voice assist", "voice", "mic") to HudBooleanIcon.VOICE_ASSIST,
        listOf("location_tag", "location tag", "location", "pin", "gps") to HudBooleanIcon.LOCATION_TAG,
        listOf("warning", "alert", "fault", "error") to HudBooleanIcon.WARNING,
    )

    private val threadTemplateCache = ThreadLocal.withInitial {
        EnumMap<HudBooleanIcon, Path>(HudBooleanIcon::class.java)
    }
    private val threadMatrix = ThreadLocal.withInitial { Matrix() }

    /** Resolve the telltale icon for [signalId], falling back to lowercase keyword matching on ID + [label]. */
    fun iconFor(signalId: String, label: String = ""): HudBooleanIcon =
        u368SignalIcons[signalId] ?: iconFromKeywords("$signalId $label".lowercase(Locale.ROOT))

    /** Semantic automatic ON color for [signalId] (distinguishing normal-health flags from MIL/fault flags). */
    fun defaultOnColorFor(signalId: String, label: String = ""): Int {
        val haystack = "$signalId $label".lowercase(Locale.ROOT)
        return signalOnColorOverrides[signalId]
            ?: if ("_normal" in haystack || " normal" in haystack) {
                COLOR_ON_GREEN
            } else {
                iconFor(signalId, label).defaultOnArgb
            }
    }

    /** Semantic automatic OFF color for [signalId]. */
    fun defaultOffColorFor(signalId: String = ""): Int =
        signalOffColorOverrides[signalId] ?: DEFAULT_OFF_ARGB

    /** Effective ON color: [customOnArgb] when chosen by the user, otherwise [defaultOnColorFor]. */
    fun resolveOnColor(signalId: String, label: String = "", customOnArgb: Int? = null): Int =
        customOnArgb ?: defaultOnColorFor(signalId, label)

    /** Effective OFF color: [customOffArgb] when chosen by the user, otherwise [defaultOffColorFor]. */
    fun resolveOffColor(signalId: String = "", customOffArgb: Int? = null): Int =
        customOffArgb ?: defaultOffColorFor(signalId)

    /** True when [signalId] uses an active-low wire bit that should default to inverted ON/OFF in the HUD. */
    fun defaultInvertFor(signalId: String): Boolean = signalId in defaultInvertedSignals

    /**
     * Uniformly scales and centers [icon]'s `24x24` vector template into [bounds],
     * writing the resulting `EVEN_ODD` [Path] into [outPath] and returning [outPath].
     */
    fun buildScaledPath(icon: HudBooleanIcon, bounds: RectF, outPath: Path = Path()): Path {
        outPath.reset()
        outPath.fillType = Path.FillType.EVEN_ODD
        if (bounds.width() > 0f && bounds.height() > 0f) {
            val scale = min(bounds.width(), bounds.height()) / VIEWBOX_SIZE
            val renderedSize = VIEWBOX_SIZE * scale
            val dx = bounds.left + (bounds.width() - renderedSize) / 2f
            val dy = bounds.top + (bounds.height() - renderedSize) / 2f
            val matrix = checkNotNull(threadMatrix.get())
            matrix.setScale(scale, scale)
            matrix.postTranslate(dx, dy)
            outPath.addPath(templatePath(icon), matrix)
            outPath.fillType = Path.FillType.EVEN_ODD
        }
        return outPath
    }

    /** Draws [icon] fitted and centered inside [bounds] using [colorArgb] and [Path.FillType.EVEN_ODD]. */
    @Suppress("LongParameterList") // caller supplies reusable Paint and scratch Path to avoid per-frame allocation
    fun drawIcon(
        canvas: Canvas,
        icon: HudBooleanIcon,
        bounds: RectF,
        colorArgb: Int,
        paint: Paint,
        scratchPath: Path = Path(),
    ) {
        if (bounds.width() <= 0f || bounds.height() <= 0f) return
        buildScaledPath(icon, bounds, scratchPath)
        paint.style = Paint.Style.FILL
        paint.color = colorArgb
        canvas.drawPath(scratchPath, paint)
    }

    private fun iconFromKeywords(haystack: String): HudBooleanIcon =
        keywordRules.firstOrNull { (keywords, _) -> keywords.any(haystack::contains) }?.second
            ?: HudBooleanIcon.WARNING

    private fun templatePath(icon: HudBooleanIcon): Path {
        val cache = checkNotNull(threadTemplateCache.get())
        return cache.getOrPut(icon) {
            PathParser.createPathFromPathData(icon.pathData).apply {
                fillType = Path.FillType.EVEN_ODD
            }
        }
    }
}
