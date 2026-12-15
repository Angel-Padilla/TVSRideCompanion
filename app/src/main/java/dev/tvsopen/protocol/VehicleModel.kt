// Universal vehicle model abstraction.
//
// The official TVS Connect app splits its protocol code one package per model
// (protocol/ntorq, protocol/jupiter, protocol/apache, protocol/raider,
// protocol/u388, u399, u467, u546) with a shared core in protocol/ and a
// per-model GATT configuration in bikes/ (the *BLEConnectionConfig classes).
//
// We keep that shape: one shared core, one small driver per model, selected at
// runtime. A model with no driver yet still connects and reports raw frames.

package dev.tvsopen.protocol

enum class VehicleModel(
    val id: String,
    val displayName: String,
) {
    /**
     * The owner's own vehicle, corrected 2026-10-13.
     *
     * It was being shown as "Ntorq 150 (SX)" — the entry below — because the
     * enum had no 125 variant, so every screen and the stored preference named
     * a bike the rider does not own. The *wire protocol is unchanged*: this
     * shares `NtorqBLEConnectionConfig` exactly as [sharesNtorqProtocol]
     * describes, and the byte offsets were already corroborated against this
     * cluster from a photograph of its display (`docs/NAVIGATION.md`). So this
     * is a naming fix, not a new frame table.
     */
    NTORQ_125_RACE("ntorq125race", "Ntorq 125 Race"),
    NTORQ("ntorq", "Ntorq 150 (SX)"),

    /**
     * Ntorq 150 with the 5-inch TFT cluster: vendor `U_577_PREMIUM`
     * ("U577-Premium(TLE)"), vehicle id 38. Same frame tables as the Ntorq
     * driver, but every frame is scrambled on the air; see [frameCodec].
     */
    NTORQ_150_TFT("ntorq150tft", "Ntorq 150 TFT"),
    JUPITER_110("jupiter110", "Jupiter 110"),
    JUPITER_125("jupiter125", "Jupiter 125"),
    APACHE_160("apache160", "Apache RTR 160"),
    APACHE_180("apache180", "Apache RTR 180"),
    RONIN_U368("ronin_u368", "Ronin 225 (read-only)"),

    /**
     * Shares `NtorqBLEConnectionConfig` upstream — see [sharesNtorqProtocol].
     * Separate model, identical wire protocol.
     */
    RAIDER_125("raider125", "Raider 125"),
    RAIDER_180("raider180", "Raider 180"),

    U388("u388", "U388"),
    U399("u399", "U399"),
    IQUBE("iqube", "iQube"),
    UNKNOWN("unknown", "Unknown SmartXonnect vehicle");

    /**
     * Models the official app binds to `NtorqBLEConnectionConfig`.
     *
     * Transcribed from `com.tvs.bike.core.BikeVariants`, whose
     * `getConnectionConfiguration()` returns `NtorqBLEConnectionConfig` for
     * *both* Ntorq and Raider. There is no `RaiderBLEConnectionConfig`, and
     * `protocol/raider` only adds `5A54ACK`/`5A6B`/`5A9D` frames — a
     * superset, not a separate protocol. So the Ntorq driver serves Raider too.
     */
    fun sharesNtorqProtocol(): Boolean =
        this == NTORQ || this == NTORQ_125_RACE || this == NTORQ_150_TFT ||
            this == RAIDER_125 || this == RAIDER_180

    /** How this model's frames are transformed on the air. */
    internal fun frameCodec(): FrameCodec = when (this) {
        NTORQ_150_TFT -> FrameCodec.Ntorq150Tft
        RONIN_U368 -> FrameCodec.RoninU368
        else -> FrameCodec.Plain
    }

    companion object {
        /** The rider's own bike. Every entry point must agree on this. */
        val DEFAULT_MODEL = NTORQ_125_RACE

        /**
         * Best-effort match from a advertised local name / model string.
         * Returns [UNKNOWN] rather than throwing — the driver registry then
         * falls back to the generic profile.
         */
        fun detect(name: String?): VehicleModel {
            val n = name?.uppercase() ?: return UNKNOWN
            return when {
                // The rider's own cluster is the 125. Name-only detection had
                // been naming it "Ntorq 150 (SX)" since before the 125 existed.
                n.contains("NTORQ") -> NTORQ_125_RACE
                n.contains("JUPITER") -> JUPITER_125
                n.contains("RONIN") || n.contains("U368") -> RONIN_U368
                n.contains("APACHE") -> APACHE_160
                n.contains("RAIDER") -> RAIDER_125
                n.contains("IQUBE") -> IQUBE
                n.contains("U388") -> U388
                n.contains("U399") -> U399
                else -> UNKNOWN
            }
        }
    }
}

/**
 * Capabilities a given model/driver combination actually implements.
 *
 * Deliberately explicit rather than assumed: each driver states its own flags
 * and the defaults here are conservative. The Ntorq and Jupiter drivers both
 * report navigation and text messages true; the generic driver reports them
 * false, and the UI hides a feature whose flag is false instead of sending
 * packets the cluster may reject.
 */
data class Capabilities(
    val findMyScooter: Boolean = true,
    val navigationHud: Boolean = false,
    val textMessages: Boolean = false,
    /** Cluster sends media-key commands on 0x6B, replayed via AudioManager. */
    val musicKeys: Boolean = false,
    /** Cluster sends the call switch on 0x10 byte 12 (accept / reject). */
    val callButtons: Boolean = false,
    /** The link needs the 0x4A presence packet every couple of seconds. */
    val keepalive: Boolean = true,
    /**
     * Fuel reading is the low nibble of 0x10 byte 6 (125-family) rather than
     * the raw byte (110-family). Dex-verified split behind `JUPITER_U566`.
     */
    val fuelLowNibble: Boolean = true,
)

/**
 * A decoded telemetry frame. [fields] maps byte offsets to semantic names so
 * models that pack the same quantity at different offsets can share one parser.
 */
data class DecodedFrame(
    val startId: Int,
    val dataId: Int,
    val fields: Map<Int, Field>,
    val values: Map<Int, Long>,
    val raw: ByteArray,
) {
    // Built once per frame: Session reads about twenty fields from each one.
    // A field declared at two offsets keeps the first, as the scan it replaced did.
    private val byField: Map<Field, Long> = HashMap<Field, Long>().also { map ->
        for ((offset, value) in values) {
            fields[offset]?.let { map.putIfAbsent(it, value) }
        }
    }

    fun field(name: Field): Long? = byField[name]

    override fun equals(other: Any?): Boolean =
        this === other || (other is DecodedFrame && startId == other.startId &&
            dataId == other.dataId && fields == other.fields && values == other.values)

    override fun hashCode(): Int =
        (((startId * 31 + dataId) * 31 + fields.hashCode()) * 31 + values.hashCode())

    companion object {
        internal val IGNITION_OFF = DecodedFrame(0, 0, emptyMap(), emptyMap(), ByteArray(0))
    }
}