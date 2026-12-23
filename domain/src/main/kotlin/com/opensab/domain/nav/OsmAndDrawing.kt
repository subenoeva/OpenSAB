package com.opensab.domain.nav

/**
 * The side of a turn, read from the arrow OsmAnd draws for its notification: its texts name a
 * roundabout or a U-turn without saying which way round.
 *
 * The arrow is told from the grey ring of a roundabout by its color, one of the three OsmAnd uses.
 */
internal class OsmAndDrawing(private val icon: IconPixels) {

    enum class Side { LEFT, RIGHT }

    /** Rows from the top; each, whether its pixels belong to the arrow. */
    private val rows: List<BooleanArray> = List(icon.height) { y ->
        BooleanArray(icon.width) { x -> isArrow(icon.argb[y * icon.width + x]) }
    }

    /** The side on which the road to follow leaves the stem: right where they drive on the right. */
    fun roundaboutSide(): Side? {
        val bottom = rows.indexOfLast { row -> row.any { it } }
        if (bottom < 0) return null
        var run = runsOf(rows[bottom]).maxBy { it.width }
        val stem = run
        for (y in bottom - 1 downTo 0) {
            run = runsOf(rows[y]).filter { it.first <= run.last && it.last >= run.first }.maxByOrNull { it.width } ?: return null
            val left = stem.first - run.first
            val right = run.last - stem.last
            if (maxOf(left, right) >= stem.width / 2 + 1) {
                return if (left == right) null else if (left > right) Side.LEFT else Side.RIGHT
            }
        }
        return null
    }

    /** The side of the arrowhead: in the lower half of the arrow nothing else is as wide. */
    fun uTurnSide(): Side? {
        val drawn = rows.indices.filter { y -> rows[y].any { it } }
        if (drawn.isEmpty()) return null
        val left = drawn.minOf { y -> rows[y].indexOfFirst { it } }
        val right = drawn.maxOf { y -> rows[y].indexOfLast { it } }
        val head = drawn.drop(drawn.size / 2).flatMap { y -> runsOf(rows[y]) }.maxBy { it.width }
        val offset = head.first + head.last - (left + right)
        return if (offset == 0) null else if (offset < 0) Side.LEFT else Side.RIGHT
    }

    private fun runsOf(row: BooleanArray): List<IntRange> {
        val runs = mutableListOf<IntRange>()
        var start = -1
        for (x in 0..row.size) {
            val on = x < row.size && row[x]
            if (on && start < 0) start = x
            if (!on && start >= 0) {
                runs += start until x
                start = -1
            }
        }
        return runs
    }

    private val IntRange.width: Int get() = last - first + 1

    private fun isArrow(argb: Int): Boolean = argb ushr 24 >= OPAQUE_ALPHA && ARROW_COLORS.any { color ->
        CHANNELS.all { shift -> kotlin.math.abs((argb shr shift and 0xFF) - (color shr shift and 0xFF)) <= TOLERANCE }
    }

    private companion object {
        /** `nav_arrow`, `nav_arrow_imminent` and `nav_arrow_distant` in OsmAnd's `colors.xml`. */
        val ARROW_COLORS = intArrayOf(0xFADE23, 0x2EFF00, 0xC0C0C0)
        val CHANNELS = intArrayOf(16, 8, 0)

        /** The ring nearest to an arrow, `D9D9D9` against `C0C0C0`, is 25 away. */
        const val TOLERANCE = 12
        const val OPAQUE_ALPHA = 128
    }
}
