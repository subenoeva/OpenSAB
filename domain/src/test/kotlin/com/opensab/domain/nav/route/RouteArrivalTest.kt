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

        fun gap(seconds: Int) { time += seconds * 1_000L }

        fun parked(at: M, seconds: Int) = List(seconds) { at to fix(at, 0.0) }
    }

    private fun both(vararg corners: M) = listOf(
        track(corners.toList()),
        GpxRoute(null, RouteKind.POINTS, corners.map { RoutePoint(it.position) }),
    )

    private val RouteGuidance.arrived get() = status == RouteStatus.ARRIVED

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
                    if (shown.arrived) assertTrue("$case ends at $place", place.to(end) <= 10)
                    if (place.north < 980) assertTrue("$case, $place: $shown", !shown.toEnd && abs(shown.distanceMeters - (1000 - place.north)) < 2)
                }
                assertTrue("$case ends", seen.last().second.arrived)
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
                assertTrue("${route.kind}, speed $reportsSpeed, wait $wait", wandering.none { ride.fix(off(it), 0.0).arrived })
            }
        }
    }

    @Test
    fun `a single jump onto the end is not arriving, however good it claims to be`() {
        for (reportsSpeed in listOf(true, false)) for (route in both(M(0, 0), M(1000, 0))) {
            val ride = Ride(route, accuracy = 3.0, reportsSpeed = reportsSpeed)
            ride.along(M(0, 0), M(950, 0), speed = 5.0)
            repeat(20) {
                assertTrue(!ride.fix(M(1000, 0), 5.0).arrived)
                assertTrue(!ride.fix(M(1000, 0), 0.0).arrived)
                assertTrue(!ride.fix(M(950, 0), 0.0).arrived)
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
    fun `a position that wanders within its precision does not leave the line`() {
        val bend = arrayOf(M(0, 0), M(1000, 0), M(1000, 1000))
        val back = arrayOf(M(0, 0), M(1000, 0), M(0, 0))
        // At walking pace the way out and the way back cannot be told apart with so much error.
        for ((corners, pace) in listOf(bend to 1.0, bend to 10.0, back to 10.0)) for (route in both(*corners)) for (accuracy in listOf(26.0, 50.0)) {
            for (reportsSpeed in listOf(true, false)) for (seed in 1L..3L) {
                val random = java.util.Random(seed)
                val ride = Ride(route, accuracy, reportsSpeed)
                var north = 0.0
                var east = 0.0
                for (place in dense(*corners, step = pace)) {
                    // Slow wandering, about as far as the receiver admits to.
                    north = north * 0.95 + random.nextGaussian() * accuracy * 0.15
                    east = east * 0.95 + random.nextGaussian() * accuracy * 0.15
                    val shown = ride.fix(M(place.north + north, place.east + east), pace)
                    assertEquals("${route.kind}, accuracy $accuracy, pace $pace, speed $reportsSpeed, seed $seed, $place", RouteStatus.ON_ROUTE, shown.status)
                }
                assertTrue("${route.kind} is on its last leg", ride.fix(corners.last(), pace).toEnd)
            }
        }
    }

    @Test
    fun `slowing down for the last metres still arrives`() {
        for (reportsSpeed in listOf(true, false)) for (route in both(M(0, 0), M(1000, 0), M(1000, 35))) {
            val ride = Ride(route, reportsSpeed = reportsSpeed)
            ride.along(M(0, 0), M(1000, 0), speed = 5.0)
            ride.along(M(1000, 0), M(1000, 35), speed = 0.8)
            assertTrue("${route.kind}, speed $reportsSpeed", ride.parked(M(1000, 35), 60).last().second.arrived)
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
                assertTrue("${route.kind}, $away", seen.none { it.second.arrived })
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

    /** Rides [way] from where it arrived and back: it stops being said at once, the guidance leads back, and it is said again. */
    private fun assertLeavesAndComesBack(case: String, ride: Ride, end: M, away: M) {
        assertTrue("$case arrives", ride.parked(end, 5).last().second.arrived)
        for ((place, shown) in ride.along(end, away, speed = 5.0).filter { it.first.to(end) > 15 }) {
            assertTrue("$case, $place: $shown", !shown.arrived)
            assertEquals("$case, $place", place.to(end), shown.distanceMeters, 1.0)
            assertEquals("$case, $place", 0.0, GeoMath.angularDelta(GeoMath.bearingDegrees(place.position, end.position), shown.bearingDegrees), 2.0)
        }
        ride.along(away, end, speed = 5.0)
        assertTrue("$case arrives again", ride.parked(end, 5).last().second.arrived)
    }

    @Test
    fun `arriving is said while there, and riding away brings the guidance back`() {
        val end = M(1000, 1000)
        for (reportsSpeed in listOf(true, false)) for (away in listOf(M(1000, 1200), M(1200, 1000), M(1000, 800))) {
            for (route in both(M(0, 0), M(1000, 0), end)) {
                val ride = Ride(route, reportsSpeed = reportsSpeed)
                ride.along(M(0, 0), M(1000, 0), end, speed = 10.0)
                assertLeavesAndComesBack("${route.kind}, speed $reportsSpeed, $away", ride, end, away)
            }
        }
    }

    @Test
    fun `stopping at a light just before the end does not close the route`() {
        for (reportsSpeed in listOf(true, false)) for (route in both(M(0, 0), M(1000, 0))) {
            val ride = Ride(route, reportsSpeed = reportsSpeed)
            ride.along(M(0, 0), M(990, 0), speed = 10.0)
            assertTrue("${route.kind}", ride.parked(M(990, 0), 60).last().second.arrived)
            val seen = ride.along(M(990, 0), M(1300, 0), speed = 10.0).filter { it.first.north > 1015 }
            assertTrue("${route.kind}", seen.none { it.second.arrived })
            assertEquals(300.0, seen.last().second.distanceMeters, 1.0)
        }
    }

    @Test
    fun `a circuit does not begin arrived, and leaving its end does not lose the way`() {
        val circuit = arrayOf(M(0, 0), M(1000, 0), M(1000, 1000), M(0, 1000), M(0, 0))
        for (reportsSpeed in listOf(true, false)) for (route in both(*circuit)) {
            val case = "${route.kind}, speed $reportsSpeed"
            val ride = Ride(route, reportsSpeed = reportsSpeed)
            assertTrue(case, ride.parked(M(0, 0), 60).none { it.second.arrived || it.second.toEnd })
            assertTrue(case, ride.along(*circuit, speed = 10.0).dropLast(2).none { it.second.arrived })
            assertLeavesAndComesBack(case, ride, M(0, 0), M(0, 200))
        }
    }

    @Test
    fun `the short way to the end of a U may say it arrived, but the guidance goes on`() {
        for (side in listOf(35, 500)) for (reportsSpeed in listOf(true, false)) for (lost in listOf(8, 30)) {
            val end = M(0, 150)
            for (route in both(M(0, 0), M(side, 0), M(side, 150), end)) {
                val ride = Ride(route, reportsSpeed = reportsSpeed)
                ride.parked(M(0, 0), 5)
                ride.gap(lost)
                val case = "${route.kind}, side $side, speed $reportsSpeed, $lost s"
                val arrived = ride.parked(end, 10).last().second.arrived
                val back = ride.along(end, M(-200, 150), speed = 5.0).filter { it.first.to(end) > 15 }
                assertTrue(case, back.none { it.second.arrived })
                if (arrived) assertEquals(case, 200.0, back.last().second.distanceMeters, 1.0)
            }
        }
    }

    @Test
    fun `losing the GPS on a small part of the route still arrives`() {
        for (route in both(M(0, 0), M(2000, 0), M(2000, 2000))) {
            val ride = Ride(route)
            ride.along(M(0, 0), M(1500, 0), speed = 20.0)
            ride.gap(40)
            ride.along(M(2000, 300), M(2000, 2000), speed = 20.0)
            assertTrue("${route.kind}", ride.parked(M(2000, 2000), 5).last().second.arrived)
        }
    }
}
