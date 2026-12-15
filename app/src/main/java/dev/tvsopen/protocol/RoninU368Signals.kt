package dev.tvsopen.protocol

import dev.tvsopen.protocol.ByteRead.Bit
import dev.tvsopen.protocol.ByteRead.Nibble
import dev.tvsopen.protocol.ByteRead.Signed
import dev.tvsopen.protocol.ByteRead.Unsigned
import dev.tvsopen.protocol.SignalKind.CLOCK
import dev.tvsopen.protocol.SignalKind.CODE
import dev.tvsopen.protocol.SignalKind.FLAG
import dev.tvsopen.protocol.SignalStatus.EXPERIMENTAL
import java.util.Locale

/**
 * Ronin 225 U368 telemetry fields for trip recording, from the LATAM 4.5.0
 * `U368DataParser.getParsedData` frame branches. Offsets are zero-based in the
 * decoded frame (after [FrameCodec.RoninU368]); multi-byte values are
 * big-endian, signed where the vendor uses `BigInteger(byte[])`.
 *
 * Values the vendor derives from app state (0-60 bests, lap counters it keeps
 * itself, distance covered) are not frame fields and are left out. Bit names
 * follow the vendor's getters; the vendor's `a(value, n)` reads 1-based bit `n`,
 * which is [Bit] `n - 1` here. Fields that share bytes with another field, or
 * whose unit is unconfirmed, are [EXPERIMENTAL] and keep raw values.
 *
 * Where a field is also in [RoninU368Driver] for the live dashboard, the read
 * and scaling agree with it; `TelemetrySignalsTest` checks that.
 */
internal object RoninU368Signals {
    const val CATALOG_ID = "ronin_u368"
    const val REVISION = 1

    private const val SPEED = 0x10
    private const val STATUS = 0x11
    private const val RIDE = 0x12
    private const val LAP = 0x16
    private const val ENGINE = 0x18
    private const val TRIPS = 0x19

    private const val KMH = "km/h"
    private const val KM = "km"
    private const val CELSIUS = "°C"

    /** Frame families the catalog covers, as `5A xx` labels for the picker. */
    fun frameLabel(frameId: Int): String = "5A %02X".format(Locale.ROOT, frameId)

    private fun id(frameId: Int, name: String) = "u368.%02x.%s".format(Locale.ROOT, frameId, name)

    private fun signal(
        frameId: Int,
        name: String,
        label: String,
        read: ByteRead,
        build: (SignalDef) -> SignalDef = { it },
    ) = build(SignalDef(id(frameId, name), frameId, label, read))

    private fun flag(frameId: Int, name: String, label: String, offset: Int, bit: Int) =
        signal(frameId, name, label, Bit(offset, bit)) { it.copy(kind = FLAG) }

    private fun code(
        frameId: Int,
        name: String,
        label: String,
        read: ByteRead,
        build: (SignalDef) -> SignalDef = { it },
    ) = signal(frameId, name, label, read) { build(it.copy(kind = CODE)) }

    private fun raw(frameId: Int, name: String, label: String, read: ByteRead) =
        signal(frameId, name, label, read) { it.copy(status = EXPERIMENTAL) }

    private val speedFrame = listOf(
        signal(SPEED, "speed", "Speed", Unsigned(2)) { it.copy(unit = KMH, gauge = 0.0..160.0) },
        signal(SPEED, "odometer", "Odometer", Signed(3, 3)) { it.copy(unit = KM, scale = 0.1) },
        raw(SPEED, "fuel_raw", "Fuel (raw)", Unsigned(6)),
        signal(SPEED, "average_speed", "Average speed", Unsigned(7)) { it.copy(unit = KMH, gauge = 0.0..160.0) },
        raw(SPEED, "mileage", "Mileage (raw)", Unsigned(8)),
        signal(SPEED, "top_speed", "Top speed", Unsigned(9)) { it.copy(unit = KMH, gauge = 0.0..160.0) },
        signal(SPEED, "throttle", "Throttle", Unsigned(10)) {
            it.copy(unit = "%", scale = 0.5, truncate = true, gauge = 0.0..100.0)
        },
        code(SPEED, "switch_status", "Switch status (raw)", Unsigned(11)),
        flag(SPEED, "voice_assist", "Voice assist", 11, 2),
        flag(SPEED, "location_tag", "Location tag", 11, 7),
        signal(SPEED, "zero_to_60", "0-60 km/h time", Unsigned(12)) {
            it.copy(unit = "s", scale = 0.1, status = EXPERIMENTAL)
        },
        raw(SPEED, "average_mileage", "Average mileage (raw)", Unsigned(13)),
        raw(SPEED, "trip_f", "Trip F meter (raw)", Signed(13, 3)),
        signal(SPEED, "rpm", "RPM", Signed(16, 2)) { it.copy(unit = "rpm", gauge = 0.0..10_000.0) },
    )

