package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.ride.Fix

/**
 * Visits points in order, as the crow flies. A point counts as passed on reaching it, or on coming
 * close and riding away; reaching the one after it skips a point the rider left out.
 *
 * The last one is stricter, because it ends the route: only reaching it counts, and it is not
 * skipped to unless most of the others were visited. Going home early is not arriving.
 *
 * Every distance shrinks with the gap to the points around, so that points close together are not
 * all reached from the first one.
 */
internal class PointsFollower(private val points: List<RoutePoint>) : RouteFollower {

    private var index = 0
    private var closest = Double.MAX_VALUE

    /** The point after the current one was seen from afar, so being next to it is an arrival. */
    private var nextArmed = false
    private var visited = 0
    private var finished = false

    override fun onFix(fix: Fix): RouteGuidance {
        val position = fix.position
        if (!finished) {
            val distance = GeoMath.haversineMeters(position, points[index].position)
            closest = minOf(closest, distance)
            val spacing = spacing(index)
            val reach = reach(index)
            val next = points.getOrNull(index + 1)?.let { GeoMath.haversineMeters(position, it.position) }
            if (next != null && next > reach(index + 1) * ARM_FACTOR) nextArmed = true
            when {
                nextArmed && next != null && next <= reach(index + 1) && maySkip() -> advance(by = 2)
                distance <= reach -> advance(by = 1)
                index < points.lastIndex && closest <= minOf(NEAR_METERS, spacing * NEAR_SHARE) &&
                    distance >= closest + minOf(RECEDE_METERS, spacing * REACH_SHARE) -> advance(by = 1)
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

    /** To the nearest of its neighbours. */
    private fun spacing(of: Int): Double = listOfNotNull(points.getOrNull(of - 1), points.getOrNull(of + 1))
        .minOfOrNull { GeoMath.haversineMeters(it.position, points[of].position) } ?: Double.MAX_VALUE

    private fun reach(of: Int): Double = (spacing(of) * REACH_SHARE).coerceIn(MIN_ARRIVAL_METERS, ARRIVAL_METERS)

    private fun maySkip(): Boolean = index + 1 < points.lastIndex || visited * 2 > points.lastIndex

    private fun advance(by: Int) {
        visited++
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
        const val MIN_ARRIVAL_METERS = 15.0
        const val REACH_SHARE = 0.4
        const val NEAR_SHARE = 0.8
        const val ARM_FACTOR = 2.5
        const val NEAR_METERS = 200.0
        const val RECEDE_METERS = 100.0
    }
}
