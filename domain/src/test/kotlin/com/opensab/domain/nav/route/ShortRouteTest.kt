package com.opensab.domain.nav.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * Routes where every point is near the end from the start: being close to it means nothing, so
 * arriving has to come from having ridden the line.
 */
class ShortRouteTest {

    private fun square(side: Int) = listOf(M(0, 0), M(side, 0), M(side, side), M(0, side), M(0, 0))

    private fun circle(length: Int): List<M> {
        val radius = length / (2 * PI)
        return (0..72).map { val a = 2 * PI * it / 72; M(radius * sin(a), radius - radius * cos(a)) }
    }

    private fun length(line: List<M>) = line.zipWithNext { a, b -> hypot(b.north - a.north, b.east - a.east) }.sum()

    /** The place [meters] along [line]; past the end it keeps going straight. */
    private fun at(line: List<M>, meters: Double): M {
        var left = meters
        val legs = line.zipWithNext()
        for ((i, leg) in legs.withIndex()) {
            val (a, b) = leg
            val size = hypot(b.north - a.north, b.east - a.east)
            if (left <= size || i == legs.lastIndex) {
                return M(a.north + (b.north - a.north) * left / size, a.east + (b.east - a.east) * left / size)
            }
            left -= size
        }
        error("no legs")
    }

    /** Where along the line the end was announced, or null; a receiver off by up to [noise] metres each way. */
    private fun arrival(line: List<M>, step: Double, noise: Double, withCourse: Boolean, seed: Int, upTo: Double): Double? {
        val random = Random(seed)
        fun off() = if (noise > 0) random.nextDouble(-noise, noise) else 0.0
        val rider = Rider(RouteFollower.of(track(line)), withCourse)
        var ridden = 0.0
        while (ridden <= upTo) {
            val place = at(line, ridden)
            val heading = com.opensab.domain.geo.GeoMath.bearingDegrees(at(line, (ridden - 0.5).coerceAtLeast(0.0)).position, at(line, ridden + 0.5).position)
            if (rider.fix(M(place.north + off(), place.east + off()), heading).status == RouteStatus.FINISHED) return ridden
            ridden += step
        }
        return null
    }

