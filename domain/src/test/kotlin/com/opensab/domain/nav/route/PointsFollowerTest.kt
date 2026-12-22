package com.opensab.domain.nav.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PointsFollowerTest {

    private fun route(vararg points: Pair<M, String?>) =
        GpxRoute(null, RouteKind.POINTS, points.map { (at, name) -> RoutePoint(at.position, name) })

    @Test
    fun `it visits the points in order and finishes on the last`() {
        val rider = Rider(RouteFollower.of(route(M(0, 0) to "A", M(2000, 0) to "B", M(2000, 2000) to "C")))
        assertEquals(RouteStatus.APPROACHING, rider.fix(M(-500, 0)).status)
        assertEquals("B", rider.ride(M(-480, 0), M(500, 0)).pointName)
        // No road is known between two points, so nothing is ever off route.
        val detour = rider.ride(M(500, 0), M(500, 900), M(2000, 900), M(2000, 0), M(2000, 300))
        assertEquals("C", detour.pointName)
        assertEquals(1700.0, detour.distanceMeters, 20.0)
        assertEquals(RouteStatus.FINISHED, rider.ride(M(2000, 320), M(2000, 2000)).status)
        assertTrue(rider.seen.none { it.status == RouteStatus.OFF_ROUTE || it.status == RouteStatus.WRONG_WAY })
    }

    @Test
    fun `a point passed at a distance counts once the rider moves away`() {
        val rider = Rider(RouteFollower.of(route(M(0, 0) to "A", M(2000, 150) to "B", M(5000, 0) to "C")))
        assertEquals("B", rider.ride(M(0, 0), M(1900, 0)).pointName)
        assertEquals("C", rider.ride(M(1920, 0), M(2400, 0)).pointName)
    }

    @Test
    fun `reaching the next point skips the one left out`() {
        val rider = Rider(RouteFollower.of(route(M(0, 0) to "A", M(2000, 2000) to "B", M(4000, 0) to "C", M(6000, 0) to "D")))
        assertEquals("D", rider.ride(M(0, 0), M(4000, 0)).pointName)
    }

    @Test
    fun `a round trip does not finish where it starts`() {
        val rider = Rider(RouteFollower.of(route(M(0, 0) to "Home", M(2000, 0) to "Pass", M(0, 0) to "Home")))
        assertEquals("Pass", rider.ride(M(0, 0), M(100, 0)).pointName)
        assertEquals("Home", rider.ride(M(120, 0), M(2000, 0), M(1000, 0)).pointName)
        assertEquals(RouteStatus.FINISHED, rider.ride(M(980, 0), M(0, 0)).status)
    }

    @Test
    fun `passing near the last point is not arriving`() {
        val rider = Rider(RouteFollower.of(route(M(0, 0) to "A", M(2000, 0) to "B")))
        rider.ride(M(0, 0), M(1000, 150), M(3000, 150))
        assertTrue(rider.seen.none { it.status == RouteStatus.FINISHED })
    }

    @Test
    fun `coming home without the points in between is not arriving`() {
        val trip = route(M(0, 0) to "Home", M(5000, 0) to "Pass", M(0, 0) to "Home")
        val rider = Rider(RouteFollower.of(trip))
        rider.ride(M(0, 0), M(1000, 0), M(0, 0))
        assertTrue(rider.seen.none { it.status == RouteStatus.FINISHED })
        val approaching = Rider(RouteFollower.of(route(M(0, 0) to "A", M(2000, 0) to "B")))
        approaching.ride(M(3000, 0), M(1500, 0))
        assertTrue(approaching.seen.none { it.status == RouteStatus.FINISHED })
    }

    @Test
    fun `a single point is reached and done`() {
        val rider = Rider(RouteFollower.of(route(M(0, 0) to "Hut")))
        assertEquals(RouteStatus.ON_ROUTE, rider.fix(M(-1000, 0)).status)
        assertEquals(RouteStatus.FINISHED, rider.ride(M(-980, 0), M(0, 0)).status)
    }

    @Test
    fun `points the GPS cannot tell apart are one, and the last keeps its name`() {
        val rider = Rider(RouteFollower.of(route(M(0, 0) to "A", M(10, 0) to null, M(1000, 0) to "B", M(2000, 0) to null, M(2010, 0) to "C")))
        assertEquals("B", rider.ride(M(0, 0), M(20, 0)).pointName)
        val last = rider.ride(M(40, 0), M(1000, 0), M(1100, 0))
        assertEquals("C", last.pointName)
        assertTrue(last.toEnd)
        assertEquals(RouteStatus.FINISHED, rider.ride(M(1120, 0), M(2000, 0)).status)
    }

    @Test
    fun `a short last leg is ridden to its real end`() {
        for (spur in listOf(10, 21, 35, 45)) for (named in listOf(true, false)) {
            val rider = Rider(RouteFollower.of(route(M(0, 0) to "Start", M(1000, 0) to "Turn", M(1000, spur) to "Hotel".takeIf { named })))
            val places = dense(M(0, 0), M(1000, 0), M(1000, spur), step = 5.0)
            val arrived = places.indexOfFirst { rider.fix(it).status == RouteStatus.FINISHED }
            assertTrue("spur $spur arrives", arrived >= 0)
            val at = places[arrived]
            // Under 20 m it is no turn, and the end is announced as any other.
            if (spur > 20) assertEquals("spur $spur arrives on it", 1000.0, at.north, 0.1)
            assertTrue(kotlin.math.hypot(at.north - 1000, at.east - spur) <= 60)
            if (spur > 20) assertTrue(rider.seen.take(arrived).last().let { it.toEnd && it.bearingDegrees in 80.0..100.0 })
        }
    }

    @Test
    fun `close bends are all shown and ridden through`() {
        val corners = arrayOf(M(0, 0), M(500, 0), M(500, 30), M(530, 30), M(530, 60), M(560, 60), M(560, 600))
        for (step in listOf(3.0, 7.0, 12.0)) for (noise in listOf(0.0, 3.0)) for (seed in 1..5) {
            val random = kotlin.random.Random(seed)
            fun off() = if (noise > 0) random.nextDouble(-noise, noise) else 0.0
            val rider = Rider(RouteFollower.of(route(*corners.map { it to null }.toTypedArray())))
            val places = dense(*corners, step = step)
            for (place in places) rider.fix(M(place.north + off(), place.east + off()))
            assertEquals("step $step, noise $noise, seed $seed", RouteStatus.FINISHED, rider.seen.last().status)
            val finish = places[rider.seen.indexOfFirst { it.status == RouteStatus.FINISHED }]
            assertTrue(finish.north == 560.0 && finish.east >= 530)
        }
    }

    @Test
    fun `dense points along a road do not hold the guidance back`() {
        val line = dense(M(0, 0), M(1000, 0), M(1000, 1000), step = 8.0)
        val rider = Rider(RouteFollower.of(route(*line.map { it to null }.toTypedArray())))
        for (place in dense(M(0, 0), M(1000, 0), M(1000, 1000), step = 25.0)) {
            val seen = rider.fix(place)
            assertTrue("$place: ${seen.distanceMeters}", seen.distanceMeters <= 110)
        }
        assertEquals(RouteStatus.FINISHED, rider.seen.last().status)
    }
}
