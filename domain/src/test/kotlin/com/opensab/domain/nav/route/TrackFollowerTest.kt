package com.opensab.domain.nav.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackFollowerTest {

    private val corner = dense(M(0, 0), M(1000, 0), M(1000, 1000))

    private fun assertGuides(guidance: RouteGuidance, status: RouteStatus, meters: Int, bearing: Int, tolerance: Int = 25) {
        assertEquals(status, guidance.status)
        assertEquals(meters.toDouble(), guidance.distanceMeters, tolerance.toDouble())
        val off = com.opensab.domain.geo.GeoMath.angularDelta(bearing.toDouble(), guidance.bearingDegrees)
        assertEquals("bearing ${guidance.bearingDegrees}", 0.0, off, 5.0)
    }

    @Test
    fun `far from the track it leads to the start`() {
        val rider = Rider(RouteFollower.of(track(corner)))
        assertGuides(rider.fix(M(-2000, 0)), RouteStatus.APPROACHING, 2000, 0)
    }

    @Test
    fun `it leads to the bend, then past it to the end`() {
        val rider = Rider(RouteFollower.of(track(corner)))
        assertGuides(rider.ride(M(0, 0), M(400, 0)), RouteStatus.ON_ROUTE, 600, 0)
        val after = rider.ride(M(420, 0), M(1000, 0), M(1000, 200))
        assertGuides(after, RouteStatus.ON_ROUTE, 800, 90)
        assertTrue(after.toEnd)
        assertEquals(RouteStatus.FINISHED, rider.ride(M(1000, 220), M(1000, 1000)).status)
    }

    @Test
    fun `it finishes once and stays finished`() {
        val rider = Rider(RouteFollower.of(track(corner)))
        rider.ride(M(0, 0), M(1000, 0), M(1000, 1000), M(1000, 2000))
        val first = rider.seen.indexOfFirst { it.status == RouteStatus.FINISHED }
        assertTrue(first > 0)
        assertTrue(rider.seen.drop(first).all { it.status == RouteStatus.FINISHED })
    }

    @Test
    fun `a gentle curve is cut into points that are worth a bearing`() {
        val curve = (0..90).map { Math.toRadians(it.toDouble()) }
            .map { M(2000 * kotlin.math.sin(it), 2000 - 2000 * kotlin.math.cos(it)) }
        val rider = Rider(RouteFollower.of(track(curve)))
        curve.forEach(rider::fix)
        assertEquals(RouteStatus.FINISHED, rider.seen.last().status)
        assertTrue(rider.seen.dropWhile { it.status == RouteStatus.ON_ROUTE }.all { it.status == RouteStatus.FINISHED })
        val bearings = rider.seen.map { it.bearingDegrees }
        assertTrue("starts north: ${bearings.first()}", bearings.first() < 30)
        assertTrue("several targets", rider.seen.zipWithNext().count { (a, b) -> b.distanceMeters > a.distanceMeters + 50 } >= 2)
    }

    @Test
    fun `hairpins twenty metres apart are ridden in order`() {
        val hairpins = dense(M(0, 0), M(500, 0), M(500, 30), M(0, 30), M(0, 60), M(500, 60))
        val rider = Rider(RouteFollower.of(track(hairpins)))
        rider.ride(M(0, 0), M(500, 0), M(500, 30), M(250, 30))
        assertGuides(rider.seen.last(), RouteStatus.ON_ROUTE, 250, 180)
        rider.ride(M(230, 30), M(0, 30), M(0, 60), M(500, 60))
        assertTrue(rider.seen.none { it.status == RouteStatus.OFF_ROUTE || it.status == RouteStatus.WRONG_WAY })
        assertEquals(RouteStatus.FINISHED, rider.seen.last().status)
    }

    @Test
    fun `a closed loop starts at its start and not at its end`() {
        val loop = arrayOf(M(0, 0), M(1000, 0), M(1000, 1000), M(0, 1000), M(0, 0))
        val rider = Rider(RouteFollower.of(track(dense(*loop))))
        assertGuides(rider.fix(M(0, 0)), RouteStatus.ON_ROUTE, 1000, 0)
        rider.ride(*loop)
        assertTrue(rider.seen.dropLast(3).none { it.status == RouteStatus.FINISHED })
        assertEquals(RouteStatus.FINISHED, rider.seen.last().status)
    }

    @Test
    fun `where the track crosses itself it keeps to the pass being ridden`() {
        val eight = arrayOf(M(0, 0), M(1000, 0), M(1000, 500), M(500, 500), M(500, -500))
        val rider = Rider(RouteFollower.of(track(dense(*eight))))
        assertGuides(rider.ride(M(0, 0), M(520, 0)), RouteStatus.ON_ROUTE, 480, 0)
        rider.ride(M(540, 0), M(1000, 0), M(1000, 500), M(500, 500), M(500, 0))
        assertGuides(rider.seen.last(), RouteStatus.ON_ROUTE, 500, 270)
        assertTrue(rider.seen.all { it.status == RouteStatus.ON_ROUTE })
    }

    @Test
    fun `a track that comes back along the same road is not the wrong way`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(1000, 0), M(0, 0)))))
        rider.ride(M(0, 0), M(1000, 0))
        assertGuides(rider.ride(M(980, 0), M(600, 0)), RouteStatus.ON_ROUTE, 600, 180)
        assertEquals(RouteStatus.FINISHED, rider.ride(M(580, 0), M(0, 0)).status)
        assertTrue(rider.seen.all { it.status == RouteStatus.ON_ROUTE || it.status == RouteStatus.FINISHED })
    }

    @Test
    fun `leaving the track is said after a few fixes, and leads back to it`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(5000, 0)))))
        rider.ride(M(0, 0), M(1000, 0))
        assertEquals("one stray fix says nothing", RouteStatus.ON_ROUTE, rider.fix(M(1010, 90)).status)
        val away = rider.ride(M(1000, 100), M(1000, 400))
        assertEquals(RouteStatus.OFF_ROUTE, away.status)
        assertGuides(away, RouteStatus.OFF_ROUTE, 400, 270)
    }

    @Test
    fun `rejoining further on skips what was missed`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(1000, 0), M(1000, 1000), M(3000, 1000)))))
        rider.ride(M(0, 0), M(500, 0), M(500, 1000), M(1000, 1000))
        assertTrue(rider.seen.any { it.status == RouteStatus.OFF_ROUTE })
        val back = rider.ride(M(1020, 1000), M(1500, 1000))
        assertGuides(back, RouteStatus.ON_ROUTE, 1500, 0)
        assertTrue(back.toEnd)
    }

    @Test
    fun `off the track near the start of a loop it does not jump to its end`() {
        val loop = arrayOf(M(0, 0), M(3000, 0), M(3000, 3000), M(0, 3000), M(0, 0))
        val rider = Rider(RouteFollower.of(track(dense(*loop))))
        rider.ride(M(0, 0), M(300, 0), M(300, 300), M(0, 300))
        rider.ride(M(0, 300), M(0, 0), M(500, 0))
        assertTrue(rider.seen.none { it.status == RouteStatus.FINISHED })
        assertGuides(rider.seen.last(), RouteStatus.ON_ROUTE, 2500, 0)
    }

    @Test
    fun `turning around on the track is the wrong way, and turning again is not`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(5000, 0)))))
        rider.ride(M(0, 0), M(2000, 0))
        val back = rider.ride(M(1980, 0), M(1500, 0))
        assertGuides(back, RouteStatus.WRONG_WAY, 3500, 0)
        assertEquals(RouteStatus.ON_ROUTE, rider.ride(M(1520, 0), M(1600, 0)).status)
    }

    @Test
    fun `a loop ridden backwards from its start is the wrong way`() {
        val loop = arrayOf(M(0, 0), M(3000, 0), M(3000, 3000), M(0, 3000), M(0, 0))
        val rider = Rider(RouteFollower.of(track(dense(*loop))))
        rider.ride(*loop.reversedArray().copyOf(3).requireNoNulls())
        assertEquals(RouteStatus.WRONG_WAY, rider.seen.last().status)
        assertTrue(rider.seen.none { it.status == RouteStatus.FINISHED })
    }

    @Test
    fun `riding to the start along the track does not begin it halfway`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(5000, 0)))))
        rider.ride(M(3000, 0), M(1000, 0))
        assertTrue(rider.seen.all { it.status == RouteStatus.APPROACHING })
        assertGuides(rider.seen.last(), RouteStatus.APPROACHING, 1000, 180)
    }

    @Test
    fun `joining halfway takes some riding along it, and crossing it does nothing`() {
        val line = track(dense(M(0, 0), M(5000, 0)))
        val crossing = Rider(RouteFollower.of(line))
        crossing.ride(M(2500, -500), M(2500, 500))
        assertTrue(crossing.seen.all { it.status == RouteStatus.APPROACHING })

        val joining = Rider(RouteFollower.of(line))
        assertGuides(joining.ride(M(2500, -300), M(2500, 0), M(3000, 0)), RouteStatus.ON_ROUTE, 2000, 0)
    }

    @Test
    fun `after a long tunnel it goes on from the exit`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(8000, 0), M(8000, 2000)))))
        rider.ride(M(0, 0), M(1000, 0))
        rider.gap(seconds = 250)
        assertGuides(rider.fix(M(6000, 0)), RouteStatus.ON_ROUTE, 2000, 0)
    }

    @Test
    fun `a long stop at a crossing does not change pass`() {
        val eight = arrayOf(M(0, 0), M(1000, 0), M(1000, 500), M(500, 500), M(500, -500))
        val rider = Rider(RouteFollower.of(track(dense(*eight))))
        rider.ride(M(0, 0), M(500, 0))
        rider.gap(seconds = 3_600)
        assertGuides(rider.fix(M(505, 2)), RouteStatus.ON_ROUTE, 495, 0)
    }

    @Test
    fun `it works with a receiver that reports no course`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(1000, 0), M(0, 0)))), withCourse = false)
        rider.ride(M(0, 0), M(1000, 0), M(0, 0))
        assertEquals(RouteStatus.FINISHED, rider.seen.last().status)
        assertTrue(rider.seen.none { it.status == RouteStatus.WRONG_WAY || it.status == RouteStatus.OFF_ROUTE })
    }

    @Test
    fun `named waypoints beside the track are points of it`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(5000, 0)), M(2000, 40) to "Fuel", M(3000, 900) to "Far")))
        val first = rider.ride(M(0, 0), M(500, 0))
        assertGuides(first, RouteStatus.ON_ROUTE, 1500, 0)
        assertEquals("Fuel", first.pointName)
        val second = rider.ride(M(520, 0), M(2100, 0))
        assertNotEquals("Far", second.pointName)
        assertTrue(second.toEnd)
    }

    @Test
    fun `a track drawn with few points allows for the corners it cuts`() {
        val rider = Rider(RouteFollower.of(track(listOf(M(0, 0), M(3000, 0), M(3000, 3000)))))
        rider.ride(M(0, 0), M(1000, 0), M(1500, 200), M(2000, 0))
        assertTrue(rider.seen.all { it.status == RouteStatus.ON_ROUTE })
    }

    @Test
    fun `riding parallel to the end is not arriving`() {
        val rider = Rider(RouteFollower.of(track(listOf(M(0, 0), M(4000, 0)))))
        rider.ride(M(0, 250), M(4600, 250))
        assertTrue(rider.seen.none { it.status == RouteStatus.FINISHED })
    }

    @Test
    fun `riding only the last stretch is not having ridden the track`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(4000, 0)))))
        rider.ride(M(3700, 0), M(4000, 0))
        assertTrue(rider.seen.none { it.status == RouteStatus.FINISHED })
    }

    @Test
    fun `joining halfway and riding the rest is arriving`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(4000, 0)))))
        rider.ride(M(2000, -300), M(2000, 0), M(4000, 0))
        assertEquals(RouteStatus.FINISHED, rider.seen.last().status)
    }

    private val outAndBack = track(dense(M(0, 0), M(2000, 0), M(0, 0)))

    @Test
    fun `the GPS lost on the way out and back on the way home goes on home`() {
        for (withCourse in listOf(true, false)) {
            val rider = Rider(RouteFollower.of(outAndBack), withCourse)
            rider.ride(M(0, 0), M(1000, 0))
            rider.gap(seconds = 110)
            rider.ride(M(980, 0), M(500, 0))
            assertGuides(rider.seen.last(), RouteStatus.ON_ROUTE, 500, 180)
            rider.ride(M(480, 0), M(0, 0))
            assertEquals("course reported: $withCourse", RouteStatus.FINISHED, rider.seen.last().status)
        }
    }

    @Test
    fun `the GPS lost near the start of a road ridden both ways goes on home`() {
        val rider = Rider(RouteFollower.of(outAndBack), withCourse = false)
        rider.ride(M(0, 0), M(500, 0))
        rider.gap(seconds = 200)
        rider.ride(M(480, 0), M(0, 0))
        assertEquals(RouteStatus.FINISHED, rider.seen.last().status)
    }

    @Test
    fun `coming back to the track after a gap takes the pass that goes the rider's way`() {
        val rider = Rider(RouteFollower.of(outAndBack))
        rider.ride(M(0, 0), M(1000, 0))
        rider.gap(seconds = 110)
        rider.ride(M(1000, 400), M(1000, 100), M(1000, 0), M(500, 0))
        assertGuides(rider.seen.last(), RouteStatus.ON_ROUTE, 500, 180)
        assertEquals(RouteStatus.FINISHED, rider.ride(M(480, 0), M(0, 0)).status)
    }

    @Test
    fun `turning around early on a road ridden both ways is not the wrong way for ever`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(5000, 0), M(0, 0)))))
        rider.ride(M(0, 0), M(3000, 0), M(2000, 0))
        assertGuides(rider.seen.last(), RouteStatus.ON_ROUTE, 2000, 180)
    }

    @Test
    fun `turning around at the start of a road ridden both ways is not arriving`() {
        val rider = Rider(RouteFollower.of(track(dense(M(0, 0), M(5000, 0), M(0, 0)))))
        rider.ride(M(0, 0), M(500, 0), M(0, 0))
        assertTrue(rider.seen.none { it.status == RouteStatus.FINISHED })
        assertGuides(rider.ride(M(0, 0), M(1000, 0)), RouteStatus.ON_ROUTE, 4000, 0)
    }

    @Test
    fun `it crosses the antimeridian`() {
        val points = (0..20).map { i ->
            val lon = 179.99 + i * 0.001
            com.opensab.domain.geo.LatLon(0.0, if (lon > 180) lon - 360 else lon)
        }
        val follower = RouteFollower.of(GpxRoute(null, RouteKind.TRACK, points.map { RoutePoint(it) }))
        val seen = points.mapIndexed { i, p ->
            follower.onFix(com.opensab.domain.ride.Fix(i * 10_000L, p.latitude, p.longitude))
        }
        assertEquals(2224.0, seen.first().distanceMeters, 5.0)
        assertFalse(seen.any { it.status == RouteStatus.OFF_ROUTE })
        assertEquals(RouteStatus.FINISHED, seen.last().status)
    }

    @Test
    fun `a short last leg is shown and ridden before arriving`() {
        for (spur in listOf(25, 35, 45, 100)) {
            val rider = Rider(RouteFollower.of(track(listOf(M(0, 0), M(1000, 0), M(1000, spur)))))
            val places = dense(M(0, 0), M(1000, 0), M(1000, spur), step = 5.0)
            val arrived = places.indexOfFirst { rider.fix(it).status == RouteStatus.FINISHED }
            assertTrue("spur $spur arrives", arrived >= 0)
            assertEquals("spur $spur arrives on it", 1000.0, places[arrived].north, 0.1)
            assertTrue("spur $spur is shown", rider.seen.take(arrived).any { it.toEnd && it.bearingDegrees in 60.0..100.0 })
        }
    }
}
