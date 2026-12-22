package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix

/**
 * Visits points in order, as the crow flies. A point counts as passed on reaching it, or on coming
 * close and riding away; reaching the one after it skips a point the rider left out.
 *
 * The last one is stricter, because it ends the route: only reaching it counts, and it is not
 * skipped to unless most of the others were visited. Going home early is not arriving.
 *
 * Points closer together than [RESOLUTION_METERS] are one. Between the rest every distance is a share
 * of the gap to the points around, with no minimum, so no place is within reach of two in a row; and
 * each visit takes having moved since the one before: see [hasMoved].
 */
internal class PointsFollower(route: List<RoutePoint>) : RouteFollower {

    private class Visit(val point: LatLon, val at: LatLon)

    private val points = distinguishable(route)

    private var index = 0
    private var closest = Double.MAX_VALUE

    /** The point after the current one was seen from afar, so being next to it is an arrival. */
    private var nextArmed = false
    private var visited = 0
    private var lastVisit: Visit? = null
    private var finished = false

    override fun onFix(fix: Fix): RouteGuidance {
        val position = fix.position
        if (!finished) {
            val distance = GeoMath.haversineMeters(position, points[index].position)
            closest = minOf(closest, distance)
            val spacing = spacing(index)
            val next = points.getOrNull(index + 1)?.let { GeoMath.haversineMeters(position, it.position) }
            if (next != null && next > reach(index + 1) * ARM_FACTOR) nextArmed = true
            when {
                nextArmed && next != null && next <= reach(index + 1) && maySkip() && hasMoved(position, index + 1) ->
                    advance(position, by = 2)
                !hasMoved(position, index) -> Unit
                distance <= reach(index) -> advance(position, by = 1)
                index < points.lastIndex && closest <= minOf(NEAR_METERS, spacing * NEAR_SHARE) &&
                    distance >= closest + minOf(RECEDE_METERS, spacing * REACH_SHARE) -> advance(position, by = 1)
            }
        }
        val target = points[index]
        val status = when {
            finished -> RouteStatus.FINISHED
            index == 0 && points.size > 1 -> RouteStatus.APPROACHING
            else -> RouteStatus.ON_ROUTE
        }
        return guidanceTo(status, position, target.position, target.name, toEnd = index == points.lastIndex)
    }

    /** Half the way between the last point visited and this one was covered: GPS noise alone never does. */
    private fun hasMoved(position: LatLon, to: Int): Boolean {
        val from = lastVisit ?: return true
        return GeoMath.haversineMeters(from.at, position) >= GeoMath.haversineMeters(from.point, points[to].position) * MOVED_SHARE
    }

    /** To the nearest of its neighbours. */
    private fun spacing(of: Int): Double = listOfNotNull(points.getOrNull(of - 1), points.getOrNull(of + 1))
        .minOfOrNull { GeoMath.haversineMeters(it.position, points[of].position) } ?: Double.MAX_VALUE

    private fun reach(of: Int): Double = minOf(ARRIVAL_METERS, spacing(of) * REACH_SHARE)

    private fun maySkip(): Boolean = index + 1 < points.lastIndex || visited * 2 > points.lastIndex

    /** To the point [by] places on, having reached the one before it. */
    private fun advance(position: LatLon, by: Int) {
        visited++
        lastVisit = Visit(points[index + by - 1].position, position)
        if (index + by > points.lastIndex) {
            index = points.lastIndex
            finished = true
            return
        }
        index += by
        closest = Double.MAX_VALUE
        nextArmed = false
    }

    private companion object {
        const val ARRIVAL_METERS = 60.0
        const val REACH_SHARE = 0.4
        const val MOVED_SHARE = 0.5
        const val NEAR_SHARE = 0.5
        const val ARM_FACTOR = 2.5
        const val NEAR_METERS = 200.0
        const val RECEDE_METERS = 100.0

        /** Joins each point to the one before it when they are too close; the last one leaves its name. */
        fun distinguishable(route: List<RoutePoint>): List<RoutePoint> {
            val kept = ArrayList<RoutePoint>()
            route.forEachIndexed { i, point ->
                val before = kept.lastOrNull()
                if (before == null || GeoMath.haversineMeters(before.position, point.position) >= RESOLUTION_METERS) {
                    kept += point
                } else {
                    val name = if (i == route.lastIndex) point.name ?: before.name else before.name ?: point.name
                    kept[kept.lastIndex] = before.copy(name = name)
                }
            }
            return kept
        }
    }
}
