package com.opensab.domain.ride

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToLong

/** [points] of every line in a row, and where in them each line after the first starts. */
data class PreviewRuns(val points: List<LatLon>, val breaks: List<Int>)

/**
 * The small drawing of a ride for the list: Douglas-Peucker down to [MAX_POINTS], stored as an
 * encoded polyline at 1e-5 precision so the list never has to open a track.
 */
object RoutePreview {

    const val MAX_POINTS = 64
    private const val PRECISION = 1e5

    fun simplify(points: List<LatLon>, maxPoints: Int = MAX_POINTS): List<LatLon> {
        if (points.size <= 2) return points
        val budget = maxPoints.coerceAtLeast(2) // Both endpoints are mandatory.
        val levels = splitLevels(points)
        var level = 0
        while (levels.count { it > level } > budget) level++
        return points.filterIndexed { i, _ -> levels[i] > level }
    }

    /**
     * [simplify] for a ride with pauses: every run shares one tolerance and the budget, so the detail
     * goes where the bends are. A run of one point has no line, and when not even two points fit for
     * each run the longest ones stay.
     */
    fun simplifyRuns(runs: List<List<LatLon>>, maxPoints: Int = MAX_POINTS): PreviewRuns {
        if (runs.size <= 1) return PreviewRuns(simplify(runs.firstOrNull().orEmpty(), maxPoints), emptyList())
        val lines = runs.filter { it.size >= 2 }
        val kept = lines.indices
            .sortedByDescending { i -> lines[i].zipWithNext(GeoMath::haversineMeters).sum() }
            .take((maxPoints / 2).coerceAtLeast(1))
            .sorted()
            .map(lines::get)
        val levels = kept.map(::splitLevels)
        val budget = maxPoints.coerceAtLeast(2)
        var level = 0
        while (levels.sumOf { line -> line.count { it > level } } > budget) level++
        val simplified = kept.zip(levels) { line, at -> line.filterIndexed { i, _ -> at[i] > level } }
        return PreviewRuns(simplified.flatten(), simplified.runningFold(0) { from, line -> from + line.size }.drop(1).dropLast(1))
    }

    fun encode(points: List<LatLon>): String = buildString {
        var lastLat = 0L
        var lastLon = 0L
        for (point in points) {
            val lat = (point.latitude * PRECISION).roundToLong()
            val lon = (point.longitude * PRECISION).roundToLong()
            appendValue(lat - lastLat)
            appendValue(lon - lastLon)
            lastLat = lat
            lastLon = lon
        }
    }

    fun decode(encoded: String): List<LatLon> {
        val points = mutableListOf<LatLon>()
        var index = 0
        var lat = 0L
        var lon = 0L

        fun next(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                val chunk = encoded[index++].code - 63
                result = result or ((chunk and 0x1f).toLong() shl shift)
                shift += 5
                if (chunk < 0x20) break
            }
            return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
        }

        while (index < encoded.length) {
            lat += next()
            lon += next()
            points += LatLon(lat / PRECISION, lon / PRECISION)
        }
        return points
    }

    private fun StringBuilder.appendValue(value: Long) {
        var v = if (value < 0) (value shl 1).inv() else value shl 1
        while (v >= 0x20) {
            append(((0x20 or (v and 0x1f).toInt()) + 63).toChar())
            v = v shr 5
        }
        append((v.toInt() + 63).toChar())
    }

    // At higher tolerances Douglas-Peucker still picks the same farthest point
    // until it stops splitting. A split survives only while every ancestor does.
    // Store the first level that drops a point (0 = 1 m, 1 = 2 m, 2 = 4 m, ...).
    // Even a full circumference is under 2^26 metres, so one byte suffices.
    private fun splitLevels(points: List<LatLon>): ByteArray {
        val levels = ByteArray(points.size).apply {
            this[0] = Byte.MAX_VALUE
            this[lastIndex] = Byte.MAX_VALUE
        }
        val stack = ArrayDeque<Pair<Int, Int>>().apply { add(0 to points.lastIndex) }
        val lat0 = Math.toRadians(points.first().latitude)
        while (stack.isNotEmpty()) {
            val (first, last) = stack.removeLast()
            var farthest = -1
            var farthestDistance = 1.0
            for (i in first + 1 until last) {
                val d = distanceToSegment(points[i], points[first], points[last], lat0)
                if (d > farthestDistance) {
                    farthest = i
                    farthestDistance = d
                }
            }
            if (farthest >= 0) {
                // The most recent ancestor is one of this segment's endpoints.
                val parentLevel = minOf(levels[first], levels[last])
                var level = 0
                var tolerance = 1.0
                while (level < parentLevel && tolerance < farthestDistance) {
                    level++
                    tolerance *= 2
                }
                levels[farthest] = level.toByte()
                stack.add(first to farthest)
                stack.add(farthest to last)
            }
        }
        return levels
    }

    /** Planar distance in metres on a local equirectangular projection, good at the scale of one ride. */
    private fun distanceToSegment(p: LatLon, a: LatLon, b: LatLon, lat0: Double): Double {
        fun x(q: LatLon) = Math.toRadians(q.longitude) * cos(lat0) * GeoMath.EARTH_RADIUS_METERS
        fun y(q: LatLon) = Math.toRadians(q.latitude) * GeoMath.EARTH_RADIUS_METERS
        val dx = x(b) - x(a)
        val dy = y(b) - y(a)
        val lengthSquared = dx * dx + dy * dy
        val t = if (lengthSquared == 0.0) 0.0 else (((x(p) - x(a)) * dx + (y(p) - y(a)) * dy) / lengthSquared).coerceIn(0.0, 1.0)
        return hypot(x(p) - (x(a) + t * dx), y(p) - (y(a) + t * dy))
    }
}
