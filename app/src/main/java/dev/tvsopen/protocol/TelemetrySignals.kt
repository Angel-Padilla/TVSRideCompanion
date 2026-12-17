package dev.tvsopen.protocol

import kotlin.math.truncate

/**
 * How a signal's integer is read out of a decoded 20-byte frame.
 *
 * A read returns the raw integer only. Units and scaling belong to the
 * [SignalDef], so a trip can store raw samples and a later catalog revision can
 * still tell which interpretation an export used.
 */
sealed interface ByteRead {
    val offset: Int

    /** Number of bytes this read covers, starting at [offset]. */
    val length: Int

    /** The raw integer, or null when [frame] is too short to hold it. */
    fun read(frame: ByteArray): Long?

    /** Big-endian unsigned integer. */
    data class Unsigned(override val offset: Int, override val length: Int = 1) : ByteRead {
        override fun read(frame: ByteArray): Long? = bigEndian(frame, offset, length, signed = false)
    }

    /** Big-endian two's-complement integer, as the vendor's `BigInteger(byte[])`. */
    data class Signed(override val offset: Int, override val length: Int = 1) : ByteRead {
        override fun read(frame: ByteArray): Long? = bigEndian(frame, offset, length, signed = true)
    }

    /** One bit, 0 being the least significant. Reads 0 or 1. */
    data class Bit(override val offset: Int, val bit: Int) : ByteRead {
        override val length: Int get() = 1
        override fun read(frame: ByteArray): Long? =
            frame.getOrNull(offset)?.let { (((it.toInt() and Wire.BYTE_MASK) shr bit) and 1).toLong() }
    }

    /** The high or low four bits of one byte. */
    data class Nibble(override val offset: Int, val high: Boolean) : ByteRead {
        override val length: Int get() = 1
        override fun read(frame: ByteArray): Long? = frame.getOrNull(offset)?.let {
            val b = it.toInt() and Wire.BYTE_MASK
            (if (high) b shr NIBBLE_BITS else b and NIBBLE_MASK).toLong()
        }
    }

    private companion object {
        const val NIBBLE_BITS = 4
        const val NIBBLE_MASK = 0x0F
        const val MAX_BYTES = 7

        fun bigEndian(frame: ByteArray, offset: Int, length: Int, signed: Boolean): Long? {
            if (length !in 1..MAX_BYTES || offset < 0 || offset + length > frame.size) return null
            var acc = 0L
            for (i in 0 until length) {
                acc = (acc shl Byte.SIZE_BITS) or (frame[offset + i].toLong() and Wire.BYTE_MASK.toLong())
            }
            val signBit = 1L shl (length * Byte.SIZE_BITS - 1)
            return if (signed && (acc and signBit) != 0L) acc - (signBit shl 1) else acc
        }
    }
}

/** What kind of value a signal carries, which decides how it can be shown. */
enum class SignalKind {
    /** A measured or counted quantity: [SignalDef.value] gives the number. */
    NUMBER,

    /** One status bit, 0 or 1. */
    FLAG,

    /** An enumerated or packed code. Unknown codes are kept, never mapped to a known state. */
    CODE,

    /** One byte per clock part, most significant first, e.g. `h:mm` or `h:mm:ss`. */
    CLOCK,
}

/** How far a signal's meaning is established. */
enum class SignalStatus {
    /** Offset and scaling read from the vendor parser. */
    DECODED,

    /**
     * Meaning, unit or byte ownership is open: overlapping fields, parser labels
     * without a confirmed unit, or values that misbehaved in the parked capture.
     * Shown with an experimental or raw label.
     */
    EXPERIMENTAL,
}

/** Ways a HUD element can draw one signal. */
enum class Presentation { VALUE, GAUGE, BAR, THRESHOLD, ICON, EPHEMERAL, MINIMAP }

/**
 * One vehicle telemetry field the HUD can show.
 *
 * [id] is stable across catalog revisions and names its source frame, so the
 * same quantity from two frames stays two signals. The displayed number is
 * `(raw + bias) * scale`, truncated toward zero when [truncate] is set; that
 * is the only place a signal is scaled.
 */
