package dev.tvsopen.transport

/** Phone-side values mirrored into the cluster's keepalive packet. */
internal object PhoneStatus {

    /** Battery percent covered by one bar. */
    const val PERCENT_PER_BAR = 20

    /** Most bars the cluster's battery glyph shows. */
    const val MAX_BATTERY_BARS = 5

    /**
     * Signal bars reported to the cluster. A fixed value: the phone's real
     * signal strength is not read.
     */
    const val SIGNAL_BARS = 4

    /**
     * Coarse phone battery as 0-5 bars. [percent] is the battery capacity
     * property, with a negative value meaning "unknown".
     */
    fun batteryBars(percent: Int): Int {
        if (percent < 0) return 0
        return (percent / PERCENT_PER_BAR).coerceIn(0, MAX_BATTERY_BARS)
    }
}
