package com.opensab.domain.settings

import com.opensab.domain.ride.RideGnssMode
import com.opensab.domain.ride.store.RideRetention
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RideSettingsTest {

    private val lenientJson = Json { ignoreUnknownKeys = true }

    @Test
    fun theDefaultsAreTheRidersDecisions() {
        with(RideSettings()) {
            assertTrue(enabled)
            assertEquals(RideGnssMode.BALANCED, gnssMode)
            assertEquals(15, mergeWindowMinutes)
            assertEquals(RideRetention.FOREVER, retention)
            assertEquals(0, exportTrimMeters)
            assertEquals(emptyList<PrivateZone>(), privateZones)
            assertTrue(streetMap)
            assertEquals(RideMinimumDistance.OFF, minimumDistance)
            assertEquals(0.0, minimumMeters, 0.0)
        }
    }

    @Test
    fun theMinimumIsARoundFigureInTheRidersUnit() {
        fun figures(unit: RideDistanceUnit) = RideMinimumDistance.entries.map { it.inUnit(unit) }
        assertEquals(listOf(0, 5, 10, 20), figures(RideDistanceUnit.KILOMETERS))
        assertEquals(listOf(0, 3, 6, 12), figures(RideDistanceUnit.MILES))
        assertEquals(5_000.0, RideMinimumDistance.SHORT.meters(RideDistanceUnit.KILOMETERS), 0.0)
        assertEquals(4_828.032, RideMinimumDistance.SHORT.meters(RideDistanceUnit.MILES), 0.001)
        assertEquals(19_312.128, RideMinimumDistance.LONG.meters(RideDistanceUnit.MILES), 0.001)
    }

    @Test
    fun changingTheUnitKeepsTheStep() {
        val metric = RideSettings(minimumDistance = RideMinimumDistance.MEDIUM)
        assertEquals(10_000.0, metric.minimumMeters, 0.0)

        val imperial = metric.copy(distanceUnit = RideDistanceUnit.MILES)
        assertEquals(RideMinimumDistance.MEDIUM, imperial.minimumDistance)
        assertEquals(9_656.064, imperial.minimumMeters, 0.001)
    }

    @Test
    fun settingsSavedBeforeTheRideLogReadWithItsDefaults() {
        val stored = lenientJson.decodeFromString(AppSettings.serializer(), """{"autoConnect":false}""")

        assertFalse(stored.autoConnect)
        assertEquals(RideSettings(), stored.rides)
    }

    @Test
    fun theMergeWindowIsClampedToAnHour() {
        assertEquals(60 * 60_000L, RideSettings(mergeWindowMinutes = 90).mergeWindowMillis)
        assertEquals(0L, RideSettings(mergeWindowMinutes = -5).mergeWindowMillis)
    }
}
