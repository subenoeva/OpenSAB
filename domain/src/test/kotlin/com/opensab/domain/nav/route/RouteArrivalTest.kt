package com.opensab.domain.nav.route

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.ride.Fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

/** Progress follows the rider whatever the speed and the precision; the end takes being there, or stays open. */
class RouteArrivalTest {

    private class Ride(route: GpxRoute, private val accuracy: Double = 5.0, private val reportsSpeed: Boolean = true) {
        private val follower = RouteFollower.of(route)
        private var time = 1_000_000L

        fun fix(at: M, speed: Double): RouteGuidance = at.position.let {
            time += 1_000
            follower.onFix(Fix(time, it.latitude, it.longitude, speedMps = speed.takeIf { reportsSpeed }, horizontalAccuracyMeters = accuracy))
        }

        /** Every place and what was shown there, at [speed] and one fix a second. */
        fun along(vararg corners: M, speed: Double) = dense(*corners, step = speed).map { it to fix(it, speed) }

        fun parked(at: M, seconds: Int) = List(seconds) { at to fix(at, 0.0) }
    }

    private fun both(vararg corners: M) = listOf(
        track(corners.toList()),
        GpxRoute(null, RouteKind.POINTS, corners.map { RoutePoint(it.position) }),
    )

    private val RouteGuidance.finished get() = status == RouteStatus.FINISHED

    private fun M.to(other: M) = hypot(north - other.north, east - other.east)

    @Test
    fun `a short last turn is shown and never taken for the end`() {
        for (spur in listOf(15, 25, 35, 45)) for (reportsSpeed in listOf(true, false)) {
            val turn = M(1000, 0)
            val end = M(1000, spur)
            for (route in both(M(0, 0), turn, end)) {
                val case = "${route.kind}, spur $spur, speed $reportsSpeed"
                val ride = Ride(route, reportsSpeed = reportsSpeed)
                val seen = ride.along(M(0, 0), turn, end, speed = 5.0) + ride.parked(end, 5)
                for ((place, shown) in seen) {
                    if (shown.finished) assertTrue("$case ends at $place", place.to(end) <= 10)
                    if (place.north < 980) assertTrue("$case, $place: $shown", !shown.toEnd && abs(shown.distanceMeters - (1000 - place.north)) < 2)
                }
                assertTrue("$case ends", seen.last().second.finished)
            }
        }
    }

    @Test
    fun `parked at the last turn, neither jumps nor drift end the route`() {
        val turn = M(1000, 0)
        val along = { meters: Double -> if (meters < 0) M(1000 + meters, 0.0) else M(1000.0, meters) }
        val across = { meters: Double -> M(1000.0, meters) }
        for (reportsSpeed in listOf(true, false)) for (route in both(M(0, 0), turn, M(1000, 25))) for (off in listOf(along, across)) {
            for (wait in 180..215) {
                val ride = Ride(route, accuracy = 15.0, reportsSpeed = reportsSpeed)
                ride.along(M(0, 0), turn, speed = 5.0)
                ride.parked(turn, wait)
                val wandering = listOf(-16.0, 16.0, 16.0, 0.0) + (0..300).map { 16 * sin(it / 50.0 * PI) }
                assertTrue("${route.kind}, speed $reportsSpeed, wait $wait", wandering.none { ride.fix(off(it), 0.0).finished })
            }
        }
    }

    @Test
    fun `a single jump onto the end is not arriving, however good it claims to be`() {
        for (reportsSpeed in listOf(true, false)) for (route in both(M(0, 0), M(1000, 0))) {
            val ride = Ride(route, accuracy = 3.0, reportsSpeed = reportsSpeed)
            ride.along(M(0, 0), M(950, 0), speed = 5.0)
            repeat(20) {
                assertTrue(!ride.fix(M(1000, 0), 5.0).finished)
                assertTrue(!ride.fix(M(1000, 0), 0.0).finished)
                assertTrue(!ride.fix(M(950, 0), 0.0).finished)
            }
        }
    }

    @Test
    fun `progress follows a rider at walking pace and with a poor GPS`() {
        for (pace in listOf(0.3, 0.8, 2.0)) for (accuracy in listOf(5.0, 25.0)) for (reportsSpeed in listOf(true, false)) {
            for (route in both(M(0, 0), M(300, 0))) {
                val ride = Ride(route, accuracy, reportsSpeed)
                val seen = ride.along(M(0, 0), M(300, 0), speed = pace)
                for ((place, shown) in seen.filter { it.first.north > 70 }) {
                    assertEquals("${route.kind}, pace $pace, accuracy $accuracy, speed $reportsSpeed, $place", 300 - place.north, shown.distanceMeters, 1.0)
                }
            }
        }
    }

    @Test
    fun `slowing down for the last metres still arrives`() {
        for (reportsSpeed in listOf(true, false)) for (route in both(M(0, 0), M(1000, 0), M(1000, 35))) {
            val ride = Ride(route, reportsSpeed = reportsSpeed)
            ride.along(M(0, 0), M(1000, 0), speed = 5.0)
            ride.along(M(1000, 0), M(1000, 35), speed = 0.8)
            assertTrue("${route.kind}, speed $reportsSpeed", ride.parked(M(1000, 35), 60).last().second.finished)
        }
    }

    @Test
    fun `without arriving the route stays open and tells the real distance`() {
        val end = M(1000, 0)
        for (route in both(M(0, 0), end)) {
            // The GPS is too poor to say, and past the end the distance grows again.
            for ((accuracy, away) in listOf(25.0 to M(1000, 0), 5.0 to M(1000, 40), 5.0 to M(1300, 0))) {
                val ride = Ride(route, accuracy)
                val seen = ride.along(M(0, 0), M(940, 0), away, speed = 20.0) + ride.parked(away, 30)
                assertTrue("${route.kind}, $away", seen.none { it.second.finished })
                for ((place, shown) in seen.takeLast(20)) assertEquals("${route.kind}, $away", place.to(end), shown.distanceMeters, 1.0)
            }
        }
    }

    @Test
    fun `points missed while the GPS was lost do not hold the guidance back`() {
        val line = dense(M(0, 0), M(3000, 0), step = 20.0)
        val ride = Ride(GpxRoute(null, RouteKind.POINTS, line.map { RoutePoint(it.position) }))
        ride.along(M(0, 0), M(500, 0), speed = 20.0)
        for ((place, shown) in ride.along(M(1200, 0), M(2900, 0), speed = 20.0).drop(3)) {
            assertTrue("$place: $shown", shown.distanceMeters <= 100 && abs(GeoMath.angularDelta(0.0, shown.bearingDegrees)) < 5)
        }
    }
}
