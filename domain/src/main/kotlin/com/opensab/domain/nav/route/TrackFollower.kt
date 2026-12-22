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
 * A route of [RouteKind.POINTS] is followed on the line that joins them, with the same progress. The
 * road between two points is unknown, so it is never off the route nor the wrong way, a point is also
 * passed by reaching it from anywhere, and progress never goes back.
 *
 * Reaching the end of the line only shows it. Whether the route ends is for [RouteArrival].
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

    private val knowsRoad = route.kind == RouteKind.TRACK
    private val path = RoutePath(route.points.map { it.position })
    private val corridorMeters = scaled(CORRIDOR_METERS, 0.1).coerceAtLeast(MIN_CORRIDOR_METERS)
    private val probeMeters = scaled(PROBE_METERS, 0.25)
    private val rejoinMeters = scaled(REJOIN_METERS, 0.25)
    private val nearBehindMeters = scaled(NEAR_BEHIND_METERS, 0.1)
    private val nearAheadMeters = scaled(NEAR_AHEAD_METERS, 0.1)
    private val backwardsMeters = scaled(BACKWARDS_METERS, 0.2)
    private val forwardAgainMeters = scaled(FORWARD_AGAIN_METERS, 0.1)
    private val turnMeters = scaled(TURN_METERS, 0.4)
    private val loopMeters = scaled(LOOP_METERS, 0.25)
    private val waypointMeters = scaled(WAYPOINT_METERS, 0.1).coerceAtLeast(MIN_CORRIDOR_METERS)

    private val targets = targetsOf(route)

    private val arrival = RouteArrival(path.end)

    private var locked = false
    private var everLocked = false

    private var along = 0.0

    /** The farthest place confirmed: what is behind it is never asked for again. */
    private var reached = 0.0
    private var turnedAt = 0.0
    private var backwards = false

    /** The parts of the line ridden with the GPS seeing it: what was skipped or not seen is not in it. */
    private val ridden = BooleanArray(RIDDEN_PARTS)

    /** Ridden anywhere since the last progress, in steps longer than what a parked phone wanders. */
    private var seen = 0.0
    private var seenFrom: Fix? = null

    /** How far a fix may be off by what the receiver admits to, which gives most of them and not all. */
    private var error = 0.0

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

    override fun onFix(fix: Fix): RouteGuidance {
        if (!arrival.finished) {
            error = (fix.horizontalAccuracyMeters ?: 0.0) * ERROR_PER_ACCURACY
            updateCourse(fix)
            updateSeen(fix)
            val guidance = if (locked) follow(fix) else search(fix)
            last = fix
            val onLastLeg = locked && guidance.toEnd && path.totalMeters - along <= RESOLUTION_METERS
            arrival.onFix(fix, due = onLastLeg && ridden.count { it } >= RIDDEN_PARTS * RouteArrival.MOST)
            if (!arrival.finished) return guidance
        }
        return guidanceTo(RouteStatus.FINISHED, fix.position, path.end, toEnd = true)
    }

    private fun follow(fix: Fix): RouteGuidance {
        val from = matched ?: fix
        val match = continuation(fix, from, along)
        if (match != null) {
            matched = fix
            misses = 0
            // A jump along the line is not riding it: no more than the ground covered counts.
            if (!isGap(from, fix)) markRidden(along, minOf(match.alongMeters, along + GeoMath.haversineMeters(from.position, fix.position)))
            advanceTo(match.alongMeters)
            passGoingTheirWay(fix)?.let { return lock(fix, it, restart = knowsRoad) }
            return onRoute(fix.position, along)
        }
        if (++misses < MISSES_TO_LEAVE && knowsRoad) return onRoute(fix.position, along = null)
        locked = false
        probe = null
        return search(fix)
    }

    private fun search(fix: Fix): RouteGuidance {
        val position = fix.position
        pointReached(position)?.let { return lock(fix, it) }
        val behind = if (knowsRoad) 0.0 else reached - nearBehindMeters
        val candidate = path.best(position, behind, path.totalMeters) { match ->
            if (match.lateralMeters > corridor(match) || match.alongMeters < behind) null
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
        if (riding != null && hasJoined(riding, position) && !closesLoopEarly(riding.along)) return lock(fix, riding.along)

        if (!everLocked) return guidanceTo(RouteStatus.APPROACHING, position, path.start)
        if (!knowsRoad) return onRoute(position, along = null)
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

    /**
     * Without knowing the road there is no riding along it to wait for: going the way of the line,
     * close to it, is enough. Not so where the line has another pass before that one, because a road
     * that winds may go for a while the way of the return.
     */
    private fun hasJoined(riding: Probe, position: LatLon): Boolean {
        if (knowsRoad) return riding.advance >= probeMeters
        if (riding.advance < rejoinMeters) return false
        val near = maxOf(corridorMeters, error)
        fun isNear(from: Double, to: Double) = path.best(position, from, to) { match ->
            match.lateralMeters.takeIf { it <= near && match.alongMeters in from..to }
        } != null
        if (!isNear(riding.along - rejoinMeters, riding.along + rejoinMeters) && riding.advance < probeMeters) return false
        return riding.along <= maxOf(reached + unseen, nextTarget().along) || !isNear(reached + 1, riding.along - 2 * near)
    }

    /**
     * Without knowing the road, the place of the next point if the rider is at it. Or of a later one, if
     * the way there was about as direct as the line: being back where a round trip started is not having
     * ridden it.
     */
    private fun pointReached(position: LatLon): Double? {
        if (knowsRoad) return null
        if (!everLocked && GeoMath.haversineMeters(position, path.start) <= REACH_METERS) return 0.0
        val next = nextIndex()
        val from = path.pointAt(reached)
        val until = if (everLocked) targets.lastIndex else minOf(next, targets.lastIndex - 1)
        return (next..minOf(until, next + LOOKAHEAD)).firstOrNull {
            val target = targets[it]
            val spacing = minOf(target.along - (targets.getOrNull(it - 1)?.along ?: 0.0), (targets.getOrNull(it + 1)?.along ?: Double.MAX_VALUE) - target.along)
            GeoMath.haversineMeters(position, target.point) <= minOf(REACH_METERS, spacing * REACH_SHARE).coerceAtLeast(PASSED_METERS) &&
                (it == next || target.along - reached <= GeoMath.haversineMeters(from, target.point) * SHORTCUT)
        }?.let { targets[it].along }
    }

    /** Coming back to the start of a loop by its last stretch is not having ridden the loop. */
    private fun closesLoopEarly(along: Double): Boolean =
        along - reached > maxOf(loopMeters, unseen) && path.totalMeters - along < loopMeters &&
            GeoMath.haversineMeters(path.pointAt(reached), path.end) < loopMeters

    /** @param restart forgets the progress of the pass left behind, which may be ahead of this one. */
    private fun lock(fix: Fix, at: Double, restart: Boolean = false): RouteGuidance {
        if (at > reached) {
            // Between two points the road may be away from the line, and riding it counts. A shortcut does not.
            if (!knowsRoad && seen >= (at - reached) * NO_SHORTCUT) markRidden(reached, at)
            seen = 0.0
        }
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
            else if (!knowsRoad && match.alongMeters !in reached..nextTarget().along) null
            else match.lateralMeters + abs(match.alongMeters - reached) * ALONG_WEIGHT
        }?.let { Probe(it.alongMeters) }
        otherPass = pass
        return pass?.takeIf { it.advance >= probeMeters && !closesLoopEarly(it.along) }?.along
    }

    private fun scaled(meters: Double, share: Double): Double = minOf(meters, path.totalMeters * share)

    /** The place on the line that best continues from [along], given the time and ground since [from]. */
    private fun continuation(fix: Fix, from: Fix, along: Double): PathMatch? {
        val seconds = secondsBetween(from, fix)
        val moved = GeoMath.haversineMeters(from.position, fix.position)
        // Unseen, the rider may have ridden any distance above the straight one: the course decides.
        val gap = isGap(from, fix)
        val reach = if (gap) WINDOW_METERS + seconds * MAX_SPEED_MPS else NOISE_METERS + 2 * moved
        val nearest = nearest(fix, along, moved, reach, gap)
        if (gap || nearest == null || againstCourse(nearest) == 0.0) return nearest
        // Where the line turns back on itself the course lags behind, and by then the way back is out of reach.
        return nearest(fix, along, moved, reach + turnMeters, gap)?.takeIf { againstCourse(it) == 0.0 } ?: nearest
    }

    private fun secondsBetween(from: Fix, to: Fix): Double = (to.timeMillis - from.timeMillis).coerceAtLeast(0) / 1_000.0

    private fun isGap(from: Fix, to: Fix): Boolean = secondsBetween(from, to) >= GAP_SECONDS

    private fun nearest(fix: Fix, along: Double, moved: Double, reach: Double, gap: Boolean): PathMatch? =
        path.best(fix.position, along - reach, along + reach) { match ->
            if (match.lateralMeters > corridor(match)) return@best null
            val travelled = abs(match.alongMeters - along)
            if (travelled > reach) return@best null
            val weight = if (gap && travelled > moved) GAP_ALONG_WEIGHT else ALONG_WEIGHT
            match.lateralMeters + againstCourse(match, decisive = gap) + abs(travelled - moved) * weight
        }

    private fun markRidden(from: Double, to: Double) {
        if (to <= from) return
        fun part(along: Double) = (along / path.totalMeters * RIDDEN_PARTS).toInt().coerceIn(0, RIDDEN_PARTS - 1)
        ridden.fill(true, part(from), part(to) + 1)
    }

    private fun advanceTo(to: Double) {
        when {
            !backwards && to >= turnedAt || backwards && to <= turnedAt -> turnedAt = to
            abs(to - turnedAt) >= (if (backwards) forwardAgainMeters else maxOf(backwardsMeters, 2 * error)) -> {
                backwards = !backwards
                turnedAt = to
            }
        }
        along = to
        if (to > reached) {
            reached = to
            seen = 0.0
        }
        if (reached - unseenFrom >= probeMeters) unseen = 0.0
    }

    /**
     * The distance is along the line, but never less than the straight one: beside a point is not on it.
     *
     * @param along null while a stray fix is not on the line.
     */
    private fun onRoute(position: LatLon, along: Double?): RouteGuidance {
        val target = nextTarget()
        val status = if (backwards && knowsRoad) RouteStatus.WRONG_WAY else RouteStatus.ON_ROUTE
        val straight = guidanceTo(status, position, target.point, target.name, toEnd = target === targets.last())
        return if (along == null) straight else straight.copy(distanceMeters = maxOf(target.along - along, straight.distanceMeters))
    }

    private fun nextTarget(): Target = targets[nextIndex()]

    private fun nextIndex(): Int {
        val after = -targets.binarySearch { if (it.passedAt > reached) 1 else -1 } - 1
        return minOf(after, targets.lastIndex)
    }

    /** Wider on long legs: a line drawn with few points cuts the corners of the road. */
    private fun corridor(match: PathMatch): Double {
        val narrow = maxOf(corridorMeters, error)
        // Past the end of a leg without having taken the next one, the rider has left it.
        if (match.beyondLeg && !knowsRoad) return narrow
        return (match.legMeters * CORRIDOR_PER_LEG).coerceIn(narrow, MAX_CORRIDOR_METERS)
    }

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
        val before = last
        if (before != null && isGap(before, fix)) {
            // The course from before the gap says nothing about how the rider comes out of it.
            course = null
            courseAnchor = null
            unseen = WINDOW_METERS + secondsBetween(before, fix) * MAX_SPEED_MPS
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

    private fun updateSeen(fix: Fix) {
        val from = seenFrom
        val before = last
        if (from == null || before == null || isGap(before, fix)) {
            seenFrom = fix
            return
        }
        val moved = GeoMath.haversineMeters(from.position, fix.position)
        if (moved < maxOf(COURSE_METERS, 2 * error)) return
        seen += moved
        seenFrom = fix
    }

    private fun namedTargets(route: GpxRoute): List<Target> = if (!knowsRoad) {
        route.points.mapIndexedNotNull { i, point -> point.name?.let { Target(path.alongOf(i), point.position, it) } }
    } else {
        route.waypoints.take(MAX_WAYPOINTS).mapNotNull { waypoint ->
            path.best(waypoint.position, 0.0, path.totalMeters) { match -> match.lateralMeters.takeIf { it <= waypointMeters } }
                ?.let { Target(it.alongMeters, it.point, waypoint.name) }
        }.sortedBy { it.along }
    }

    private fun targetsOf(route: GpxRoute): List<Target> {
        val named = namedTargets(route)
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
        return if (knowsRoad) targets + end else withPointsBetween(targets + end, route)
    }

    /** Points on a straight are also places to visit, but planners draw one every few metres: those [RESOLUTION_METERS] apart. */
    private fun withPointsBetween(targets: List<Target>, route: GpxRoute): List<Target> = buildList {
        var i = 0
        for (target in targets) {
            while (i < route.points.size && path.alongOf(i) <= target.along - RESOLUTION_METERS) {
                val along = path.alongOf(i)
                if (along - (lastOrNull()?.along ?: 0.0) >= RESOLUTION_METERS) {
                    add(Target(along, route.points[i].position, null, passedAt = along - RESOLUTION_METERS * PASSED_SHARE))
                }
                i++
            }
            add(target)
        }
    }

    private companion object {
        const val CORRIDOR_METERS = 60.0
        const val ERROR_PER_ACCURACY = 1.5
        const val MIN_CORRIDOR_METERS = 20.0
        const val CORRIDOR_PER_LEG = 0.1
        const val MAX_CORRIDOR_METERS = 300.0
        const val WAYPOINT_METERS = 100.0
        const val MAX_WAYPOINTS = 500

        const val PASSED_SHARE = 0.2
        const val REACH_METERS = 60.0
        const val REACH_SHARE = 0.4
        const val SHORTCUT = 1.5
        const val NO_SHORTCUT = 0.8
        const val LOOKAHEAD = 50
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

        const val RIDDEN_PARTS = 1_000
        const val MISSES_TO_LEAVE = 3
        const val BACKWARDS_METERS = 80.0
        const val FORWARD_AGAIN_METERS = 40.0
        const val PROBE_METERS = 150.0
        const val REJOIN_METERS = 40.0
        const val NEAR_BEHIND_METERS = 200.0
        const val NEAR_AHEAD_METERS = 300.0
        const val LOOP_METERS = 1_000.0
    }
}
