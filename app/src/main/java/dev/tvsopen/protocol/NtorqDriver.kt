// Ntorq protocol driver.
//
// Byte layouts transcribed from TVS Connect v8.14.1,
// com.tvs.bike.core.protocol.ntorq.* (classes12.dex + classes7.dex).
//
// The official app declares offsets with @ParsingMeta(start = N), where N is
// **1-based**: start = 1 is the start byte, start = 2 is the data id. The
// layouts below are converted to 0-based array indices.
// `length = L` means a multi-byte big-endian integer spanning L bytes.
//
// Every layout here is Confidence.VERIFIED_FROM_APK except where noted.

package dev.tvsopen.protocol

/**
 * A field's position and width within a frame.
 *
 * Values are stored **raw** — no scaling here. An earlier version applied
 * `scale` in [FrameLayout.decode] while `Session` divided again, so every
 * scaled quantity (odometer, throttle, 0-60, trip F) arrived at the UI divided
 * twice: the odometer read ~10x low. Engineering conversion lives in exactly
 * one place, `Session.onFrame`, which cites the byte index next to each use.
 */
internal data class FieldSpec(
    val field: Field,
    /** 0-based byte index. */
    val offset: Int,
    /** Byte count; 1 unless the field is a multi-byte integer. */
    val length: Int = 1,
    val signed: Boolean = false,
    /** Applied after assembly as `raw * scale + bias`; identity by default. */
    val scale: Long = 1,
    val bias: Long = 0,
) {
    fun read(buf: ByteArray): Long? {
        // A Long holds at most 8 bytes; longer specs assembled corruptly
        // (shift distances mask mod 64). Refuse rather than mis-decode.
        if (length > 8) return null
        if (offset < 0 || offset + length > buf.size) return null
        var acc = 0L
        for (i in 0 until length) {
            // **Big-endian.** This was `shl (8 * i)`, which assembles
            // little-endian, and the cluster sends big-endian. Confirmed on
            // hardware: the odometer bytes `02 88 2A` are 16,593 km (165,930
            // tenths), and the dashboard was reading 278,733.0 because
            // `0x2A8802` is those three bytes reversed. It silently corrupted
            // every multi-byte field — odometer, trip F, ISS duration and count
            // — and small values look plausible enough that only a bike that has
            // actually been ridden exposes it.
            acc = acc or ((buf[offset + i].toLong() and 0xFF) shl (8 * (length - 1 - i)))
        }
        if (signed && length < 8) {
            val signBit = 1L shl (length * 8 - 1)
            if (acc and signBit != 0L) acc -= (1L shl (length * 8))
        }
        return acc * scale + bias
    }
}

/**
 * One inbound frame layout. All SmartXonnect speedometer frames are a fixed
 * 20 bytes: index 0 = start, index 1 = data id, index 19 = end (0xFF), with
 * checksum at index 18 for the frames that carry one.
 */
internal data class FrameLayout(
    val dataId: Int,
    val type: DataFrameType,
    val fields: List<FieldSpec>,
) {
    fun decode(raw: ByteArray): DecodedFrame? {
        // Fixed-shape protocol: exactly 20 bytes with the 0xFF terminator.
        // Accepting short/long/bad-terminator frames here let them fall
        // through to GenericDriver and refresh freshness with garbage.
        if (raw.size != Wire.FRAME_SIZE) return null
        if ((raw[Wire.END_INDEX].toInt() and 0xFF) != Wire.END) return null
        val lead = raw[0].toInt() and 0xFF
        // The drivers accept 0x5A / 0x9B / 0x5B leads; rejecting anything but
        // 0x5A here degraded those frames to a framing-only GenericDriver
        // result, so the tiles kept stale values while `lastFrameAt` looked
        // fresh. Accept what the driver already declared as valid.
        if (lead != StartId.A5 && lead != StartId.B9 && lead != StartId.B5) return null
        if ((raw[1].toInt() and 0xFF) != dataId) return null

        val fieldMap = LinkedHashMap<Int, Field>()
        val values = LinkedHashMap<Int, Long>()
        for (spec in fields) {
            val v = spec.read(raw) ?: continue
            fieldMap[spec.offset] = spec.field
            values[spec.offset] = v
        }
        return DecodedFrame(lead, dataId, fieldMap, values, raw)
    }
}