    private val statusFrame = listOf(
        code(STATUS, "sensor_status", "Sensor status (raw)", Unsigned(2)),
        flag(STATUS, "engine_speed_sensor", "Engine speed sensor status", 2, 2),
        flag(STATUS, "gear_sensor", "Gear position sensor status", 2, 3),
        flag(STATUS, "side_stand_sensor", "Side stand sensor status", 2, 4),
        flag(STATUS, "can_error", "CAN communication error", 2, 5),
        flag(STATUS, "low_battery", "Low battery", 2, 6),
        code(STATUS, "vehicle_state_1", "Vehicle state 1 (raw)", Unsigned(3)),
        flag(STATUS, "clutch_switch", "Clutch switch", 3, 0),
        flag(STATUS, "brake_switch", "Brake switch", 3, 1),
        flag(STATUS, "electric_start_switch", "Electric start switch", 3, 4),
        flag(STATUS, "side_stand", "Side stand", 3, 6),
        code(STATUS, "service_reminder", "Service reminder", Unsigned(4)),
        // The vendor parses the low nibble as a decimal digit and shows 0 for
        // A..F; the raw nibble is kept so an unknown code is not shown as 0.
        signal(STATUS, "gear", "Gear", Nibble(5, high = false)) { it.copy(gauge = 0.0..5.0) },
        code(STATUS, "shift_indication", "Shift indication", Nibble(5, high = true)),
        code(STATUS, "vehicle_state_2", "Vehicle state 2 (raw)", Unsigned(6)),
        flag(STATUS, "kill_switch", "Kill switch", 6, 0),
        flag(STATUS, "es_switch", "ES switch", 6, 5),
        code(STATUS, "software_version", "Cluster software version", Unsigned(7)),
        code(STATUS, "mil_blink_code", "MIL blink code", Unsigned(8)),
        code(STATUS, "vehicle_model", "Vehicle model code", Unsigned(9)) {
            it.copy(codeLabels = VEHICLE_MODELS)
        },
        code(STATUS, "diagnostics", "Vehicle diagnostics (raw)", Unsigned(10)),
        flag(STATUS, "tps_error", "TPS error", 10, 0),
        flag(STATUS, "rear_speed_sensor_error", "Rear speed sensor error", 10, 1),
        flag(STATUS, "engine_temp_sensor", "Engine temperature sensor status", 10, 2),
        flag(STATUS, "front_speed_sensor_error", "Front speed sensor error", 10, 3),
        flag(STATUS, "intake_temp_sensor", "Intake temperature sensor status", 10, 4),
        flag(STATUS, "mil", "MIL", 10, 5),
        flag(STATUS, "isg_normal", "ISG normal", 10, 6),
        flag(STATUS, "abs_normal", "ABS normal", 10, 7),
        code(STATUS, "isg_mil_blink_code", "ISG MIL blink code", Unsigned(11)),
        code(STATUS, "telltales", "Telltales (raw)", Unsigned(13)),
        flag(STATUS, "neutral", "Neutral telltale", 13, 0),
        flag(STATUS, "left_turn", "Left turn telltale", 13, 1),
        flag(STATUS, "right_turn", "Right turn telltale", 13, 2),
        flag(STATUS, "high_beam", "High beam telltale", 13, 3),
        flag(STATUS, "ems_mil", "EMS MIL telltale", 13, 4),
        flag(STATUS, "abs_mil", "ABS MIL telltale", 13, 5),
        flag(STATUS, "low_fuel", "Low fuel telltale", 13, 7),
        // Same byte as the telltales; alternated between 23 and -9 parked.
        signal(STATUS, "engine_temp", "Engine temperature (5A 11)", Unsigned(13)) {
            it.copy(unit = CELSIUS, bias = -25, status = EXPERIMENTAL)
        },
        // The vendor also reads this byte as the screen matrix.
        signal(STATUS, "intake_temp", "Intake temperature (5A 11)", Unsigned(14)) {
            it.copy(unit = CELSIUS, status = EXPERIMENTAL)
        },
        code(STATUS, "screen_matrix", "Screen matrix (raw)", Unsigned(14)) { it.copy(status = EXPERIMENTAL) },
        code(STATUS, "vehicle_state_3", "Vehicle state 3 (raw)", Unsigned(15)),
        flag(STATUS, "side_stand_telltale", "Side stand telltale", 15, 4),
        flag(STATUS, "general_warning", "General warning telltale", 15, 5),
        flag(STATUS, "engine_started", "Engine started", 15, 6),
        raw(STATUS, "injection_time_total", "Accumulated injection time (raw)", Signed(15, 2)),
        code(STATUS, "abs_mil_blink_code", "ABS MIL blink code", Unsigned(16)),
        code(STATUS, "illumination", "Backlight illumination", Nibble(17, high = true)),
        // The vendor repeats the previous mode for codes above 3; kept raw here.
        code(STATUS, "ride_mode", "Ride mode", Nibble(17, high = false)),
    )

