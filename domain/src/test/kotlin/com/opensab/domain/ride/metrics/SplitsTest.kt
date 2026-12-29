package com.opensab.domain.ride.metrics

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SplitsTest {

    private val origin = LatLon(42.5, -8.8)

    private fun straight(meters: Int, altitude: ((Int) -> Double)? = null) =
        (0..meters / 10).map { i -> fixAt(i.toLong(), east(origin, i * 10.0), speed = 10.0, altitude = altitude?.invoke(i)) }

    @Test
    fun twoAndAHalfKilometresAreTwoFullSplitsAndAHalfOne() {
        val splits = Splits.of(listOf(straight(2_500)))

        assertEquals(listOf(1, 2, 3), splits.map { it.index })
        assertEquals(listOf(1_000.0, 1_000.0, 500.0), splits.map { Math.round(it.distanceMeters).toDouble() })
        assertEquals(listOf(100_000L, 100_000L, 50_000L), splits.map { Math.round(it.durationMillis / 1_000.0) * 1_000 })
    }

    @Test
    fun aSplitKnowsTheMomentItEnded() {
        val fixes = straight(2_500)
        val start = fixes.first().timeMillis

        val ends = Splits.of(listOf(fixes)).map { Math.round((it.endMillis - start) / 1_000.0) }

        assertEquals(listOf(100L, 200L, 250L), ends)
    }

    @Test
    fun aSplitCarriesItsElevationChange() {
        val splits = Splits.of(listOf(straight(2_000) { i -> i * 0.5 }))

        assertEquals(50.0, splits[0].elevationDeltaMeters!!, 0.01)
        assertEquals(50.0, splits[1].elevationDeltaMeters!!, 0.01)
    }

    @Test
    fun withoutAltitudeASplitHasNoElevation() {
        assertNull(Splits.of(listOf(straight(1_500))).first().elevationDeltaMeters)
    }

    @Test
    fun whatWasClimbedInAPauseIsInNoSplit() {
        val first = straight(500) { it * 0.1 }
        val second = straight(800) { 300 + it * 0.1 }.map { it.copy(timeMillis = it.timeMillis + 3_600_000) }

        val splits = Splits.of(listOf(TrackPiece(first, GapBefore.NONE), TrackPiece(second, GapBefore.PAUSE)))

        assertEquals(10.0, splits[0].elevationDeltaMeters!!, 0.05)
        assertEquals(3.0, splits[1].elevationDeltaMeters!!, 0.05)
        assertEquals(130_000.0, splits.sumOf { it.durationMillis }.toDouble(), 1.0)
    }

    @Test
    fun theTimeWithTheIgnitionOffIsNotInAnySplit() {
        val first = straight(500)
        val second = straight(500).map { it.copy(timeMillis = it.timeMillis + 3_600_000) }

        val split = Splits.of(listOf(first, second)).single()

        assertEquals(1_000.0, split.distanceMeters, 0.01)
        assertEquals(100_000.0, split.durationMillis.toDouble(), 1.0)
    }
}
