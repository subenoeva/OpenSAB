package com.opensab.app.ui.rides

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RideHighlightsTest {

    @Test
    fun emptyRideHasNoHighlights() {
        assertEquals(emptyList<RideHighlight>(), RideHighlights.of(emptyList()))
        assertEquals(emptyList<RideHighlight>(), RideHighlights.of(pieces(listOf(emptyList()))))
    }

    @Test
    fun findsMaxSpeedAndMaxAltitudeAtTheirExactPositions() {
        val origin = LatLon(42.5, -8.8)
        val altitudes = listOf(100.0, 110.0, 120.0, 130.0, 120.0, 110.0)
        val fixes = (0..5).map { i ->
            val pos = GeoMath.offsetMeters(origin, northMeters = i * 50.0, eastMeters = 0.0)
            Fix(
                timeMillis = i * 10_000L,
                latitude = pos.latitude,
                longitude = pos.longitude,
                altitudeMeters = altitudes[i],
                speedMps = when (i) {
                    4 -> 32.0
                    else -> 15.0
                },
                bearingDegrees = 0.0,
            )
        }

        val highlights = RideHighlights.of(pieces(listOf(fixes)))
        val speed = highlights.first { it.kind == HighlightKind.MAX_SPEED }
        val alt = highlights.first { it.kind == HighlightKind.MAX_ALTITUDE }

        assertEquals(32.0, speed.value, 0.01)
        assertEquals(fixes[4].position, speed.position)
        assertEquals(200.0, speed.distanceMeters, 1.0)
        assertEquals(fixes[3].position, alt.position)
        assertEquals(150.0, alt.distanceMeters, 1.0)
    }

    /** Without Doppler the speed is the one between two fixes, and across the pause it would be over 100 m/s. */
    @Test
    fun noLeanAndNoTopSpeedComeFromAPause() {
        val fixes = PausedRide.fixes.mapIndexed { i, fix ->
            fix.copy(timeMillis = fix.timeMillis - if (i > 100) 560_000 else 0, speedMps = null, bearingDegrees = if (i <= 100) 0.0 else 60.0)
        }

        val highlights = RideHighlights.of(PausedRide.ride(fixes = fixes).pieces)

        assertEquals(listOf(HighlightKind.MAX_SPEED), highlights.map { it.kind })
        assertEquals(10.0, highlights.single().value, 0.1)
    }

    @Test
    fun findsSustainedLeftAndRightLeanPeaks() {
        val origin = LatLon(42.5, -8.8)
        // 15 fixes at 1 s intervals, 20 m/s: first 7 turn right (+10 deg/s), next 7 turn left (-12 deg/s).
        var bearing = 0.0
        var pos = origin
        val fixes = (0 until 15).map { i ->
            if (i > 0) {
                pos = GeoMath.offsetMeters(pos, northMeters = 20.0, eastMeters = 0.0)
                bearing = (bearing + if (i <= 7) 10.0 else -12.0 + 360.0) % 360.0
            }
            Fix(
                timeMillis = i * 1_000L,
                latitude = pos.latitude,
                longitude = pos.longitude,
                speedMps = 20.0,
                bearingDegrees = bearing,
            )
        }

        val highlights = RideHighlights.of(pieces(listOf(fixes)))
        val right = highlights.firstOrNull { it.kind == HighlightKind.MAX_LEAN_RIGHT }
        val left = highlights.firstOrNull { it.kind == HighlightKind.MAX_LEAN_LEFT }

        assertTrue("Expected a right lean highlight", right != null && right.value > 10.0)
        assertTrue("Expected a left lean highlight", left != null && left.value > 10.0)
        assertTrue("Right peak should precede left peak", right!!.distanceMeters < left!!.distanceMeters)
    }
}
