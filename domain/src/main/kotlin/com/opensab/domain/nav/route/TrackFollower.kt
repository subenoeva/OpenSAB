package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import kotlin.math.abs

/**
 * Follows a line that may bend, loop, cross itself or come back along the same road.
 *
 * Where the line passes twice through one place, position alone cannot say which pass the rider is
 * on. While on the route only the stretch reachable since the last match is considered, and course
 * and distance ridden settle the rest. Off it, joining somewhere unexpected needs [PROBE_METERS] of
 * riding along the line, so merely crossing it does not skip what is in between.
 */
internal class TrackFollower(route: GpxRoute) : RouteFollower {

    private class Target(val along: Double, val point: LatLon, val name: String?)

    /** A stretch being ridden that has not earned the match yet. */
    private class Probe(var along: Double) {
        private var low = along
        private var high = along
        val advance get() = along - low
        val retreat get() = high - along

        fun move(to: Double) {
            along = to
            low = minOf(low, to)
            high = maxOf(high, to)
        }

        /** Forgets how far back it has gone, so turning around shows at once and noise does not. */
        fun settle() {
            high = minOf(high, along + PROBE_METERS + FORWARD_AGAIN_METERS)
        }
    }

    private val path = RoutePath(route.points.map { it.position })
    private val targets = targetsOf(route)

    private var locked = false
    private var everLocked = false
    private var finished = false

    private var along = 0.0

    /** The farthest place confirmed: what is behind it is never asked for again. */
    private var reached = 0.0
    private var turnedAt = 0.0
    private var backwards = false

    private var matched: Fix? = null
    private var misses = 0
    private var probe: Probe? = null

    private var last: Fix? = null
    private var courseAnchor: Fix? = null
    private var course: Double? = null

    override fun onFix(fix: Fix): RouteGuidance {
        val position = fix.position
        updateCourse(fix)
        val guidance = when {
            finished -> finish(position)
            locked -> follow(fix)
            else -> search(fix)
        }
        last = fix
        return guidance
    }

    private fun follow(fix: Fix): RouteGuidance {
        val from = matched ?: fix
        val match = continuation(fix, from, along)
        if (match != null) {
            matched = fix
            misses = 0
            advanceTo(match.alongMeters)
            if (along >= path.totalMeters - FINISH_METERS) finished = true
            return if (finished) finish(fix.position) else onRoute(fix.position, along)
        }
        if (++misses < MISSES_TO_LEAVE) return onRoute(fix.position, along = null)
        locked = false
        probe = null
        return search(fix)
    }

    private fun search(fix: Fix): RouteGuidance {
        val position = fix.position
        val candidate = path.best(position, 0.0, path.totalMeters) { match ->
            if (match.lateralMeters > corridor(match)) null
            else match.lateralMeters + againstCourse(match) + abs(match.alongMeters - reached) * ALONG_WEIGHT
        }
        val expected = reached - NEAR_BEHIND_METERS..reached + NEAR_AHEAD_METERS
        if (candidate != null && candidate.alongMeters in expected && againstCourse(candidate) == 0.0) {
            return lock(fix, candidate.alongMeters)
        }

        val current = probe
        val continued = current?.let { continuation(fix, last ?: fix, it.along) }
        probe = when {
            current != null && continued != null -> current.apply { move(continued.alongMeters) }
            else -> candidate?.let { Probe(it.alongMeters) }
        }
        val riding = probe
        if (riding != null && riding.advance >= PROBE_METERS && !closesLoopEarly(riding.along)) return lock(fix, riding.along)

        if (!everLocked) return guidanceTo(RouteStatus.APPROACHING, position, path.start)
        if (riding != null && riding.retreat >= PROBE_METERS) {
            riding.settle()
            return guidanceTo(RouteStatus.WRONG_WAY, position, path.pointAt(reached))
        }
        val rejoin = if (candidate != null) {
            path.pointAt(reached)
        } else {
            path.best(position, reached, path.totalMeters) {
                it.lateralMeters + (it.alongMeters - reached).coerceAtLeast(0.0) * ALONG_WEIGHT
            }?.point ?: path.end
        }
        return guidanceTo(RouteStatus.OFF_ROUTE, position, rejoin)
    }

    /** Coming back to the start of a loop by its last stretch is not having ridden the loop. */
    private fun closesLoopEarly(along: Double): Boolean =
        along - reached > LOOP_METERS && path.totalMeters - along < LOOP_METERS &&
            GeoMath.haversineMeters(path.pointAt(reached), path.end) < LOOP_METERS

    private fun lock(fix: Fix, at: Double): RouteGuidance {
        locked = true
        everLocked = true
        matched = fix
        misses = 0
        probe = null
        along = at
        turnedAt = at
        backwards = false
        reached = maxOf(reached, at)
        return onRoute(fix.position, along)
    }

    /** The place on the line that best continues from [along], given the time and ground since [from]. */
    private fun continuation(fix: Fix, from: Fix, along: Double): PathMatch? {
        val seconds = (fix.timeMillis - from.timeMillis).coerceAtLeast(0) / 1_000.0
        val moved = GeoMath.haversineMeters(from.position, fix.position)
        val reach = WINDOW_METERS + seconds * MAX_SPEED_MPS
        return path.best(fix.position, along - reach, along + reach) { match ->
            if (match.lateralMeters > corridor(match)) return@best null
            val travelled = abs(match.alongMeters - along)
            if (travelled > reach) return@best null
            match.lateralMeters + againstCourse(match) + abs(travelled - moved) * ALONG_WEIGHT
        }
    }