    @Test
    fun `short tracks end where they end`() {
        val routes = mapOf(
            "square 100" to square(100),
            "square 200" to square(200),
            "circle 400" to circle(400),
            "circle 900" to circle(900),
            "circle 2500" to circle(2_500),
            "eight" to listOf(M(0, 0), M(50, 50), M(100, 0), M(50, -50), M(0, 0), M(-50, 50), M(-100, 0), M(-50, -50), M(0, 0)),
            "out and back 200" to listOf(M(0, 0), M(100, 0), M(0, 0)),
            "out and back 600" to listOf(M(0, 0), M(300, 0), M(0, 0)),
            "straight 100" to listOf(M(0, 0), M(100, 0)),
            "straight 300" to listOf(M(0, 0), M(300, 0)),
            "three laps" to square(100) + square(100).drop(1) + square(100).drop(1),
        )
        val wrong = mutableListOf<String>()
        for ((name, line) in routes) for (step in listOf(2.0, 5.0, 10.0)) for (noise in listOf(0.0, 3.0)) for (withCourse in listOf(true, false)) {
            val total = length(line)
            val early = maxOf(minOf(60.0, total * 0.1), step) + 3 * noise
            for (seed in 1..(if (noise > 0) 5 else 1)) {
                val arrived = arrival(line, step, noise, withCourse, seed, upTo = total + 2 * step)
                val case = "$name, step $step, noise $noise, course $withCourse, seed $seed: $arrived of $total"
                if (arrived == null || arrived < total - early) wrong += case
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `cutting a short circuit back to its start is not arriving`() {
        for (side in listOf(100, 200)) {
            val rider = Rider(RouteFollower.of(track(square(side))))
            for (place in dense(M(0, 0), M(side, 0), M(side / 2, 0), M(0, 0), step = 5.0)) rider.fix(place)
            assertTrue("turned back, side $side", rider.seen.none { it.status == RouteStatus.FINISHED })
            val across = Rider(RouteFollower.of(track(square(side))))
            for (place in dense(M(0, 0), M(side, 0), M(side, side / 2), M(0, 0), step = 5.0)) across.fix(place)
            assertTrue("cut across, side $side", across.seen.none { it.status == RouteStatus.FINISHED })
        }
    }

    /** Every shape at every size, also the ones too small to import. */
    private val sizes = listOf(10, 25, 50, 100, 200)
    private val shapes = sizes.flatMap { size ->
        listOf(
            "square $size" to square(size),
            "straight $size" to listOf(M(0, 0), M(size, 0)),
            "out and back $size" to listOf(M(0, 0), M(size, 0), M(0, 0)),
        )
    }

    /** The ones the reader lets in. */
    private val followable = shapes.filter { !track(it.second).isTooSmall() }

    @Test
    fun `standing still never ends a route, wherever it is`() {
        val wrong = mutableListOf<String>()
        for ((name, line) in shapes) for (route in listOf(track(line), points(line))) {
            val end = line.last()
            for (share in listOf(0.0, 0.25, 0.5, 0.75)) for (noise in listOf(0.0, 5.0)) for (withCourse in listOf(true, false)) {
                val place = at(line, length(line) * share)
                val random = Random(7)
                fun off() = if (noise > 0) random.nextDouble(-noise, noise) else 0.0
                val rider = Rider(RouteFollower.of(route), withCourse)
                repeat(300) { rider.fix(M(place.north + off(), place.east + off())) }
                if (rider.seen.any { it.status == RouteStatus.FINISHED }) wrong += "${route.kind} $name at $share, noise $noise, course $withCourse, end $end"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `a stop on the way changes neither the point nor the end`() {
        val wrong = mutableListOf<String>()
        for ((name, line) in followable) {
            for (route in listOf(track(line), points(line))) {
                val rider = Rider(RouteFollower.of(route))
                val total = length(line)
                for (metres in 0..(total * 0.6).toInt() step 5) rider.fix(at(line, metres.toDouble()))
                val before = rider.seen.last()
                repeat(120) { rider.fix(at(line, (total * 0.6).toInt() / 5 * 5.0)) }
                val after = rider.seen.last()
                if (before.status != after.status || kotlin.math.abs(before.distanceMeters - after.distanceMeters) > 1) wrong += "${route.kind} $name: $before, $after"
                for (metres in (total * 0.6).toInt()..total.toInt() step 5) rider.fix(at(line, metres.toDouble()))
                if (rider.fix(line.last()).status != RouteStatus.FINISHED) wrong += "${route.kind} $name does not end"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    /** The bearing shown along [line] against the leg being ridden, but for the last metres of each leg. */
    private fun offTheLine(name: String, line: List<M>, from: Double = 0.0, to: Double = length(line)): List<String> {
        val wrong = mutableListOf<String>()
        for (step in listOf(2.0, 5.0, 10.0)) for (withCourse in listOf(true, false)) {
            val rider = Rider(RouteFollower.of(track(line)), withCourse)
            var start = 0.0
            for ((a, b) in line.zipWithNext()) {
                val size = hypot(b.north - a.north, b.east - a.east)
                var done = 0.0
                while (done < size) {
                    val seen = rider.fix(at(line, start + done))
                    val leg = com.opensab.domain.geo.GeoMath.bearingDegrees(a.position, b.position)
                    val off = com.opensab.domain.geo.GeoMath.angularDelta(leg, seen.bearingDegrees)
                    val inside = start + done in from..to && done < size - 16
                    // Without a reported course a U-turn shows after some metres; the distance waits for it.
                    val metres = if (withCourse) kotlin.math.abs(seen.distanceMeters - (size - done)) else 0.0
                    if (inside && (kotlin.math.abs(off) > 5 || metres > 2)) {
                        wrong += "$name, step $step, course $withCourse, $done of $size: ${seen.bearingDegrees} for $leg, ${seen.distanceMeters} m"
                    }
                    done += step
                }
                start += size
            }
        }
        return wrong
    }

    @Test
    fun `the bearing follows the line and not the diagonal`() {
        val wrong = followable
            .flatMap { (name, line) -> offTheLine(name, line) }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun `a small block inside a long track is not cut either`() {
        val line = listOf(M(0, 0), M(2000, 0), M(2000, 100), M(2100, 100), M(2100, 150), M(2150, 150), M(2150, 3000))
        assertEquals(emptyList<String>(), offTheLine("blocks", line))
    }

    @Test
    fun `points close together are visited one by one`() {
        val wrong = mutableListOf<String>()
        for ((name, line) in followable) {
            for (step in listOf(2.0, 5.0, 10.0)) for (noise in listOf(0.0, 3.0)) for (seed in 1..(if (noise > 0) 5 else 1)) {
                val random = Random(seed)
                fun off() = if (noise > 0) random.nextDouble(-noise, noise) else 0.0
                val rider = Rider(RouteFollower.of(points(line)))
                val total = length(line)
                var ridden = 0.0
                while (ridden <= total && rider.seen.lastOrNull()?.status != RouteStatus.FINISHED) {
                    val place = at(line, ridden)
                    rider.fix(M(place.north + off(), place.east + off()))
                    ridden += step
                }
                // The last point is reached 60 m before it at most, and always on its own leg.
                val early = minOf(60.0, 0.4 * hypot(line[1].north - line[0].north, line[1].east - line[0].east)) + step + 2 * noise
                if (rider.seen.last().status != RouteStatus.FINISHED || ridden < total - early) wrong += "$name, step $step, noise $noise, seed $seed: $ridden of $total"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    private fun points(line: List<M>) = GpxRoute(null, RouteKind.POINTS, line.map { RoutePoint(it.position) })

    /** A parked phone: the position wanders, the receiver says it is not moving or says nothing. */
    private fun drift(route: GpxRoute, places: List<M>, speed: Double?, accuracy: Double): RouteFollower {
        val follower = RouteFollower.of(route)
        places.forEachIndexed { i, place ->
            val at = place.position
            val seen = follower.onFix(
                com.opensab.domain.ride.Fix(1_000_000L + i * 1_000, at.latitude, at.longitude, speedMps = speed, horizontalAccuracyMeters = accuracy)
            )
            assertTrue("${route.kind}, speed $speed, accuracy $accuracy, second $i at $place", seen.status != RouteStatus.FINISHED)
        }
        return follower
    }

    @Test
    fun `a position that wanders while parked never ends a route`() {
        val lines = listOf(41, 60, 100, 150).flatMap { size ->
            listOf(listOf(M(0, 0), M(size, 0)), listOf(M(0, 0), M(size, 0), M(0, 0)), square(size))
        }
        for (line in lines) for (route in listOf(track(line), points(line))) {
            val total = length(line)
            // Two quiet minutes, then a few jumps no larger than what the receiver admits to.
            val jumps = List(120) { M(20, 0) } + listOf(5, 15, 25, 35, 35, 35).map { M(it, 0) }
            drift(route, jumps, speed = 0.0, accuracy = 15.0)
            drift(route, jumps, speed = null, accuracy = 15.0)
            // The whole line in minutes, slower than anybody rides.
            for (pace in listOf(0.1, 0.3, 0.6)) {
                val slow = (0..(total / pace).toInt()).map { at(line, it * pace) } + List(60) { line.last() }
                for (speed in listOf(0.0, 0.4, null)) for (accuracy in listOf(5.0, 15.0)) drift(route, slow, speed, accuracy)
            }
            // However far it wanders, a receiver that says it is still is believed.
            drift(route, (0..total.toInt() step 5).map { at(line, it.toDouble()) }, speed = 0.0, accuracy = 15.0)
        }
    }

    @Test
    fun `wandering while stopped halfway does not spoil the rest of the ride`() {
        val line = square(150)
        for (route in listOf(track(line), points(line))) for (withCourse in listOf(true, false)) {
            val follower = RouteFollower.of(route)
            var time = 1_000_000L
            fun fix(place: M, speed: Double) = place.position.let {
                time += 1_000
                follower.onFix(com.opensab.domain.ride.Fix(time, it.latitude, it.longitude, speedMps = speed.takeIf { withCourse }, horizontalAccuracyMeters = 5.0))
            }
            for (metres in 0..220 step 10) fix(at(line, metres.toDouble()), 10.0)
            for (second in 0..300) fix(at(line, 220 + 30 * sin(second / 100.0 * PI)), 0.0)
            var seen = fix(at(line, 230.0), 10.0)
            for (metres in 240..500 step 10) seen = fix(at(line, metres.toDouble()), 10.0)
            assertEquals("${route.kind}", RouteStatus.ON_ROUTE, seen.status)
            for (metres in 510..600 step 10) seen = fix(at(line, metres.toDouble()), 10.0)
            assertEquals("${route.kind}", RouteStatus.FINISHED, seen.status)
        }
    }
}
