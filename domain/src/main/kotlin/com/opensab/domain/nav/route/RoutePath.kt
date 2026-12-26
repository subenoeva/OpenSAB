package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import kotlin.math.cos
import kotlin.math.hypot

/** The nearest place of one leg to a position. */
internal data class PathMatch(
    val alongMeters: Double,
    val lateralMeters: Double,
    val courseDegrees: Double,
    val legMeters: Double,
    val point: LatLon,
    /** Past an end of the leg, and not beside it. */
    val beyondLeg: Boolean,
)

/** A line measured from its start: every place on it is a distance along it. */
internal class RoutePath(private val points: List<LatLon>) {

    private val cumulative = DoubleArray(points.size).also { sums ->
        for (i in 1 until points.size) sums[i] = sums[i - 1] + GeoMath.haversineMeters(points[i - 1], points[i])
    }

    val totalMeters: Double get() = cumulative.last()
    val start: LatLon get() = points.first()
    val end: LatLon get() = points.last()

    fun alongOf(index: Int): Double = cumulative[index]

    fun pointAt(alongMeters: Double): LatLon {
        val leg = legAt(alongMeters)
        val length = cumulative[leg + 1] - cumulative[leg]
        val t = if (length > 0) ((alongMeters - cumulative[leg]) / length).coerceIn(0.0, 1.0) else 0.0
        return between(points[leg], points[leg + 1], t)
    }

    /** The cheapest place among the legs that touch [fromMeters]..[toMeters]; [cost] returns null to refuse one. */
    fun best(position: LatLon, fromMeters: Double, toMeters: Double, cost: (PathMatch) -> Double?): PathMatch? {
        var best: PathMatch? = null
        var bestCost = Double.MAX_VALUE
        var leg = legAt(fromMeters)
        while (leg < points.lastIndex && cumulative[leg] <= toMeters) {
            val match = project(position, leg)
            val price = cost(match)
            if (price != null && price < bestCost) {
                best = match
                bestCost = price
            }
            leg++
        }
        return best
    }

    /** Rank legs by distance alone, keeping the first tie as in [best]. Only build a match for the winner. */
    fun nearestWithin(position: LatLon, radiusMeters: Double): PathMatch? {
        var nearest = -1
        var distance = Double.MAX_VALUE
        var leg = legAt(0.0)
        while (leg < points.lastIndex && cumulative[leg] <= totalMeters) {
            val off = lateral(position, points[leg], points[leg + 1])
            if (off <= radiusMeters && off < distance) {
                nearest = leg
                distance = off
            }
            leg++
        }
        return if (nearest < 0) null else project(position, nearest)
    }

    /**
     * The places where the line bends, by Douglas-Peucker: between two of them it stays within
     * [toleranceMeters] of straight, so the bearing to the next one is worth showing. The line is cut
     * in blocks to bound the work on a hostile file.
     */
    fun bends(toleranceMeters: Double): List<Double> = bendIndexes(toleranceMeters).map { cumulative[it] }

    /** [bends] as positions in the list of points, with the first and the last always in. */
    fun bendIndexes(toleranceMeters: Double): List<Int> {
        val keep = sortedSetOf(0, points.lastIndex)
        var block = 0
        while (block < points.lastIndex) {
            val last = minOf(block + BLOCK_POINTS, points.lastIndex)
            val pending = ArrayDeque(listOf(block to last))
            while (pending.isNotEmpty()) {
                val (from, to) = pending.removeLast()
                var farthest = -1
                var distance = toleranceMeters
                for (i in from + 1 until to) {
                    val off = lateral(points[i], points[from], points[to])
                    if (off > distance) {
                        farthest = i
                        distance = off
                    }
                }
                if (farthest < 0) continue
                keep += farthest
                pending += from to farthest
                pending += farthest to to
            }
            if (last != points.lastIndex) keep += last
            block = last
        }
        return keep.toList()
    }

    private fun legAt(alongMeters: Double): Int {
        val found = cumulative.binarySearch(alongMeters)
        val index = if (found >= 0) found - 1 else -found - 2
        return index.coerceIn(0, points.size - 2)
    }

    private fun project(position: LatLon, leg: Int): PathMatch {
        val a = points[leg]
        val b = points[leg + 1]
        val length = cumulative[leg + 1] - cumulative[leg]
        return offset(position, a, b) { t, lateral, dx, dy ->
            PathMatch(
                alongMeters = cumulative[leg] + t * length,
                lateralMeters = lateral,
                courseDegrees = (Math.toDegrees(kotlin.math.atan2(dx, dy)) + 360.0) % 360.0,
                legMeters = length,
                point = between(a, b, t),
                beyondLeg = t <= 0.0 || t >= 1.0,
            )
        }
    }

    private fun lateral(position: LatLon, a: LatLon, b: LatLon): Double =
        offset(position, a, b) { _, distance, _, _ -> distance }

    /** On a plane tangent at [position]: exact enough near it, which is where the answer matters. */
    private inline fun <T> offset(
        position: LatLon,
        a: LatLon,
        b: LatLon,
        result: (t: Double, lateral: Double, dx: Double, dy: Double) -> T,
    ): T {
        val east = METERS_PER_DEGREE * cos(Math.toRadians(position.latitude))
        val ax = longitudeDelta(position.longitude, a.longitude) * east
        val ay = (a.latitude - position.latitude) * METERS_PER_DEGREE
        val dx = longitudeDelta(a.longitude, b.longitude) * east
        val dy = (b.latitude - a.latitude) * METERS_PER_DEGREE
        val square = dx * dx + dy * dy
        val t = if (square > 0) (-(ax * dx + ay * dy) / square).coerceIn(0.0, 1.0) else 0.0
        return result(t, hypot(ax + t * dx, ay + t * dy), dx, dy)
    }

    private fun between(a: LatLon, b: LatLon, t: Double): LatLon = LatLon(
        a.latitude + (b.latitude - a.latitude) * t,
        a.longitude + longitudeDelta(a.longitude, b.longitude) * t,
    )

    /** The short way round, so a line across the antimeridian does not go around the world. */
    private fun longitudeDelta(from: Double, to: Double): Double = GeoMath.angularDelta(from, to)

    private companion object {
        const val METERS_PER_DEGREE = GeoMath.EARTH_RADIUS_METERS * Math.PI / 180.0
        const val BLOCK_POINTS = 2_000
    }
}
