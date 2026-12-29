package com.opensab.app.ui.rides

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.metrics.RecordedTrack
import com.opensab.domain.settings.PrivateZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RidePostcardModelTest {

    private fun track(count: Int = 20): List<Fix> {
        val origin = LatLon(42.5, -8.8)
        return (0 until count).map { i ->
            val pos = GeoMath.offsetMeters(origin, northMeters = i * 50.0, eastMeters = i * 10.0)
            Fix(
                timeMillis = i * 10_000L,
                latitude = pos.latitude,
                longitude = pos.longitude,
                altitudeMeters = 100.0 + i * 5.0,
                speedMps = 15.0,
            )
        }
    }

    @Test
    fun postcardRespectsTrimMetersAndPrivateZones() {
        val fixes = track(20) // ~1000 m total
        val full = RidePostcardBuilder.build(listOf(RecordedTrack(fixes)), trimMeters = 0, zones = emptyList())
        val trimmed = RidePostcardBuilder.build(listOf(RecordedTrack(fixes)), trimMeters = 200, zones = emptyList())

        val fullBounds = requireNotNull(full.bounds)
        val trimmedBounds = requireNotNull(trimmed.bounds)
        assertTrue(trimmed.segments.flatten().size < full.segments.flatten().size)
        assertTrue(trimmedBounds.minLatitude > fullBounds.minLatitude)
        assertTrue(trimmedBounds.maxLatitude < fullBounds.maxLatitude)

        val mid = fixes[10]
        val withZone = RidePostcardBuilder.build(
            listOf(RecordedTrack(fixes)),
            trimMeters = 0,
            zones = listOf(PrivateZone(mid.latitude, mid.longitude, 120)),
        )
        assertEquals(2, withZone.segments.size)
    }

    @Test
    fun elevationSilhouetteIsNormalizedBetweenZeroAndOne() {
        val data = RidePostcardBuilder.build(listOf(RecordedTrack(track(20))), trimMeters = 0, zones = emptyList())

        assertTrue(data.elevation.size >= 2)
        assertEquals(0f, data.elevation.min(), 0.01f)
        assertEquals(1f, data.elevation.max(), 0.01f)
    }
}
