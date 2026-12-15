package dev.tvsopen.trip

import dev.tvsopen.protocol.SignalDef
import dev.tvsopen.protocol.SignalKind
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Pure formatting of a single HUD signal reading for both preview and export.
 *
 * A missing reading (`raw == null`) produces `hasValue = false` and `valueText = "—"`;
 * it never invents a zero. A genuine zero reading formats as `"0"` or `"0.0"`.
 * Enumerated ([SignalKind.CODE]) fields preserve unknown codes verbatim.
 */
data class FormattedHudReading(
    val label: String,
    val valueText: String,
    val unitText: String?,
    val hasValue: Boolean,
    /** Normalized `0..1` fill when the signal defines a gauge range and [hasValue] is true. */
    val gaugeFraction: Float?,
    /** Tri-state lamp for [SignalKind.FLAG]: true = on, false = off, null = missing. */
    val indicatorActive: Boolean?,
)

object HudValueFormatter {
    const val MISSING_TEXT = "—"

    fun format(signal: SignalDef, raw: Long?, invertBoolean: Boolean = false): FormattedHudReading {
        if (raw == null) {
            return FormattedHudReading(
                label = signal.label,
                valueText = MISSING_TEXT,
                unitText = signal.unit,
                hasValue = false,
                gaugeFraction = null,
                indicatorActive = null,
            )
        }
        return when (signal.kind) {
            SignalKind.NUMBER -> formatNumber(signal, raw)
            SignalKind.FLAG -> {
                val on = if (invertBoolean) raw == 0L else raw != 0L
                FormattedHudReading(
                    label = signal.label,
                    valueText = if (on) "ON" else "OFF",
                    unitText = null,
                    hasValue = true,
                    gaugeFraction = if (on) 1f else 0f,
                    indicatorActive = on,
                )
            }
            SignalKind.CODE -> FormattedHudReading(
                label = signal.label,
                valueText = signal.codeLabel(raw) ?: raw.toString(),
                unitText = signal.unit,
                hasValue = true,
                gaugeFraction = null,
                indicatorActive = null,
            )
            SignalKind.CLOCK -> FormattedHudReading(
                label = signal.label,
                valueText = signal.clockParts(raw).joinToString(":") {
                    String.format(Locale.ROOT, "%02d", it)
                },
                unitText = signal.unit,
                hasValue = true,
                gaugeFraction = null,
                indicatorActive = null,
            )
        }
    }

    private fun formatNumber(signal: SignalDef, raw: Long): FormattedHudReading {
        val numeric = signal.value(raw)
        val clean = if (abs(numeric) < ZERO_EPSILON) 0.0 else numeric
        val text = if (!signal.truncate && signal.scale < 1.0) {
            String.format(Locale.ROOT, "%.1f", clean)
        } else {
            clean.roundToLong().toString()
        }
        val fraction = signal.gauge?.let { range ->
            val span = range.endInclusive - range.start
            if (span > 0.0) ((clean - range.start) / span).toFloat().coerceIn(0f, 1f) else 0f
        }
        return FormattedHudReading(
            label = signal.label,
            valueText = text,
            unitText = signal.unit,
            hasValue = true,
            gaugeFraction = fraction,
            indicatorActive = null,
        )
    }

    private const val ZERO_EPSILON = 1e-9
}
