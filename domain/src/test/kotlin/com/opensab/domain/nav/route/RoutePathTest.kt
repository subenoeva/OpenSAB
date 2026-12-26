package com.opensab.domain.nav.route

import com.opensab.domain.geo.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoutePathTest {

    private fun RoutePath.reference(position: LatLon, radius: Double) =
        best(position, 0.0, totalMeters) { match -> match.lateralMeters.takeIf { it <= radius } }

    @Test
    fun `a waypoint on an out and back track keeps the first pass even at zero radius`() {
        val start = LatLon(0.0, 0.0)
        val path = RoutePath(listOf(start, LatLon(0.0, 0.5), start))
        val place = LatLon(0.0, 0.25)
        val expected = checkNotNull(path.reference(place, 0.0))
        assertEquals(90.0, expected.courseDegrees, 0.0)
        assertEquals(expected, path.nearestWithin(place, 0.0))
    }

    @Test
    fun `the radius includes its boundary on a track across the antimeridian`() {
        val path = RoutePath(listOf(LatLon(10.0, 179.99), LatLon(10.0, -179.99)))
        val place = LatLon(10.0001, -179.999)
        val expected = checkNotNull(path.reference(place, 100.0))
        assertEquals(expected, path.nearestWithin(place, expected.lateralMeters))
        assertNull(path.nearestWithin(place, Math.nextDown(expected.lateralMeters)))
    }

    @Test
    fun `waypoints match a full search including repeated positions and past either end`() {
        val line = listOf(M(0, 0), M(0, 0), M(80, 0), M(80, 0), M(40, 100), M(0, 50))
        val path = RoutePath(line.map { it.position })
        for (north in -40..120 step 10) for (east in -40..140 step 10) {
            val place = M(north, east).position
            for (radius in listOf(0.0, 20.0, 100.0)) {
                assertEquals(path.reference(place, radius), path.nearestWithin(place, radius))
            }
        }
    }
}
