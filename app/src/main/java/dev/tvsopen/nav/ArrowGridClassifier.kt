package dev.tvsopen.nav

import dev.tvsopen.protocol.PictogramId
import dev.tvsopen.protocol.Pictograms

/**
 * Turn a Google Maps notification's large-icon bitmap into a cluster pictogram.
 *
 * Google Maps does not put a turn instruction in readable notification text —
 * it draws a direction arrow into the notification's large icon instead. That
 * arrow is available to a `NotificationListenerService` through
 * `Notification.getLargeIcon()`, unlike the deprecated `EXTRA_LARGE_ICON`
 * extra, which Maps does not set.
 *
 * The classifier works on a small, normalised ARGB grid produced by
 * [NavIconReader], with no Android types here so it can be unit-tested.
 * A drawn arrow is wide at its base and narrow at its tip, so the narrow end
 * of its bounding box is the direction of travel.
 */
internal object ArrowGridClassifier {
    const val SIZE = 16

    /** Longest run of thin (shaft) cells along one axis. */
    private fun longestThinRun(counts: IntArray, from: Int, to: Int): Int {
        var best = 0
        var run = 0
        for (i in from..to) {
            if (counts[i] in 1..3) {
                run++
                if (run > best) best = run
            } else {
                run = 0
            }
        }
        return best
    }

    fun classify(argb: IntArray, size: Int = SIZE): Int? {
        if (argb.size < size * size) return null
        val points = ArrayList<Pair<Int, Int>>(size * size)
        for (y in 0 until size) {
            for (x in 0 until size) {
                val p = argb[y * size + x]
                val a = p ushr 24
                if (a < 48) continue
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                // White/light pixels are the arrow drawn over a coloured disc.
                // Use them when present, otherwise every opaque pixel.
                if (r > 170 && g > 170 && b > 170) points.add(x to y)
            }
        }
        // Fall back to every opaque pixel when there is no near-white arrow
        // (dark or coloured glyph). The size check must come after this
        // selection, not before: the previous order returned null here and
        // made the fallback unreachable.
        val opaque = ArrayList<Pair<Int, Int>>(size * size)
        if (points.size < 6) {
            for (y in 0 until size) {
                for (x in 0 until size) if ((argb[y * size + x] ushr 24) >= 48) opaque.add(x to y)
            }
        }
        val pts = if (points.size >= 6) points else opaque
        if (pts.size < 6) return null

        val minX = pts.minOf { it.first }
        val maxX = pts.maxOf { it.first }
        val minY = pts.minOf { it.second }
        val maxY = pts.maxOf { it.second }
        val colCount = IntArray(size)
        val rowCount = IntArray(size)
        pts.forEach { (x, y) -> colCount[x]++; rowCount[y]++ }

        // The shaft is the long thin run; its axis is the travel direction.
        // A bounding box alone misreads an up arrow because its arrowhead is
        // wider than its shaft is long.
        val colRun = longestThinRun(colCount, minX, maxX)
        val rowRun = longestThinRun(rowCount, minY, maxY)
        val dx: Int
        val dy: Int
        if (colRun >= rowRun) {
            // Horizontal arrow: widest column is the base, narrowest is the tip.
            val baseX = (minX..maxX).maxBy { colCount[it] }
            // The tip is the bounding-box end nearest the wide arrowhead; the
            // other end is the thin shaft.
            val tipX = if (baseX - minX < maxX - baseX) minX else maxX
            dx = tipX - baseX
            dy = pts.filter { it.first == tipX }.sumOf { it.second } /
                colCount[tipX] - pts.filter { it.first == baseX }.sumOf { it.second } /
                colCount[baseX]
        } else {
            val baseY = (minY..maxY).maxBy { rowCount[it] }
            val tipY = if (baseY - minY <= maxY - baseY) minY else maxY
            dy = tipY - baseY
            dx = pts.filter { it.second == tipY }.sumOf { it.first } /
                rowCount[tipY] - pts.filter { it.second == baseY }.sumOf { it.first } /
                rowCount[baseY]
        }
        if (dx == 0 && dy == 0) return Pictograms.STRAIGHT

        return when {
            dx > 0 && kotlin.math.abs(dx) >= kotlin.math.abs(dy) * 2 -> PictogramId.TURN_RIGHT
            dx < 0 && kotlin.math.abs(dx) >= kotlin.math.abs(dy) * 2 -> PictogramId.TURN_LEFT
            dy < 0 && dx > 0 -> PictogramId.SLIGHT_RIGHT
            dy < 0 && dx < 0 -> PictogramId.SLIGHT_LEFT
            dy < 0 -> Pictograms.STRAIGHT
            dy > 0 && dx > 0 -> PictogramId.SHARP_RIGHT
            dy > 0 && dx < 0 -> PictogramId.SHARP_LEFT
            else -> Pictograms.STRAIGHT
        }
    }
}
