// Per-model protocol driver.
//
// One implementation per vehicle family. The shared BLE transport knows
// nothing about packet layouts; everything model-specific lives behind this
// interface so that adding a model never touches the transport.

package dev.tvsopen.protocol

/**
 * Frame layouts per model.
 *
 * The official app hardcodes a byte->meaning map inside each generated
 * parser (`NtorqSpeedOMeter1`, `JupiterSpeedOMeter1`, …). We keep the same
 * shape but make it declarative data so a partially-verified model is
 * explicit rather than half-guessed.
 */
interface ProtocolDriver {
    val model: VehicleModel
    val capabilities: Capabilities

    /** Human-readable provenance of each fact, surfaced in the UI. */
    fun confidence(): Map<String, Confidence>

    // ---- inbound ----

    /**
     * Which start bytes this model leads frames with. The generic profile
     * accepts all observed ones so an unrecognised model still streams.
     */
    fun acceptsStartId(startId: Int): Boolean

    /** Decode an inbound frame, or null if it is not one this model emits. */
    fun decode(raw: ByteArray): DecodedFrame?

    /**
     * Every telemetry field this model documents, for trip recording. Null for
     * a model with no catalog yet; such a model records no HUD telemetry.
     */
    val signalCatalog: SignalCatalog? get() = null

    // ---- outbound ----

    /** Keepalive packet sent continuously to hold the link and feed the dash. */
    fun buildPing(state: DashState): ByteArray?

    /**
     * Navigation control packet. Null when [Capabilities.navigationHud] is false.
     *
     * Layout (proven on the Jupiter; expected to carry to Ntorq/Raider since
     * the GATT service is shared): `0x5A 0x4E`, distance, ETA, remaining
     * distance, pictogram, row count, active flag, padding, `0xFF`. No checksum.
     */
    fun buildNavControl(nav: NavStep): ByteArray?

    /**
     * Navigation text packet. Null when the model has no text channel.
     *
     * `0x5B 0x4F`, 17 characters, zero-padded, `0xFF` terminator. No checksum.
     */
    fun buildNavText(nav: NavStep): ByteArray?

    /**
     * The cluster's second navigation text line.
     *
     * `0x5B 0x50` (`NAVIGATION_TEXT_ALT`), same 17-character shape as
     * [buildNavText]. Null by default: a driver that has only proved one row
     * returns null and the bridge falls back to alternating a single row, which
     * is what the Ntorq did until this was transcribed.
     *
     * The control frame's row-count byte (`b[10]`) is what tells the cluster both
     * lines are populated, so a driver returning a second row must also report
     * `rows = 2` on the [NavStep] it passes to [buildNavControl].
     */
    fun buildNavTextSecondary(nav: NavStep): ByteArray? = null

    /** Plain 17-char text row for caller ID / song titles / notifications. */
    fun buildTextRow(row: Int, text: String): ByteArray?

    /**
     * Caller ID for the cluster's incoming-call display.
     *
     * Null when the model has no caller display. Separate from [buildTextRow]
     * because the caller row has its own data id. [state] is passed through,
     * but no current builder encodes it in the frame.
     */
    fun buildCallerInfo(number: String, name: String?, state: Int): ByteArray? = null

    /**
     * Caller ID as the Jupiter cluster actually expects it: a three-packet
     * `0x43` sequence (national number, country code, contact name).
     *
     * Defaults to wrapping [buildCallerInfo] so a driver that only knows the
     * single-row form keeps working.
     */
    fun buildCallerFrames(
        number: String,
        countryCode: String?,
        name: String?,
    ): List<ByteArray> =
        buildCallerInfo(number, name, Command.CALL_RINGING)?.let { listOf(it) } ?: emptyList()

    /**
     * Frames that take navigation off the cluster at once when the route
     * ends. Empty when the cluster only times the screen out itself.
     */
    fun buildNavEnd(): List<ByteArray> = emptyList()

    /**
     * Music screen frames for [music], or the "stopped" frames when null.
     * Empty when this cluster has no music screen we can drive.
     */
    fun buildMusic(music: MusicInfo?): List<ByteArray> = emptyList()

    /**
     * Unread-notification counts. Null when the cluster shows message text
     * instead, in which case [buildSms] is used.
     */
    fun buildSocialCounts(whatsappMessages: Int, whatsappChats: Int, facebook: Int, instagram: Int): ByteArray? =
        null

    /** `0x50` pictogram-by-name frame. 21 bytes; Jupiter only. */
    fun buildPictogram(name: String): ByteArray? = null

    /** `0x61` / `0x62` / `0x65` music metadata. Null when unsupported. */
    fun buildMediaMeta(dataId: Int, text: String): ByteArray? = null

    /** `0x5A 0xF1` cluster brightness, level 1..5. */
    fun buildBrightness(level: Int): ByteArray? = null

    /** `0x22` first-connection user id. Never sent automatically. */
    fun buildUserId(id: Long): ByteArray? = null

    /** `0x53` SMS notification. Model-gated upstream; off by default. */
    fun buildSms(text: String): ByteArray? = null

    /** `0x60` music play/pause state. */
    fun buildPlayPauseState(stateByte: Int): ByteArray? = null

