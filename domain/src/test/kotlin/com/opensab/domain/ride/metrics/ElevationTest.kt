package com.opensab.domain.ride.metrics

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ElevationTest {

    private val origin = LatLon(42.5, -8.8)

    @Test
    fun goldenHysteresisCountsOnlyRisesAndDropsPastTheThreshold() {
        val result = Elevation.accumulate(listOf(100.0, 103.0, 106.0, 104.0, 110.0, 108.0, 101.0), threshold = 5.0)

        assertEquals(GainLoss(gainMeters = 6.0, lossMeters = 5.0), result)
    }

    @Test
    fun theShortMedianRemovesASingleSpike() {
        val times = (0L..6L).map { it * 1_000 }

        assertEquals(List(7) { 10.0 }, Elevation.medianOverTime(times, listOf(10.0, 10.0, 10.0, 50.0, 10.0, 10.0, 10.0)))
    }

    @Test
    fun aFlatRideWithPressureSwingingBySeveralMetresClimbsNothing() {
        // At 1 Hz, three seconds 4 m up and three back, for four minutes: wind on the phone at speed.
        val fixes = (0L..240L).map { second ->
            val altitude = if ((second / 3) % 2 == 0L) 10.0 else 14.0
            fixAt(second, east(origin, second * 20.0), pressure = pressureAt(altitude))
        }

        val stats = Elevation.of(fixes)

        assertEquals(0.0, stats.gainMeters!!, 1e-9)
        assertEquals(0.0, stats.lossMeters!!, 1e-9)
    }

    @Test
    fun aRealClimbOfFortyMetresIsStillCounted() {
        val fixes = (0L..240L).map { second ->
            val altitude = 10.0 + 40.0 * (second.coerceIn(60, 180) - 60) / 120.0
            fixAt(second, east(origin, second * 20.0), pressure = pressureAt(altitude))
        }

        assertEquals(40.0, Elevation.of(fixes).gainMeters!!, 2.0)
    }

    private fun pressureAt(altitude: Double): Double = 1_013.25 * Math.pow(1.0 - altitude / 44_330.0, 5.255)

    @Test
    fun aPauseNeitherClimbsNorBlursTheSidesOfIt() {
        val low = (0L..60L).map { fixAt(it, east(origin, it * 10.0), altitude = 100.0) }
        val high = (61L..121L).map { fixAt(it, east(origin, it * 10.0), altitude = 300.0) }

        val paused = listOf(TrackPiece(low, GapBefore.NONE), TrackPiece(high, GapBefore.PAUSE))
        val stats = Elevation.of(paused)

        assertEquals(0.0, stats.gainMeters!!, 1e-9)
        assertEquals(100.0, stats.minMeters!!, 1e-9)
        assertEquals(300.0, stats.maxMeters!!, 1e-9)
        assertEquals(low.map { it.timeMillis to 100.0 } + high.map { it.timeMillis to 300.0 }, Elevation.series(paused).second)

        val ignitionOff = listOf(TrackPiece(low, GapBefore.NONE), TrackPiece(high, GapBefore.IGNITION_OFF))
        assertEquals("only a pause starts over", Elevation.of(low + high), Elevation.of(ignitionOff))
    }

    @Test
    fun theBarometerIsAnchoredOnceForTheWholeRide() {
        fun fixes(from: Long, altitude: Double) = (from..from + 60).map {
            fixAt(it, east(origin, it * 10.0), altitude = 500.0, verticalAccuracy = 3.0, pressure = pressureAt(altitude))
        }

        val series = Elevation.series(listOf(TrackPiece(fixes(0, 100.0), GapBefore.NONE), TrackPiece(fixes(600, 150.0), GapBefore.PAUSE))).second

        assertEquals(500.0, series.first().second, 0.01)
        assertEquals(550.0, series.last().second, 0.01)
    }

    @Test
    fun usesTheBarometerWhenFourFixesInFiveCarryPressure() {
        val fixes = (0L..4L).map { fixAt(it, east(origin, it * 10.0), altitude = 50.0, pressure = if (it == 0L) null else 1_000.0) }

        assertEquals(AltitudeSource.BAROMETER, Elevation.of(fixes).source)
    }

    @Test
    fun usesTheGnssWhenFewerThanFourFixesInFiveCarryPressure() {
        val fixes = (0L..4L).map { fixAt(it, east(origin, it * 10.0), altitude = 50.0, pressure = if (it < 2L) null else 1_000.0) }

        assertEquals(AltitudeSource.GNSS, Elevation.of(fixes).source)
    }

    @Test
    fun theBarometerIsAnchoredToTheGnssSeaLevelAltitudeOfTheFirstMinute() {
        val fixes = (0L..9L).map {
            fixAt(it, east(origin, it * 10.0), altitude = 120.0, verticalAccuracy = 5.0, pressure = 1_013.25)
        }

        val stats = Elevation.of(fixes)

        assertEquals(120.0, stats.minMeters!!, 1e-6)
        assertEquals(120.0, stats.maxMeters!!, 1e-6)
    }

    @Test
    fun theGnssThresholdIsFiveMetres() {
        val altitudes = listOf(100.0, 100.0, 104.0, 104.0, 104.0, 104.0, 104.0, 100.0, 100.0, 100.0, 100.0, 100.0)
        val fixes = altitudes.mapIndexed { i, alt -> fixAt(i.toLong(), east(origin, i * 10.0), altitude = alt) }

        val stats = Elevation.of(fixes)

        assertEquals(0.0, stats.gainMeters!!, 1e-9)
        assertEquals(0.0, stats.lossMeters!!, 1e-9)
    }

    @Test
    fun withoutAnyAltitudeThereIsNoElevation() {
        val stats = Elevation.of((0L..4L).map { fixAt(it, east(origin, it * 10.0)) })

        assertEquals(AltitudeSource.NONE, stats.source)
        assertNull(stats.gainMeters)
        assertNull(stats.maxMeters)
    }

    /** In Spain the ellipsoid sits ~50 m above sea level: a receiver flipping between both is no climb. */
    @Test
    fun aFlatRideWhoseReceiverFlipsBetweenSeaLevelAndEllipsoidClimbsNothing() {
        val fixes = (0L..119L).map {
            val msl = (it / 20) % 2 == 0L
            fixAt(it, east(origin, it * 10.0), altitude = if (msl) 20.0 else 72.0).copy(altitudeIsMsl = msl)
        }

        val stats = Elevation.of(fixes)

        assertEquals(0.0, stats.gainMeters!!, 1e-9)
        assertEquals(20.0, stats.maxMeters!!, 1e-6)
    }
}
