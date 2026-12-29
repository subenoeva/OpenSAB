package com.opensab.domain.ride.metrics

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import org.junit.Assert.assertEquals
import org.junit.Test

class StopsTest {

    private val origin = LatLon(42.5, -8.8)

    private fun standing(fromSecond: Long, seconds: Long, at: LatLon) =
        (fromSecond..fromSecond + seconds).map { fixAt(it, east(at, (it % 4) * 5.0), speed = 0.0) }

    @Test
    fun goldenOneHundredFiftySecondsStandingIsAStop() {
        val stops = Stops.detect(standing(0, 150, origin))

        assertEquals(1, stops.size)
        assertEquals(StopKind.STOPPED, stops.single().kind)
        assertEquals(T0, stops.single().startMillis)
        assertEquals(150_000L, stops.single().durationMillis)
    }

    @Test
    fun goldenOneHundredSecondsStandingIsNotAStop() {
        assertEquals(emptyList<Stop>(), Stops.detect(standing(0, 100, origin)))
    }

    @Test
    fun aStopThatLeavesFiftyMetresIsSplit() {
        val fixes = standing(0, 129, origin) + standing(130, 129, east(origin, 100.0))

        val stops = Stops.detect(fixes)

        assertEquals(listOf(T0, T0 + 130_000), stops.map { it.startMillis })
    }

    @Test
    fun ridingIsNoStop() {
        val fixes = (0L..300L).map { fixAt(it, east(origin, it * 10.0), speed = 10.0) }

        assertEquals(emptyList<Stop>(), Stops.detect(fixes))
    }

    @Test
    fun aSegmentEndedInAPauseLeavesNoIgnitionStop() {
        fun piece(second: Long, gap: GapBefore) = TrackPiece(listOf(fixAt(second, origin), fixAt(second + 10, east(origin, 100.0))), gap)

        val stops = Stops.betweenPieces(listOf(piece(0, GapBefore.NONE), piece(500, GapBefore.PAUSE), piece(900, GapBefore.IGNITION_OFF)))

        assertEquals(listOf(T0 + 510_000), stops.map { it.startMillis })
        assertEquals(StopKind.IGNITION_OFF, stops.single().kind)
    }

    @Test
    fun theTimeBetweenSegmentsIsAnIgnitionOffStop() {
        val first = listOf(fixAt(0, origin), fixAt(60, east(origin, 500.0)))
        val second = listOf(fixAt(780, east(origin, 520.0)), fixAt(840, east(origin, 1_000.0)))

        val stop = Stops.betweenSegments(listOf(first, second)).single()

        assertEquals(StopKind.IGNITION_OFF, stop.kind)
        assertEquals(T0 + 60_000, stop.startMillis)
        assertEquals(720_000L, stop.durationMillis)
    }
}