    private fun advanceTo(to: Double) {
        when {
            !backwards && to >= turnedAt || backwards && to <= turnedAt -> turnedAt = to
            abs(to - turnedAt) >= (if (backwards) FORWARD_AGAIN_METERS else BACKWARDS_METERS) -> {
                backwards = !backwards
                turnedAt = to
            }
        }
        along = to
        reached = maxOf(reached, to)
    }

    /** @param along null while a stray fix is not on the line: the distance is then the straight one. */
    private fun onRoute(position: LatLon, along: Double?): RouteGuidance {
        val target = targets.firstOrNull { it.along > reached + PASSED_METERS } ?: targets.last()
        val status = if (backwards) RouteStatus.WRONG_WAY else RouteStatus.ON_ROUTE
        val straight = guidanceTo(status, position, target.point, target.name, toEnd = target === targets.last())
        return if (along == null) straight else straight.copy(distanceMeters = (target.along - along).coerceAtLeast(0.0))
    }

    private fun finish(position: LatLon) = guidanceTo(RouteStatus.FINISHED, position, path.end, toEnd = true)

    /** Wider on long legs: a line drawn with few points cuts the corners of the road. */
    private fun corridor(match: PathMatch): Double =
        (match.legMeters * CORRIDOR_PER_LEG).coerceIn(CORRIDOR_METERS, MAX_CORRIDOR_METERS)

    private fun againstCourse(match: PathMatch): Double {
        val riding = course ?: return 0.0
        return if (abs(GeoMath.angularDelta(riding, match.courseDegrees)) > OPPOSITE_DEGREES) AGAINST_COURSE_METERS else 0.0
    }

    /** The receiver's course when it moves; else the one between places far enough apart to mean something. */
    private fun updateCourse(fix: Fix) {
        val anchor = courseAnchor
        val reported = fix.bearingDegrees?.takeIf { (fix.speedMps ?: 0.0) >= MOVING_MPS }
        if (reported != null) {
            course = reported
            courseAnchor = fix
        } else if (anchor == null) {
            courseAnchor = fix
        } else if (GeoMath.haversineMeters(anchor.position, fix.position) >= COURSE_METERS) {
            course = GeoMath.bearingDegrees(anchor.position, fix.position)
            courseAnchor = fix
        }
    }

    private fun targetsOf(route: GpxRoute): List<Target> {
        val named = route.waypoints.take(MAX_WAYPOINTS).mapNotNull { waypoint ->
            path.best(waypoint.position, 0.0, path.totalMeters) { match -> match.lateralMeters.takeIf { it <= WAYPOINT_METERS } }
                ?.let { Target(it.alongMeters, it.point, waypoint.name) }
        }.sortedBy { it.along }
        val end = Target(path.totalMeters, path.end, named.lastOrNull { it.along >= path.totalMeters - PASSED_METERS }?.name)
        val targets = ArrayList<Target>()
        val bends = path.bends(BEND_METERS).map { Target(it, path.pointAt(it), null) }
        val places = named.map { it.along }
        for (target in (named + bends).sortedBy { it.along }) {
            if (target.along >= end.along - PASSED_METERS) continue
            if (target.name == null) {
                val near = places.binarySearch(target.along).let { if (it >= 0) it else -it - 1 }
                val besideNamed = listOfNotNull(places.getOrNull(near - 1), places.getOrNull(near))
                    .any { abs(it - target.along) < SPACING_METERS }
                val previous = targets.lastOrNull()?.along ?: 0.0
                if (besideNamed || target.along - previous < SPACING_METERS || end.along - target.along < SPACING_METERS) continue
            }
            targets += target
        }
        return targets + end
    }

    private companion object {
        const val CORRIDOR_METERS = 60.0
        const val CORRIDOR_PER_LEG = 0.1
        const val MAX_CORRIDOR_METERS = 300.0
        const val WAYPOINT_METERS = 100.0
        const val MAX_WAYPOINTS = 500

        const val BEND_METERS = 40.0
        const val SPACING_METERS = 150.0
        const val PASSED_METERS = 15.0
        const val FINISH_METERS = 30.0

        const val WINDOW_METERS = 100.0
        const val MAX_SPEED_MPS = 60.0
        const val ALONG_WEIGHT = 0.1
        const val AGAINST_COURSE_METERS = 50.0
        const val OPPOSITE_DEGREES = 120.0
        const val MOVING_MPS = 2.0
        const val COURSE_METERS = 20.0

        const val MISSES_TO_LEAVE = 3
        const val BACKWARDS_METERS = 80.0
        const val FORWARD_AGAIN_METERS = 40.0
        const val PROBE_METERS = 150.0
        const val NEAR_BEHIND_METERS = 200.0
        const val NEAR_AHEAD_METERS = 300.0
        const val LOOP_METERS = 1_000.0
    }
}
