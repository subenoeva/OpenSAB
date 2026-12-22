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
 * riding along the line, so merely crossing it does not skip what is in between. The same riding
 * moves a rider who seems to go backwards to the pass that goes their way, if there is one.
 *
 * Arriving takes being at the end and having ridden there: see [arrived].
 *
 * On a short track everything is near everything, so the distances that tell places apart shrink
 * with it: see [scaled]. The points shown depend on the bends around them and never on the length of
 * the track: a small block is not cut across, alone or inside a long route.
 */
internal class TrackFollower(route: GpxRoute) : RouteFollower {

    /** @param passedAt a little before [along], so the bearing turns with the rider and not after. */
    private class Target(val along: Double, val point: LatLon, val name: String?, val passedAt: Double = along)

    /** A stretch being ridden that has not earned the match yet. */
    private inner class Probe(var along: Double) {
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
            high = minOf(high, along + probeMeters + forwardAgainMeters)
        }
    }

    private val path = RoutePath(route.points.map { it.position })
    private val corridorMeters = scaled(CORRIDOR_METERS, 0.1).coerceAtLeast(MIN_CORRIDOR_METERS)
    private val probeMeters = scaled(PROBE_METERS, 0.25)
    private val nearBehindMeters = scaled(NEAR_BEHIND_METERS, 0.1)
    private val nearAheadMeters = scaled(NEAR_AHEAD_METERS, 0.1)
    private val backwardsMeters = scaled(BACKWARDS_METERS, 0.2)
    private val forwardAgainMeters = scaled(FORWARD_AGAIN_METERS, 0.1)
    private val turnMeters = scaled(TURN_METERS, 0.4)
    private val loopMeters = scaled(LOOP_METERS, 0.25)
    private val waypointMeters = scaled(WAYPOINT_METERS, 0.1).coerceAtLeast(MIN_CORRIDOR_METERS)

    private val targets = targetsOf(route)

    /** Never the whole last leg: the turn into it is part of the route. */
    private val finishMeters = minOf(
        scaled(FINISH_METERS, 0.1),
        (path.totalMeters - (targets.getOrNull(targets.lastIndex - 1)?.along ?: 0.0)) * FINISH_LEG_SHARE,
    )

    private var locked = false
    private var everLocked = false
    private var finished = false

    private var along = 0.0

    /** The farthest place confirmed: what is behind it is never asked for again. */
    private var reached = 0.0
    private var turnedAt = 0.0
    private var backwards = false

    /** Where the rider joined, and how much of the line was ridden since: what was skipped is not in it. */
    private var joinedAt = 0.0
    private var ridden = 0.0

    /** What could have been ridden unseen while the GPS was lost, until riding on settles the pass. */
    private var unseen = 0.0
    private var unseenFrom = 0.0

    private var matched: Fix? = null
    private var misses = 0
    private var probe: Probe? = null

    /** The pass that goes the rider's way, being ridden while the one matched says backwards. */
    private var otherPass: Probe? = null

    private var last: Fix? = null
    private var courseAnchor: Fix? = null
    private var course: Double? = null

    private val riding = RidingDetector()
    private var guidance: RouteGuidance? = null
    private var heardMillis = 0L

    /** Time spent standing with the GPS working, taken off the clock so that it is not a GPS loss. */
    private var stoodMillis = 0L

    /** While the rider stands, the guidance is the one from where they stopped: only the GPS is moving. */
    override fun onFix(fix: Fix): RouteGuidance {
        val moving = riding.isRiding(fix)
        val silence = fix.timeMillis - heardMillis
        heardMillis = fix.timeMillis
        val held = guidance
        if (!moving && held != null) {
            if (silence < GAP_SECONDS * 1_000) stoodMillis += silence
            return held
        }
        return progress(fix.copy(timeMillis = fix.timeMillis - stoodMillis)).also { guidance = it }
    }

    private fun progress(fix: Fix): RouteGuidance {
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
            val moved = GeoMath.haversineMeters(from.position, fix.position)
            advanceTo(match.alongMeters)
            passGoingTheirWay(fix)?.let { return lock(fix, it, restart = true) }
            finished = arrived(fix.position, moved)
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
            else match.lateralMeters + againstCourse(match, decisive = true) + abs(match.alongMeters - reached) * ALONG_WEIGHT
        }
        val expected = reached - nearBehindMeters..reached + nearAheadMeters
        if (candidate != null && candidate.alongMeters in expected && againstCourse(candidate) == 0.0) {
            return lock(fix, candidate.alongMeters)
        }

        val current = probe
        val continued = current?.let { continuation(fix, last ?: fix, it.along) }
            // A probe against the course is dropped as soon as another pass goes with it.
            ?.takeUnless {
                againstCourse(it) > 0 && candidate != null && againstCourse(candidate) == 0.0 &&
                    abs(candidate.alongMeters - it.alongMeters) >= probeMeters
            }
        probe = when {
            current != null && continued != null -> current.apply { move(continued.alongMeters) }
            else -> candidate?.let { Probe(it.alongMeters) }
        }
        val riding = probe
        if (riding != null && riding.advance >= probeMeters && !closesLoopEarly(riding.along)) return lock(fix, riding.along)

        if (!everLocked) return guidanceTo(RouteStatus.APPROACHING, position, path.start)
        if (riding != null && riding.retreat >= probeMeters) {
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
        along - reached > maxOf(loopMeters, unseen) && path.totalMeters - along < loopMeters &&
            GeoMath.haversineMeters(path.pointAt(reached), path.end) < loopMeters

    /** @param restart forgets the progress of the pass left behind, which may be ahead of this one. */
    private fun lock(fix: Fix, at: Double, restart: Boolean = false): RouteGuidance {
        if (!everLocked) joinedAt = at
        if (at - reached in 0.0..unseen) ridden += at - reached
        locked = true
        everLocked = true
        matched = fix
        misses = 0
        probe = null
        otherPass = null
        along = at
        turnedAt = at
        backwards = false
        reached = if (restart) at else maxOf(reached, at)
        return onRoute(fix.position, along)
    }

    /**
     * While backwards, the place on another pass over the same road once [PROBE_METERS] of it were
     * ridden along the course; null until then, or when the road is only ridden one way.
     */
    private fun passGoingTheirWay(fix: Fix): Double? {
        if (!backwards) {
            otherPass = null
            return null
        }
        val continued = otherPass?.let { pass ->
            continuation(fix, last ?: fix, pass.along)?.takeIf { againstCourse(it) == 0.0 }?.let { pass.apply { move(it.alongMeters) } }
        }
        val pass = continued ?: path.best(fix.position, 0.0, path.totalMeters) { match ->
            if (match.lateralMeters > corridor(match) || againstCourse(match) > 0 || abs(match.alongMeters - along) < probeMeters) null
            else match.lateralMeters + abs(match.alongMeters - reached) * ALONG_WEIGHT
        }?.let { Probe(it.alongMeters) }
        otherPass = pass
        return pass?.takeIf { it.advance >= probeMeters && !closesLoopEarly(it.along) }?.along
    }

    /**
     * At the end, by distance to it and not to the line, after riding half of what was left on joining
     * and never just the last stretch: living beside the end of a track is not arriving. A short track
     * has no room for a detour, so most of it has to be ridden.
     *
     * @param moved the ground since the last fix: the end counts from the fix that is nearest to it.
     */
    private fun arrived(position: LatLon, moved: Double): Boolean {
        val total = path.totalMeters
        val share = if (total < SHORT_METERS) 0.8 else 0.5
        val enough = maxOf((total - joinedAt) * share, minOf(total / 2, MIN_RIDDEN_METERS))
        val tolerance = maxOf(finishMeters, (moved / 2).coerceAtMost(FINISH_METERS))
        return along >= total - tolerance && ridden >= enough - tolerance &&
            GeoMath.haversineMeters(position, path.end) <= FINISH_METERS
    }

    private fun scaled(meters: Double, share: Double): Double = minOf(meters, path.totalMeters * share)

    /** The place on the line that best continues from [along], given the time and ground since [from]. */
    private fun continuation(fix: Fix, from: Fix, along: Double): PathMatch? {
        val seconds = (fix.timeMillis - from.timeMillis).coerceAtLeast(0) / 1_000.0
        val moved = GeoMath.haversineMeters(from.position, fix.position)
        // Unseen, the rider may have ridden any distance above the straight one: the course decides.
        val gap = seconds >= GAP_SECONDS
        val reach = if (gap) WINDOW_METERS + seconds * MAX_SPEED_MPS else NOISE_METERS + 2 * moved
        val nearest = nearest(fix, along, moved, reach, gap)
        if (gap || nearest == null || againstCourse(nearest) == 0.0) return nearest
        // Where the line turns back on itself the course lags behind, and by then the way back is out of reach.
        return nearest(fix, along, moved, reach + turnMeters, gap)?.takeIf { againstCourse(it) == 0.0 } ?: nearest
    }

    private fun nearest(fix: Fix, along: Double, moved: Double, reach: Double, gap: Boolean): PathMatch? =
        path.best(fix.position, along - reach, along + reach) { match ->
            if (match.lateralMeters > corridor(match)) return@best null
            val travelled = abs(match.alongMeters - along)
            if (travelled > reach) return@best null
            val weight = if (gap && travelled > moved) GAP_ALONG_WEIGHT else ALONG_WEIGHT
            match.lateralMeters + againstCourse(match, decisive = gap) + abs(travelled - moved) * weight
        }

    private fun advanceTo(to: Double) {
        when {
            !backwards && to >= turnedAt || backwards && to <= turnedAt -> turnedAt = to
            abs(to - turnedAt) >= (if (backwards) forwardAgainMeters else backwardsMeters) -> {
                backwards = !backwards
                turnedAt = to
            }
        }
        along = to
        if (to > reached) {
            ridden += to - reached
            reached = to
        }
        if (reached - unseenFrom >= probeMeters) unseen = 0.0
    }

    /** @param along null while a stray fix is not on the line: the distance is then the straight one. */
    private fun onRoute(position: LatLon, along: Double?): RouteGuidance {
        val target = targets.firstOrNull { it.passedAt > reached } ?: targets.last()
        val status = if (backwards) RouteStatus.WRONG_WAY else RouteStatus.ON_ROUTE
        val straight = guidanceTo(status, position, target.point, target.name, toEnd = target === targets.last())
        return if (along == null) straight else straight.copy(distanceMeters = (target.along - along).coerceAtLeast(0.0))
    }

    private fun finish(position: LatLon) = guidanceTo(RouteStatus.FINISHED, position, path.end, toEnd = true)

    /** Wider on long legs: a line drawn with few points cuts the corners of the road. */
    private fun corridor(match: PathMatch): Double =
        (match.legMeters * CORRIDOR_PER_LEG).coerceIn(corridorMeters, MAX_CORRIDOR_METERS)

    private fun againstCourse(match: PathMatch, decisive: Boolean = false): Double {
        val riding = course ?: return 0.0
        return when {
            abs(GeoMath.angularDelta(riding, match.courseDegrees)) <= OPPOSITE_DEGREES -> 0.0
            decisive -> DECISIVE_METERS
            else -> AGAINST_COURSE_METERS
        }
    }

    /** The receiver's course when it moves; else the one between places far enough apart to mean something. */
    private fun updateCourse(fix: Fix) {
        val silence = last?.let { (fix.timeMillis - it.timeMillis) / 1_000.0 } ?: 0.0
        if (silence >= GAP_SECONDS) {
            // The course from before the gap says nothing about how the rider comes out of it.
            course = null
            courseAnchor = null
            unseen = WINDOW_METERS + silence * MAX_SPEED_MPS
            unseenFrom = reached
        }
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
            path.best(waypoint.position, 0.0, path.totalMeters) { match -> match.lateralMeters.takeIf { it <= waypointMeters } }
                ?.let { Target(it.alongMeters, it.point, waypoint.name) }
        }.sortedBy { it.along }
        val end = Target(path.totalMeters, path.end, named.lastOrNull { it.along >= path.totalMeters - BEND_METERS }?.name)
        val bends = path.bends(BEND_METERS).map { Target(it, path.pointAt(it), null) }
        val places = named.map { it.along }
        val targets = ArrayList<Target>()
        for (target in (named + bends).sortedBy { it.along }) {
            val previous = targets.lastOrNull()?.along ?: 0.0
            if (target.along >= end.along - BEND_METERS) continue
            if (target.name == null) {
                val near = places.binarySearch(target.along).let { if (it >= 0) it else -it - 1 }
                val besideNamed = listOfNotNull(places.getOrNull(near - 1), places.getOrNull(near))
                    .any { abs(it - target.along) < BEND_METERS }
                if (besideNamed || target.along - previous < BEND_METERS) continue
            }
            val early = minOf(PASSED_METERS, (target.along - previous) * PASSED_SHARE)
            targets += Target(target.along, target.point, target.name, passedAt = target.along - early)
        }
        return targets + end
    }

    private companion object {
        const val CORRIDOR_METERS = 60.0
        const val MIN_CORRIDOR_METERS = 20.0
        const val CORRIDOR_PER_LEG = 0.1
        const val MAX_CORRIDOR_METERS = 300.0
        const val WAYPOINT_METERS = 100.0
        const val MAX_WAYPOINTS = 500

        /** Half of what the GPS tells apart: a bend that strays less, or closer to another, is not seen. */
        const val BEND_METERS = RESOLUTION_METERS / 2
        const val PASSED_METERS = 15.0
        const val PASSED_SHARE = 0.2
        const val FINISH_METERS = 60.0
        const val FINISH_LEG_SHARE = 0.4
        const val SHORT_METERS = 2_000.0
        const val MIN_RIDDEN_METERS = 1_000.0

        const val WINDOW_METERS = 100.0
        const val NOISE_METERS = 25.0
        const val TURN_METERS = 60.0
        const val MAX_SPEED_MPS = 45.0
        const val GAP_SECONDS = 10.0
        const val ALONG_WEIGHT = 0.1
        const val GAP_ALONG_WEIGHT = 0.01
        const val AGAINST_COURSE_METERS = 50.0
        const val DECISIVE_METERS = 1e6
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