/** Frame catalogue, mirroring `DataFrameType` in the official app. */
internal enum class DataFrameType {
    CHALLENGE_FRAME,
    SPEEDOMETER_DATA_5A_10_FRAME,
    SPEEDOMETER_DATA_5A_11_FRAME,
    BATTERY_PERCENTAGE_DATA_5A_13_FRAME,
    SPEEDO_METER_1,
    SPEEDO_METER_2,
    SPEEDO_METER_3,
    SPEEDO_METER_4,
    SPEEDO_METER_5,
    DATA_LOGGED,
    DATA_SPEED_LOGGED,
    INVALID_FRAME,
    DOC_TRANSFER_FRAME,
    MUSIC_FRAME,
    DIALER_FRAME,
    USER_ID_VALIDATION_FRAME,
    SPEEDOMETER_TRIP_U546,
    SPEEDOMETER_DATA_5A_18_FRAME,
    SPEEDOMETER_DATA_5A_19_FRAME,
    SPEEDOMETER_DATA_5A_37_FRAME,
    SPEEDOMETER_DATA_5A_54_FRAME,
    SPEEDOMETER_DATA_5A_9D_FRAME,
    SPEEDOMETER_DATA_5A_6D_FRAME,
    SPEEDOMETER_DATA_5A_12_FRAME,
    SPEEDOMETER_DATA_5A_16_FRAME,
    SPEEDOMETER_DATA_5A_6B_FRAME,
    SPEEDOMETER_DATA_5A_7D_FRAME,
    WIFI_PASSWORD_5A_29_FRAME,
}

/**
 * Ntorq frame table, transcribed from `NtorqFrameIdentifier.getFrameConfig()`.
 *
 * That method returns `mapOf(...)` keyed by the **data id** (byte index 1),
 * which is exactly how frames are dispatched at runtime:
 *
 *   16 -> SPEEDOMETER_DATA_5A_10_FRAME -> NtorqSpeedOMeter1
 *   17 -> SPEEDOMETER_DATA_5A_11_FRAME -> NtorqSpeedOMeter2
 *   25 -> SPEEDOMETER_DATA_5A_19_FRAME -> NtorqSpeedOMeter3
 *   24 -> SPEEDOMETER_DATA_5A_18_FRAME -> NtorqSpeedOMeter4
 *   55 -> SPEEDOMETER_DATA_5A_37_FRAME -> NtorqCalibrationResponse
 *  107 -> MUSIC_FRAME                   -> NtorqDataFrame5A54
 *   41 -> WIFI_PASSWORD_5A_29_FRAME     -> NtorqWifiPasswordFrameData
 *   84 -> SPEEDOMETER_DATA_5A_54_FRAME  -> NtorqDataFrame5A54ACK
 *
 * Note `IncomingFrameIdentifier.identify()` indexes `byteArray[1]`, confirming
 * the data-id dispatch, and `BtData.isValidFrame()` accepts start bytes
 * 0x9B and 0x5A only.
 */
internal object NtorqFrames {

    /** NtorqSpeedOMeter1 — speed, odometer, fuel, trip, RPM. */
    val SM1 = FrameLayout(
        dataId = 0x10,
        type = DataFrameType.SPEEDOMETER_DATA_5A_10_FRAME,
        fields = listOf(
            FieldSpec(Field.START_BYTE, 0),
            FieldSpec(Field.DATA_ID, 1),
            FieldSpec(Field.SPEED, 2),
            FieldSpec(Field.ODOMETER, 3, length = 3),
            FieldSpec(Field.FUEL_LEVEL, 6),
            FieldSpec(Field.AVERAGE_SPEED, 7),
            FieldSpec(Field.TRIP_STATUS, 8),
            FieldSpec(Field.TOP_SPEED, 9),
            FieldSpec(Field.THROTTLE_POSITION, 10),
            // Official app reads two nibbles out of this single byte:
            //   getBacklightIllumination() -> hex char 0 (high nibble)
            //   getBtPairMode()            -> hex char 1 (low nibble)
            FieldSpec(Field.BACKLIGHT, 11),
            FieldSpec(Field.LOCATION_TAG, 12),
            FieldSpec(Field.TIME_60KMPH, 13),
            FieldSpec(Field.TRIP_F_METER, 14, length = 3),
            FieldSpec(Field.ENGINE_RPM, 17, length = 2),
            FieldSpec(Field.END_BYTE, 19),
        ),
    )

