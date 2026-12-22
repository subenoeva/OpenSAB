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
            if (rider.fix(M(place.north + off(), place.east + off())).status == RouteStatus.FINISHED) return ridden
            ridden += step
        }
        return null
    }

    @Test
    fun `short tracks end where they end`() {
        val routes = mapOf(
            "square 50" to square(50),
            "square 100" to square(100),
            "square 200" to square(200),
            "circle 300" to circle(300),
            "circle 900" to circle(900),
            "circle 2500" to circle(2_500),
            "eight" to listOf(M(0, 0), M(50, 50), M(100, 0), M(50, -50), M(0, 0), M(-50, 50), M(-100, 0), M(-50, -50), M(0, 0)),
            "out and back 100" to listOf(M(0, 0), M(50, 0), M(0, 0)),
            "out and back 600" to listOf(M(0, 0), M(300, 0), M(0, 0)),
            "straight 50" to listOf(M(0, 0), M(50, 0)),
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
        for (side in listOf(50, 100, 200)) {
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
        for ((name, line) in shapes.filter { length(it.second) >= 100 && !it.first.endsWith(" 25") }) {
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
        val wrong = shapes.filter { !it.first.endsWith(" 10") && !it.first.endsWith(" 25") }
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
        for ((name, line) in shapes.filter { !it.first.endsWith(" 10") && !it.first.endsWith(" 25") }) {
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
}