    /**
     * Rider-name frame for the cluster greeting (`0x5B 0x52`).
     *
     * Null when the model has no greeting display. The ID is verified three
     * ways against the official app (see [PacketBuilder.riderName]); the only
     * thing a driver decides is whether its cluster renders it.
     */
    fun buildRiderName(name: String): ByteArray? = null

    // ---- handshake ----

    /**
     * Respond to a challenge frame. Returns null when the model has no
     * handshake (the TechEnclave consensus is that some units do not).
     */
    fun buildChallengeResponse(challenge: ByteArray): ByteArray?
}

/** Confidence attached to every reverse-engineered fact. */
enum class Confidence {
    /** Confirmed by the official DEX. */
    VERIFIED_FROM_APK,

    /** Documented by the Jupiter report, assumed shared. Untested here. */
    INHERITED_UNVERIFIED,

    /** Placeholder pending hardware capture. */
    NEEDS_CAPTURE,
}

/** Phone-side state mirrored into the cluster. */
data class DashState(
    val timeMillis: Long,
    val batteryBars: Int = 0,   // 0..5
    val signalBars: Int = 0,   // 0..5
    val temperatureC: Int = 25,
    /** False when [temperatureC] is just the default, not a real reading. */
    val temperatureKnown: Boolean = false,
    val networkCode: Int = 0x04,
    val findMyScooter: Boolean = false,
    /** Official ping bytes [4]/[5]; unused by the enriched layout. */
    val incomingCall: Boolean = false,
    val callMuted: Boolean = false,
    /** Phone 24-hour clock preference, used by U368 `5B 4A` clock sync. */
    val is24Hour: Boolean = false,
)

/** One navigation instruction, provider-agnostic. */
data class NavStep(
    val distanceToTurnMeters: Int,
    val etaMinutes: Int,
    val remainingDistanceMeters: Int,
    val pictogram: Int,
    val streetName: String,
    val rows: Int = 1,
    /** Mirrors the control frame's active flag at index 11. */
    val active: Boolean = true,
)

/**
 * Driver registry. Models without a dedicated driver fall back to
 * [GenericDriver], which decodes framing only — enough to prove the link works
 * and to capture raw frames for later analysis.
 */
object DriverRegistry {
    private val drivers = mutableListOf<ProtocolDriver>()

    fun register(driver: ProtocolDriver) {
        drivers.removeAll { it.model == driver.model }
        drivers += driver
    }

    fun forModel(model: VehicleModel): ProtocolDriver =
        drivers.firstOrNull { it.model == model } ?: GenericDriver(model)
}

/**
 * Inbound decode shared by the layout-table drivers.
 *
 * The driver's own start-byte gate decides whether [layoutFor] is consulted at
 * all; a frame with no matching layout (or a lead the driver does not accept)
 * falls through to [framingOnly], which exposes no telemetry fields.
 */
internal fun ProtocolDriver.decodeByLayout(
    raw: ByteArray,
    framingOnly: GenericDriver,
    layoutFor: (dataId: Int) -> FrameLayout?,
): DecodedFrame? {
    if (raw.size < 2) return null
    val dataId = raw[1].toInt() and Wire.BYTE_MASK
    val layout = if (acceptsStartId(raw[0].toInt() and Wire.BYTE_MASK)) layoutFor(dataId) else null
    return layout?.decode(raw) ?: framingOnly.decode(raw)
}

/**
 * Framing-only driver: validates the fixed 20-byte shape (start byte and
 * terminator), exposes the data ID, and decodes nothing model-specific.
 * This is the honest default for a model nobody has reverse engineered yet.
 * It deliberately applies no checksum: SmartXonnect frames carry none on
 * the paths this driver serves.
 */
internal class GenericDriver(
    override val model: VehicleModel,
) : ProtocolDriver {

    override val capabilities = Capabilities(
        findMyScooter = false,
        navigationHud = false,
        textMessages = false,
    )

    override fun confidence() = mapOf(
        "framing" to Confidence.VERIFIED_FROM_APK,
        "payload layout" to Confidence.NEEDS_CAPTURE,
    )

    override fun acceptsStartId(startId: Int): Boolean =
        startId == StartId.A5 || startId == StartId.B5 ||
            startId == StartId.B9 || startId == StartId.A9

    override fun decode(raw: ByteArray): DecodedFrame? {
        // Same fixed shape as every other SmartXonnect frame. Without this a
        // truncated or unterminated frame still produced a DecodedFrame and
        // refreshed telemetry freshness in Session.
        if (raw.size != Wire.FRAME_SIZE) return null
        if ((raw[Wire.END_INDEX].toInt() and 0xFF) != Wire.END) return null
        if (!acceptsStartId(raw[0].toInt() and 0xFF)) return null
        return DecodedFrame(
            startId = raw[0].toInt() and 0xFF,
            dataId = raw[1].toInt() and 0xFF,
            fields = mapOf(0 to Field.START_BYTE, 1 to Field.DATA_ID),
            values = mapOf(0 to (raw[0].toLong() and 0xFF), 1 to (raw[1].toLong() and 0xFF)),
            raw = raw,
        )
    }

    override fun buildPing(state: DashState): ByteArray? = null
    override fun buildNavControl(nav: NavStep): ByteArray? = null
    override fun buildNavText(nav: NavStep): ByteArray? = null
    override fun buildTextRow(row: Int, text: String): ByteArray? = null
    override fun buildChallengeResponse(challenge: ByteArray): ByteArray? = null
}