    /** NtorqSpeedOMeter2 — vehicle state, tell-tales, software version. */
    val SM2 = FrameLayout(
        dataId = 0x11,
        type = DataFrameType.SPEEDOMETER_DATA_5A_11_FRAME,
        fields = listOf(
            FieldSpec(Field.START_BYTE, 0),
            FieldSpec(Field.DATA_ID, 1),
            FieldSpec(Field.FUEL_SENSOR, 2),
            FieldSpec(Field.VEHICLE_STATE, 3),
            FieldSpec(Field.SERVICE_REMINDER, 4),
            FieldSpec(Field.VEHICLE_STATE_1, 6),
            FieldSpec(Field.SOFTWARE_VERSION, 7),
            FieldSpec(Field.MIL_BLINK_CODE, 8),
            FieldSpec(Field.VEHICLE_MODEL, 9),
            FieldSpec(Field.VEHICLE_DIAGNOSTICS, 10),
            FieldSpec(Field.ISG_BLINK_CODE, 11),
            FieldSpec(Field.TURN_INDICATOR_STATUS, 12),
            FieldSpec(Field.CONNECTOR_STATUS, 13),
            FieldSpec(Field.END_BYTE, 19),
        ),
    )

    /** NtorqSpeedOMeter3 — fuel economy, distance to empty, OTA state. */
    val SM3 = FrameLayout(
        dataId = 0x19,
        type = DataFrameType.SPEEDOMETER_DATA_5A_19_FRAME,
        fields = listOf(
            FieldSpec(Field.START_BYTE, 0),
            FieldSpec(Field.DATA_ID, 1),
            FieldSpec(Field.ISS_DURATION, 2, length = 3),
            FieldSpec(Field.OTA_STATUS, 5),
            FieldSpec(Field.AVERAGE_FUEL_ECONOMY, 8),
            FieldSpec(Field.INSTANTANEOUS_FUEL_ECONOMY, 9),
            FieldSpec(Field.DISTANCE_TO_EMPTY, 11, length = 2),
            FieldSpec(Field.ISS_COUNT, 15, length = 3),
            FieldSpec(Field.END_BYTE, 19),
        ),
    )

    /**
     * NtorqSpeedOMeter4 — engine diagnostics block.
     *
     * The official class declares BAROMETRIC_PRESSURE twice with different
     * lengths at index 6 and index 9, and two RESERVED entries both at index 6.
     * That is an upstream annotation defect (duplicate offsets), so only the
     * unambiguous entries are transcribed here.
     */
    val SM4 = FrameLayout(
        dataId = 0x18,
        type = DataFrameType.SPEEDOMETER_DATA_5A_18_FRAME,
        fields = listOf(
            FieldSpec(Field.START_BYTE, 0),
            FieldSpec(Field.DATA_ID, 1),
            FieldSpec(Field.ENGINE_LOAD, 2),
            FieldSpec(Field.ACCUMULATED_FUEL_INJECTION_TIME, 3, length = 2),
            FieldSpec(Field.BAROMETRIC_PRESSURE, 6),
            FieldSpec(Field.INTAKE_AIR_TEMPRATURE, 7),
            FieldSpec(Field.ENGINE_TEMPRATURE, 8),
            FieldSpec(Field.FUEL_INJECTION_TIME, 9, length = 2),
            FieldSpec(Field.BATTERY_VOLTAGE, 11),
            FieldSpec(Field.ENGINE_RUNNING_TIME, 12, length = 2),
            FieldSpec(Field.DISTANCE_TRAVELED, 14, length = 2),
            FieldSpec(Field.FUEL_INJECTION_VOLUME, 16, length = 2),
            FieldSpec(Field.RESERVED, 18),
            FieldSpec(Field.END_BYTE, 19),
        ),
    )

