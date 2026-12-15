package dev.tvsopen.protocol

/** Receive-only layouts for the Mexican Ronin's telemetry frame types. */
internal object RoninU368Driver : ProtocolDriver by GenericDriver(VehicleModel.RONIN_U368) {
    override val capabilities = Capabilities(
        findMyScooter = false,
        keepalive = false,
        fuelLowNibble = false,
    )

    override fun confidence() = mapOf(
        "U368 telemetry" to Confidence.VERIFIED_FROM_APK,
        "GATT UUIDs" to Confidence.NEEDS_CAPTURE,
    )

    override fun acceptsStartId(startId: Int): Boolean = startId == StartId.A5

    override val signalCatalog: SignalCatalog get() = RoninU368Signals.catalog

    /**
     * Wraps [RoninU368Driver] with an opt-in `5B 4A` keepalive gate while
     * keeping all other outbound builders disabled (`null`).
     */
    fun withKeepalive(enabled: () -> Boolean): ProtocolDriver = RoninU368KeepaliveDriver(enabled)

    // The transport has already decoded the wire payload. Only publish data
    // from complete U368 telemetry packets that pass the inbound checksum.
    override fun decode(raw: ByteArray): DecodedFrame? {
        if (!isValidTelemetry(raw)) return null
        val id = raw[1].toInt() and Wire.BYTE_MASK
        val frame = layouts[id]?.decode(raw)

        // Byte 5 packs the gear below the shift recommendation.
        return if (frame != null && id == STATUS_ID) {
            val gear = raw[GEAR_OFFSET].toLong() and GEAR_MASK
            frame.copy(values = frame.values + (GEAR_OFFSET to gear))
        } else {
            frame
        }
    }

    private fun isValidTelemetry(raw: ByteArray): Boolean =
        raw.size == Wire.FRAME_SIZE &&
            acceptsStartId(raw[0].toInt() and Wire.BYTE_MASK) &&
            raw[Wire.FRAME_SIZE - 2] == Checksum.compute(raw)

    private const val STATUS_ID = 0x11
    private const val GEAR_OFFSET = 5
    private const val GEAR_MASK = 0x0FL

    private val layouts = listOf(
        FrameLayout(
            0x10,
            DataFrameType.SPEEDOMETER_DATA_5A_10_FRAME,
            listOf(
                FieldSpec(Field.SPEED, 2),
                FieldSpec(Field.ODOMETER, 3, length = 3, signed = true),
                FieldSpec(Field.RAW_FUEL_LEVEL, 6),
                FieldSpec(Field.AVERAGE_SPEED, 7),
                FieldSpec(Field.TOP_SPEED, 9),
                FieldSpec(Field.THROTTLE_POSITION, 10),
                FieldSpec(Field.ENGINE_RPM, 16, length = 2, signed = true),
            ),
        ),
        FrameLayout(
            STATUS_ID,
            DataFrameType.SPEEDOMETER_DATA_5A_11_FRAME,
            listOf(
                FieldSpec(Field.SERVICE_REMINDER, 4),
                FieldSpec(Field.GEAR_POSITION, GEAR_OFFSET),
                FieldSpec(Field.SOFTWARE_VERSION, 7),
                FieldSpec(Field.VEHICLE_MODEL, 9),
            ),
        ),
        FrameLayout(
            0x12,
            DataFrameType.SPEEDOMETER_DATA_5A_12_FRAME,
            listOf(
                FieldSpec(Field.CRUISING_RANGE, 3, length = 2, signed = true),
                FieldSpec(Field.TRIP_DISTANCE, 8, length = 2, signed = true),
            ),
        ),
        // Lap timing. Not in the parked capture and not reduced for the live
        // dashboard; accepted so trip recording keeps it (RoninU368Signals).
        FrameLayout(0x16, DataFrameType.SPEEDOMETER_DATA_5A_16_FRAME, emptyList()),
        FrameLayout(
            0x18,
            DataFrameType.SPEEDOMETER_DATA_5A_18_FRAME,
            listOf(
                FieldSpec(Field.INTAKE_AIR_TEMPRATURE, 7, bias = -40),
                FieldSpec(Field.ENGINE_TEMPRATURE, 8, bias = -40),
                FieldSpec(Field.BATTERY_VOLTAGE, 11),
            ),
        ),
        FrameLayout(
            0x19,
            DataFrameType.SPEEDOMETER_DATA_5A_19_FRAME,
            listOf(
                FieldSpec(Field.TRIP_A_DISTANCE, 5, length = 2, signed = true),
                FieldSpec(Field.TRIP_B_DISTANCE, 8, length = 2, signed = true),
                FieldSpec(Field.DISTANCE_TO_EMPTY, 11, length = 2, signed = true),
            ),
        ),
    ).associateBy { it.dataId }
}

private class RoninU368KeepaliveDriver(
    private val keepaliveEnabled: () -> Boolean,
) : ProtocolDriver by RoninU368Driver {
    override val capabilities: Capabilities
        get() = RoninU368Driver.capabilities.copy(keepalive = keepaliveEnabled())

    override fun buildPing(state: DashState): ByteArray? =
        if (keepaliveEnabled()) Keepalive.buildU368(state) else null
}