    private val rideFrame = listOf(
        signal(RIDE, "lean_angle", "Lean angle", Unsigned(2)) {
            it.copy(unit = "°", status = EXPERIMENTAL, gauge = 0.0..60.0)
        },
        signal(RIDE, "cruising_range", "Cruising range", Signed(3, 2)) { it.copy(unit = KM, gauge = 0.0..400.0) },
        raw(RIDE, "wheelie_angle", "Wheelie angle offset (raw)", Unsigned(5)),
        raw(RIDE, "acceleration", "Acceleration (raw)", Signed(6)),
        raw(RIDE, "torque", "Torque (raw)", Unsigned(7)),
        signal(RIDE, "trip_distance", "Trip distance", Signed(8, 2)) { it.copy(unit = KM, scale = 0.1) },
        code(RIDE, "trip_time", "Trip time", Unsigned(10, 2)) { it.copy(kind = CLOCK) },
        raw(RIDE, "trip_mileage", "Trip mileage (raw)", Unsigned(12)),
        raw(RIDE, "trip_fuel", "Trip fuel (raw)", Signed(13, 2)),
    )

    private val lapFrame = listOf(
        code(LAP, "lap_time", "Lap time", Unsigned(2, 3)) { it.copy(kind = CLOCK) },
        signal(LAP, "lap_number", "Lap number", Signed(5)),
        code(LAP, "best_lap_time", "Best lap time", Unsigned(6, 3)) { it.copy(kind = CLOCK) },
        signal(LAP, "best_lap_number", "Best lap number", Signed(9)),
        code(LAP, "lap_trigger", "Lap trigger", Signed(10)) { it.copy(codeLabels = LAP_TRIGGERS) },
    )

    private val engineFrame = listOf(
        raw(ENGINE, "manifold_pressure", "Manifold pressure (raw)", Unsigned(5)),
        signal(ENGINE, "intake_temp", "Intake temperature", Unsigned(7)) {
            it.copy(unit = CELSIUS, bias = -40, gauge = -10.0..80.0)
        },
        signal(ENGINE, "engine_temp", "Engine temperature", Unsigned(8)) {
            it.copy(unit = CELSIUS, bias = -40, gauge = -10.0..130.0)
        },
        // The vendor reads bytes 9-10 as both of these.
        raw(ENGINE, "barometric_pressure", "Barometric pressure (raw)", Signed(9, 2)),
        raw(ENGINE, "injection_time", "Injection time (raw)", Signed(9, 2)),
        signal(ENGINE, "battery_voltage", "Battery voltage", Unsigned(11)) {
            it.copy(unit = "V", scale = 0.1, gauge = 10.0..16.0)
        },
        raw(ENGINE, "engine_runtime", "Engine runtime (raw)", Signed(12, 2)),
        raw(ENGINE, "distance_since_mil", "Distance since MIL (raw)", Signed(14, 2)),
        raw(ENGINE, "injection_volume", "Injection volume (raw)", Unsigned(16, 2)),
    )

    private val tripsFrame = listOf(
        signal(TRIPS, "trip_a_distance", "Trip A distance", Signed(5, 2)) { it.copy(unit = KM, scale = 0.1) },
        raw(TRIPS, "trip_a_mileage", "Trip A mileage (raw)", Unsigned(7)),
        signal(TRIPS, "trip_b_distance", "Trip B distance", Signed(8, 2)) { it.copy(unit = KM, scale = 0.1) },
        raw(TRIPS, "trip_b_mileage", "Trip B mileage (raw)", Unsigned(10)),
        signal(TRIPS, "distance_to_empty", "Distance to empty", Signed(11, 2)) {
            it.copy(unit = KM, gauge = 0.0..400.0)
        },
        signal(TRIPS, "trip_a_average_speed", "Trip A average speed", Unsigned(13)) { it.copy(unit = KMH) },
        signal(TRIPS, "trip_b_average_speed", "Trip B average speed", Unsigned(14)) { it.copy(unit = KMH) },
    )

    val catalog = SignalCatalog(
        id = CATALOG_ID,
        revision = REVISION,
        model = VehicleModel.RONIN_U368,
        signals = speedFrame + statusFrame + rideFrame + lapFrame + engineFrame + tripsFrame,
        validates = { RoninU368Driver.decode(it) != null },
    )

    /** Signals a new trip's starter preset shows. */
    val presetSignalIds = listOf(id(SPEED, "speed"), id(SPEED, "rpm"), id(STATUS, "gear"))

    /** Default temperature widget: the 5A 18 field, not the overlapping 5A 11 one. */
    val defaultTemperatureId = id(ENGINE, "engine_temp")
}

private val VEHICLE_MODELS = mapOf(
    10L to "R&D vehicle",
    161L to "NTORQ",
    162L to "EV",
    179L to "HEV",
    196L to "Apache",
)

private val LAP_TRIGGERS = mapOf(1L to "Lap start", 2L to "Lap reset")