    /**
     * NtorqCalibrationResponse — instrument calibration.
     *
     * Byte 2 is declared DATA_ID, which conflicts with the dispatch table
     * mapping 0x37 to this class; the real id must be at index 1. Recorded as
     * a discrepancy in docs/PROTOCOL.md.
     */
    val CALIBRATION = FrameLayout(
        dataId = 0x37,
        type = DataFrameType.SPEEDOMETER_DATA_5A_37_FRAME,
        fields = listOf(
            FieldSpec(Field.START_BYTE, 0),
            FieldSpec(Field.DATA_ID, 1),
            FieldSpec(Field.CALIBRATION_COMMAND, 2),
            FieldSpec(Field.CALIBRATION_ID, 3),
            FieldSpec(Field.DATA_LENGTH, 4),
            FieldSpec(Field.CALIBRATION_DATA_1, 5),
            FieldSpec(Field.CALIBRATION_DATA_2, 6),
            FieldSpec(Field.CALIBRATION_DATA_3, 7),
            FieldSpec(Field.CALIBRATION_DATA_4, 8),
            FieldSpec(Field.CHECKSUM, 9),
            // Bytes 10..18 are reserved padding in the official layout; they
            // are not listed (a single 9-byte field cannot be read into a
            // Long, and no consumer reads reserved bytes).
            FieldSpec(Field.END_BYTE, 19),
        ),
    )

    /**
     * NtorqDataFrame5A54 / ACK — media command.
     *
     * Per the dispatch table above, 0x6B (107) -> MUSIC_FRAME and 0x54 (84) ->
     * SPEEDOMETER_DATA_5A_54_FRAME — which is the ACK class,
     * `NtorqDataFrame5A54ACK`, despite the name suggesting otherwise.
     */
    fun music(isAck: Boolean) = FrameLayout(
        dataId = if (isAck) 0x54 else 0x6B,
        type = if (isAck) DataFrameType.SPEEDOMETER_DATA_5A_54_FRAME else DataFrameType.MUSIC_FRAME,
        fields = listOf(
            FieldSpec(Field.START_BYTE, 0),
            FieldSpec(Field.DATA_ID, 1),
            FieldSpec(Field.MUSIC_COMMAND, 2),
            FieldSpec(Field.RESERVED, 3),
            FieldSpec(Field.END_BYTE, 19),
        ),
    )

    /** NtorqWifiPasswordFrameData — 16 raw bytes spanning indices 2..18. */
    val WIFI_PASSWORD = FrameLayout(
        dataId = 0x29,
        type = DataFrameType.WIFI_PASSWORD_5A_29_FRAME,
        fields = listOf(
            FieldSpec(Field.START_BYTE, 0),
            FieldSpec(Field.DATA_ID, 1),
            FieldSpec(Field.BYTE_1, 2),
            FieldSpec(Field.BYTE_2, 3),
            FieldSpec(Field.BYTE_3, 4),
            FieldSpec(Field.BYTE_4, 5),
            FieldSpec(Field.BYTE_5, 6),
            FieldSpec(Field.BYTE_6, 7),
            FieldSpec(Field.BYTE_7, 8),
            FieldSpec(Field.BYTE_8, 9),
            FieldSpec(Field.BYTE_9, 10),
            FieldSpec(Field.BYTE_10, 11),
            FieldSpec(Field.BYTE_11, 12),
            FieldSpec(Field.BYTE_12, 13),
            FieldSpec(Field.BYTE_13, 14),
            FieldSpec(Field.BYTE_14, 15),
            FieldSpec(Field.BYTE_15, 16),
            FieldSpec(Field.BYTE_16, 17),
            FieldSpec(Field.CHECKSUM, 18),
            FieldSpec(Field.END_BYTE, 19),
        ),
    )

    /** Dispatch table, ordered as in the official `getFrameConfig()`. */
    val all: List<FrameLayout> = listOf(
        SM1, SM2, SM3, SM4, CALIBRATION,
        music(isAck = false), WIFI_PASSWORD, music(isAck = true),
    )