data class SignalDef(
    val id: String,
    val frameId: Int,
    val label: String,
    val read: ByteRead,
    val kind: SignalKind = SignalKind.NUMBER,
    val unit: String? = null,
    val scale: Double = 1.0,
    val bias: Long = 0,
    val truncate: Boolean = false,
    val status: SignalStatus = SignalStatus.DECODED,
    /** Default gauge range in displayed units; null when no gauge makes sense. */
    val gauge: ClosedFloatingPointRange<Double>? = null,
    /** Names for codes whose meaning the vendor parser spells out. */
    val codeLabels: Map<Long, String> = emptyMap(),
    /** Optional explicit presentation set for non-frame virtual widgets such as the GPS mini-map. */
    val presentationOverride: Set<Presentation>? = null,
    /** A sample older than this is treated as missing. */
    val freshnessMillis: Long = DEFAULT_FRESHNESS_MILLIS,
) {
    init {
        require(read.offset >= 2 && read.offset + read.length <= Wire.FRAME_SIZE - 2) {
            "$id reads outside the payload bytes 2..17"
        }
    }

    val presentations: Set<Presentation>
        get() = presentationOverride ?: when {
            kind == SignalKind.FLAG -> setOf(Presentation.VALUE, Presentation.ICON, Presentation.EPHEMERAL)
            kind == SignalKind.NUMBER && gauge != null ->
                setOf(Presentation.VALUE, Presentation.GAUGE, Presentation.BAR, Presentation.THRESHOLD)
            kind == SignalKind.NUMBER || kind == SignalKind.CODE ->
                setOf(Presentation.VALUE, Presentation.THRESHOLD)
            else -> setOf(Presentation.VALUE)
        }

    /** The raw integer this signal holds in [frame], or null if [frame] is another family. */
    fun rawFrom(frame: ByteArray): Long? =
        if (frame.size == Wire.FRAME_SIZE && (frame[1].toInt() and Wire.BYTE_MASK) == frameId) {
            read.read(frame)
        } else {
            null
        }

    /** Displayed number for [raw]. */
    fun value(raw: Long): Double {
        val v = (raw + bias) * scale
        return if (truncate) truncate(v) else v
    }

    /** The vendor's name for [raw], or null for an unnamed or unknown code. */
    fun codeLabel(raw: Long): String? = codeLabels[raw]

    /** Clock parts of [raw], most significant first, for a [SignalKind.CLOCK] signal. */
    fun clockParts(raw: Long): List<Int> =
        (read.length - 1 downTo 0).map { ((raw shr (it * Byte.SIZE_BITS)) and Wire.BYTE_MASK.toLong()).toInt() }

    companion object {
        /** About three periods of the roughly one-second U368 frame families. */
        const val DEFAULT_FRESHNESS_MILLIS = 3_000L
    }
}

/**
 * Every documented telemetry field one vehicle sends, independent of what the
 * live dashboard reduces. A trip stores [id] and [revision] next to its frames;
 * a change to an existing signal's interpretation needs a new revision.
 *
 * [validates] is the vehicle driver's own acceptance test (length, checksum,
 * known family), so recording and replay reject exactly what the live path does.
 */
class SignalCatalog(
    val id: String,
    val revision: Int,
    val model: VehicleModel,
    val signals: List<SignalDef>,
    private val validates: (ByteArray) -> Boolean,
) {
    private val byId: Map<String, SignalDef> = signals.associateBy { it.id }
    private val byFrame: Map<Int, List<SignalDef>> = signals.groupBy { it.frameId }

    init {
        require(byId.size == signals.size) { "duplicate signal id in catalog $id" }
    }

    /** Frame families this catalog describes, ascending. */
    val frameIds: List<Int> = byFrame.keys.sorted()

    fun signal(id: String): SignalDef? = byId[id]

    fun signalsFor(frameId: Int): List<SignalDef> = byFrame[frameId].orEmpty()

    /** True for a well-formed, checksum-valid frame of a family in this catalog. */
    fun accepts(frame: ByteArray): Boolean =
        frame.size == Wire.FRAME_SIZE && (frame[1].toInt() and Wire.BYTE_MASK) in byFrame && validates(frame)

    /** Every signal's raw value in an [accepts]ed [frame], in catalog order; empty otherwise. */
    fun decode(frame: ByteArray): List<Pair<SignalDef, Long>> {
        if (!accepts(frame)) return emptyList()
        return signalsFor(frame[1].toInt() and Wire.BYTE_MASK).mapNotNull { def ->
            def.rawFrom(frame)?.let { def to it }
        }
    }
}

/** Catalogs a stored trip can name. */
object SignalCatalogs {
    val all: List<SignalCatalog> get() = listOf(RoninU368Signals.catalog)

    fun forId(id: String): SignalCatalog? = all.firstOrNull { it.id == id }

    fun forModel(model: VehicleModel): SignalCatalog? = all.firstOrNull { it.model == model }
}
