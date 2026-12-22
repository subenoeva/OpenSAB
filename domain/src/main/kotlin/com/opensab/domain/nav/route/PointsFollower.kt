package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix

/**
 * Visits points in order, as the crow flies. A point counts as passed on reaching it, or on coming
 * close and riding away. Reaching a later one skips those left out, if the way there was about as
 * direct as theirs: being back where a round trip started is not having ridden it.
 *
 * Reaching the last one only makes it the point shown. Whether the route ends is for [RouteArrival].
 */
internal class PointsFollower(route: List<RoutePoint>) : RouteFollower {

    private val points = worthShowing(route)
    private val path = RoutePath(points.map { it.position })
    private val arrival = RouteArrival(path.end)

    private var index = 0
    private var visited = -1
    private var closest = Double.MAX_VALUE

    /** Straight between the points visited, so what was skipped is not in it. */
    private var ridden = 0.0

    override fun onFix(fix: Fix): RouteGuidance {
        val position = fix.position
        if (!arrival.finished) {
            candidates().firstOrNull { isPassed(position, it) }?.let(::visit)
            arrival.onFix(fix, due = visited == points.lastIndex && ridden >= path.totalMeters * RouteArrival.MOST)
        }
        val status = when {
            arrival.finished -> RouteStatus.FINISHED
            index == 0 && points.size > 1 -> RouteStatus.APPROACHING
            else -> RouteStatus.ON_ROUTE
        }
        val target = points[index]
        return guidanceTo(status, position, target.position, target.name, toEnd = index == points.lastIndex)
    }

    /** The point shown, and those that can be reached without it. */
    private fun candidates(): Sequence<Int> = (index..minOf(index + LOOKAHEAD, points.lastIndex)).asSequence().filter {
        when {
            it == index -> true
            visited < 0 -> it == 1 && it < points.lastIndex
            else -> path.alongOf(it) - path.alongOf(visited) <= straight(visited, it) * SHORTCUT
        }
    }

    private fun isPassed(position: LatLon, point: Int): Boolean {
        val distance = GeoMath.haversineMeters(position, points[point].position)
        val spacing = listOf(point - 1, point + 1).filter { it in points.indices }.minOfOrNull { straight(it, point) } ?: Double.MAX_VALUE
        if (distance <= minOf(REACH_METERS, spacing * REACH_SHARE).coerceAtLeast(PASSED_METERS)) return true
        if (point != index || point == points.lastIndex) return false
        closest = minOf(closest, distance)
        return closest <= minOf(NEAR_METERS, spacing * NEAR_SHARE) && distance >= closest + minOf(RECEDE_METERS, spacing * REACH_SHARE)
    }

    private fun visit(point: Int) {
        if (visited >= 0) ridden += straight(visited, point)
        visited = point
        index = minOf(point + 1, points.lastIndex)
        closest = Double.MAX_VALUE
    }

    private fun straight(a: Int, b: Int): Double = GeoMath.haversineMeters(points[a].position, points[b].position)

    private companion object {
        const val REACH_METERS = 60.0
        const val REACH_SHARE = 0.4
        const val NEAR_METERS = 200.0
        const val NEAR_SHARE = 0.5
        const val RECEDE_METERS = 100.0
        const val SHORTCUT = 1.5
        const val LOOKAHEAD = 50

        /**
         * Without the points that are neither a bend nor [RESOLUTION_METERS] away from the others: a
         * route drawn with a point every few metres would ask for all of them. What is left out is on
         * the straight way between two that stay, up to [BEND_METERS], and gives its name to the
         * nearest without one. The first and the last always stay where they are.
         */
        fun worthShowing(route: List<RoutePoint>): List<RoutePoint> {
            fun meters(a: Int, b: Int) = GeoMath.haversineMeters(route[a].position, route[b].position)
            if (route.all { it.position == route.first().position }) return route.takeLast(1)
            val last = route.lastIndex
            val bends = RoutePath(route.map { it.position }).bendIndexes(BEND_METERS)
                .filter { it == 0 || it == last || meters(it, last) >= BEND_METERS }
            val kept = arrayListOf(0)
            for (bend in bends.drop(1)) {
                for (i in kept.last() + 1 until bend) {
                    if (meters(kept.last(), i) >= RESOLUTION_METERS && meters(i, bend) >= RESOLUTION_METERS) kept += i
                }
                if (bend == last || meters(kept.last(), bend) >= BEND_METERS) kept += bend
            }
            val names = HashMap<Int, String>()
            for ((before, after) in kept.zipWithNext()) for (i in before + 1 until after) {
                val name = route[i].name ?: continue
                listOf(before, after).filter { it != last && route[it].name == null && it !in names }
                    .minByOrNull { meters(it, i) }?.let { names[it] = name }
            }
            return kept.map { route[it].copy(name = route[it].name ?: names[it]) }
        }
    }
}