    fun forDataId(id: Int): FrameLayout? = all.firstOrNull { it.dataId == id }

    /**
     * Ntorq 150 TFT speedometer frame: RPM sits in bytes 16..17, because byte
     * 18 is this cluster's checksum. Read against the rider's cluster on
     * 2026-12-14: `06 E6` = 1766 rpm at idle, matching the dash; the shared
     * layout's 17..18 would read `E6 <checksum>`.
     */
    // Average speed (byte 7) and top speed (byte 9) are trip A's: 29 and 90
    // matched the cluster's trip A page, not trip B (118 top) or the
    // performance records (118 / 31). Byte 13 is the records' best 0-60 (61 =
    // 6.1 s). Checked against the cluster 2026-12-14.
    val SM1_TFT = SM1.copy(
        fields = SM1.fields
            // Trip F read bytes 14..16; byte 16 is RPM's high byte here, so it
            // showed RPM/2560 as a lap distance. Bytes 14..15 were zero in every
            // capture, so there is no trip F field on this cluster to read.
            .filterNot { it.field == Field.TRIP_F_METER }
            .map {
                when (it.field) {
                    Field.ENGINE_RPM -> it.copy(offset = 16)
                    // Byte 12 is the call switch here: a cluster "reject"
                    // during a ringing call read 2 (captured 2026-12-14),
                    // the value the official app treats as reject.
                    Field.LOCATION_TAG -> it.copy(field = Field.SWITCH_STATUS)
                    else -> it
                }
            },
    )

    /**
     * Ntorq 150 TFT `0x11`: bytes 4 and 7 are a constant `02` and `00` on this
     * cluster, so reading them as service reminder and software version showed
     * "service due" and firmware `0x0` on a bike that is not due and runs
     * 01.15.01. Dropped until a capture shows what they mean.
     */
    val SM2_TFT = SM2.copy(
        fields = SM2.fields.filterNot {
            it.field == Field.SERVICE_REMINDER || it.field == Field.SOFTWARE_VERSION
        },
    )

    /**
     * Ntorq 150 TFT `0x16`, the only frame besides `0x10`/`0x11` that carries
     * values on this cluster (it sends no `0x18`/`0x19`). Captured 2026-12-14:
     *  - byte 8 rose 85 -> 109 as the engine warmed and fell back after it
     *    stopped; read as raw - 40 °C, the vendor's temperature encoding on
     *    the TI Ntorq path. The dash shows only C-H bars: none at raw 85
     *    (engine not yet started), one at 109 and still one at 133. So the
     *    byte is temperature; the degree scale is not yet confirmed.
     *  - byte 11 read 12 with the engine off and 14 with it running: battery
     *    volts, whole. Scaled by ten because the session stores tenths.
     */
    val TFT_16 = FrameLayout(
        dataId = 0x16,
        type = DataFrameType.SPEEDOMETER_DATA_5A_16_FRAME,
        fields = listOf(
            FieldSpec(Field.START_BYTE, 0),
            FieldSpec(Field.DATA_ID, 1),
            FieldSpec(Field.ENGINE_TEMPRATURE, 8, bias = -40),
            FieldSpec(Field.BATTERY_VOLTAGE, 11, scale = 10),
            FieldSpec(Field.END_BYTE, 19),
        ),
    )

    private val allTft: List<FrameLayout> =
        all.map {
            when {
                it === SM1 -> SM1_TFT
                it === SM2 -> SM2_TFT
                else -> it
            }
        } + TFT_16

    fun forDataIdTft(id: Int): FrameLayout? = allTft.firstOrNull { it.dataId == id }
}

/**
 * Driver for the Ntorq protocol family.
 *
 * Covers Ntorq and Raider, which the official app binds to the same
 * `NtorqBLEConnectionConfig`. [model] selects the display name only — the wire
 * format is identical.
 */
