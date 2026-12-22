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
            "square 25" to square(25),
            "square 50" to square(50),
            "square 150" to square(150),
            "circle 300" to circle(300),
            "circle 900" to circle(900),
            "circle 2500" to circle(2_500),
            "eight" to listOf(M(0, 0), M(50, 50), M(100, 0), M(50, -50), M(0, 0), M(-50, 50), M(-100, 0), M(-50, -50), M(0, 0)),
            "out and back 100" to listOf(M(0, 0), M(50, 0), M(0, 0)),
            "out and back 600" to listOf(M(0, 0), M(300, 0), M(0, 0)),
            "straight 40" to listOf(M(0, 0), M(40, 0)),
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

    @Test
    fun `standing at the start of a short circuit is not arriving`() {
        for (route in listOf(track(square(25)), track(square(100)), points(square(25)), points(square(50)))) {
            val random = Random(7)
            val rider = Rider(RouteFollower.of(route))
            repeat(300) { rider.fix(M(random.nextDouble(-4.0, 4.0), random.nextDouble(-4.0, 4.0))) }
            assertTrue(rider.seen.none { it.status == RouteStatus.FINISHED })
        }
    }

    @Test
    fun `points close together are visited one by one`() {
        for (side in listOf(40, 60, 100)) {
            val rider = Rider(RouteFollower.of(points(square(side))))
            val places = dense(*square(side).toTypedArray(), step = 5.0)
            places.forEach(rider::fix)
            val arrived = rider.seen.indexOfFirst { it.status == RouteStatus.FINISHED }
            assertTrue("side $side: $arrived of ${places.size}", arrived >= places.size * 0.8)
        }
    }

    private fun points(line: List<M>) = GpxRoute(null, RouteKind.POINTS, line.map { RoutePoint(it.position) })
}