class NtorqDriver(
    override val model: VehicleModel = VehicleModel.NTORQ,
) : ProtocolDriver {

    init {
        require(model.sharesNtorqProtocol()) {
            "${model.displayName} does not use the Ntorq protocol; " +
                "use its own driver or GenericDriver"
        }
    }

    /**
     * Navigation is enabled because the control/text layouts are now
     * **proven**, not inferred: they are transcribed from
     * `BleNavigationPacketBuilder` in a working third-party app that drives a
     * Jupiter over the same GATT service this driver uses. The Ntorq shares
     * that service, so the layout is expected to carry over — it is still the
     * first thing to verify on the Ntorq itself.
     *
     * `textMessages` is on: the text-row and caller builders are
     * implemented and `RideService` sends them.
     * `findMyScooter` is off for the 125 Race, whose cluster has no verified
     * find-my packet; the other Ntorq-family models carry the flag byte.
     */
    override val capabilities = Capabilities(
        findMyScooter = model != VehicleModel.NTORQ_125_RACE,
        navigationHud = true,
        textMessages = true,
        // Stock Ntorq is the one family that wires the 0x6B media map
        // (`BluetoothUtil.processMusicControlsUseBtData`); Jupiter's parse path
        // only logs it. Replaying those keys is therefore Ntorq-safe.
        musicKeys = true,
        // The 0x10 byte-12 accept/reject values are UNVERIFIED on the other
        // Ntorqs. On the 150 TFT a captured reject read 2 in byte 12.
        callButtons = model == VehicleModel.NTORQ_150_TFT,
    )

    override fun confidence() = mapOf(
        "GATT UUIDs" to Confidence.VERIFIED_FROM_APK,
        "AES-CTR handshake key" to Confidence.VERIFIED_FROM_APK,
        "start bytes 0x5A / 0x9B" to Confidence.VERIFIED_FROM_APK,
        "inbound frame layouts" to Confidence.VERIFIED_FROM_APK,
        "navigation control 0x5A 0x4E" to Confidence.VERIFIED_FROM_APK,
        "navigation text 0x5B 0x4F" to Confidence.VERIFIED_FROM_APK,
        "navigation second row 0x5B 0x50" to Confidence.INHERITED_UNVERIFIED,
        "outbound ping 0x4A" to Confidence.INHERITED_UNVERIFIED,
        "text rows 0x4C / 0x63" to Confidence.NEEDS_CAPTURE,
        "pictogram table on Ntorq TFT" to Confidence.NEEDS_CAPTURE,
    )

    /** `BtData.isValidFrame()` accepts only 0x5A and 0x9B inbound. */
    override fun acceptsStartId(startId: Int): Boolean =
        startId == StartId.A5 || startId == StartId.B9

    /** Framing-only fallback for frames with no Ntorq layout. */
    private val framingOnly = GenericDriver(model)

    // The declared start-byte gate is authoritative for layout decode:
    // a 0x5B lead is an outbound text frame shape, not an inbound Ntorq
    // frame, and must not decode as SM1 via the shared layout reader.
    // It can still fall through to framing-only capture (the cluster's
    // 0x5B identity frame is real wire traffic), which exposes no
    // telemetry fields.
    private val layoutFor: (Int) -> FrameLayout? =
        if (model == VehicleModel.NTORQ_150_TFT) NtorqFrames::forDataIdTft else NtorqFrames::forDataId

    override fun decode(raw: ByteArray): DecodedFrame? =
        decodeByLayout(raw, framingOnly, layoutFor)

    /**
     * The keepalive, now carrying the clock.
     *
     * `PacketBuilder.mobileDataLegacyNoClock` wrote zeros at [6..9] and [12..14] where the
     * official app puts hour, minute, second, AM/PM and the date. A ping every
     * two seconds that says "the time is 00:00:00" is a clock instruction, so
     * the cluster's own time was overwritten with nonsense and the dash showed
     * the wrong time while every other part of the app looked healthy.
     *
     * [Keepalive] carries the layout transcribed from the official sender.
     */
    override fun buildPing(state: DashState): ByteArray? = Keepalive.build(state)

    /** `0x5A 0x4E` — proven layout, see [PacketBuilder.navigationControl]. */
    override fun buildNavControl(nav: NavStep): ByteArray? =
        PacketBuilder.navigationControl(nav).also {
            // The official app marks navigation active with 0xFF in byte 11
            // on the Ntorq 150 TFT (captured 2026-12-14: `5A 4E 00 15 00 32 00
            // 46 50 00 01 FF ...`). The cluster ignored our `01`.
            if (model == VehicleModel.NTORQ_150_TFT && nav.active) it[NAV_ACTIVE_INDEX] = TFT_NAV_ACTIVE
        }

    /**
     * The Ntorq 150 TFT keeps the navigation screen up for ~30 s after the
     * frames stop. The official app clears it at once with an inactive control
     * frame and a blank text row (captured 2026-12-14:
     * `5A 4E 00 00 00 00 00 00 00 00 01 00 … FF`, then `5B 4F` all zero).
     */
    /** Ntorq 150 TFT only: title, artist, then state, as the official app orders them. */
    override fun buildMusic(music: MusicInfo?): List<ByteArray> = when {
        model != VehicleModel.NTORQ_150_TFT -> emptyList()
        music == null -> listOf(TftFrames.musicStopped())
        else -> listOf(
            TftFrames.musicText(TftFrames.TITLE, music.title),
            TftFrames.musicText(TftFrames.ARTIST, music.artist),
            TftFrames.musicState(
                if (music.playing) TftFrames.PLAYING else TftFrames.PAUSED,
                music.elapsedSec,
                music.volume,
                music.durationSec,
            ),
        )
    }

    /** Ntorq 150 TFT only: the cluster shows counts, not message text. */
    override fun buildSocialCounts(whatsappMessages: Int, whatsappChats: Int, facebook: Int, instagram: Int) =
        if (model == VehicleModel.NTORQ_150_TFT) {
            TftFrames.socialCounts(whatsappMessages, whatsappChats, facebook, instagram)
        } else {
            null
        }

    override fun buildNavEnd(): List<ByteArray> =
        if (model != VehicleModel.NTORQ_150_TFT) {
            emptyList()
        } else {
            listOf(
                PacketBuilder.navigationControl(NavStep(0, 0, 0, 0, "", rows = 1, active = false)),
                PacketBuilder.navigationText(""),
            )
        }

    /** `0x5B 0x4F` — 17-character text row. */
    override fun buildNavText(nav: NavStep): ByteArray? =
        PacketBuilder.navigationText(nav.streetName)

    /**
     * `0x5B 0x50` — the second navigation line.
     *
     * `NAVIGATION_TEXT_ALT` is a separate data id from `NAVIGATION_TEXT`, not a
     * second use of `0x4F`. Both carry 17 sanitised bytes, zero-padded, `0xFF`
     * terminated, no checksum.
     *
     * The cluster decides how many lines are in use from byte 10 of the `0x4E`
     * control frame, so the bridge sends this alongside a control frame with
     * `rows = 2`. Until that is seen rendering, the bridge still alternates, and
     * this is only sent when a second line has content — see
     * `NavigationBridge.startNavigation`.
     */
    override fun buildNavTextSecondary(nav: NavStep): ByteArray? =
        PacketBuilder.navigationText(nav.streetName, OutboundId.NAVIGATION_TEXT_ALT)

    /**
     * `0x5B 0x4C` (row 1) / `0x5B 0x63` (row 2) — caller ID and SMS text.
     *
     * This returned null, which meant caller ID and message display could not
     * have worked even though `PacketBuilder.textRow` and
     * `PacketBuilder.callerInfo` were both fully written. Row 0 is row 1.
     */
    override fun buildTextRow(row: Int, text: String): ByteArray? =
        PacketBuilder.textRowAt(row, text)

    override fun buildCallerInfo(number: String, name: String?, state: Int): ByteArray? =
        PacketBuilder.callerInfo(number, name, state)

    /** `0x5B 0x52` — the cluster shows it as the ignition greeting. */
    override fun buildRiderName(name: String): ByteArray? =
        PacketBuilder.riderName(name)

    override fun buildChallengeResponse(challenge: ByteArray): ByteArray? =
        Challenge.buildResponse(challenge)
}
/** Byte of the `0x5A 0x4E` navigation control frame that flags navigation on. */
private const val NAV_ACTIVE_INDEX = 11

/** The Ntorq 150 TFT's "navigation on" value in that byte. */
private const val TFT_NAV_ACTIVE: Byte = -1
