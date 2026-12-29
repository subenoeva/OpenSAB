package com.opensab.domain.ride.metrics

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import org.junit.Assert.assertEquals
import org.junit.Test

class TrackPiecesTest {

    private val origin = LatLon(42.5, -8.8)
    private var markerMillis = T0

    private fun cuts(count: Int, vararg indexes: Int, resumed: Boolean = false) = RecordedTrack(
        (0 until count).map { fixAt(it.toLong(), east(origin, it * 10.0)) },
        indexes.map { RideEvent.Marker(markerMillis, null, null, MarkerKind.RIDER_PAUSED, fixIndex = it) } +
            if (resumed) listOf(RideEvent.Marker(markerMillis + 1, null, null, MarkerKind.RIDER_RESUMED)) else emptyList(),
    )

    private fun shape(vararg segments: RecordedTrack) = TrackPieces.of(segments.toList()).map { "${it.fixes.size} ${it.gap}" }

    @Test
    fun withoutPausesASegmentIsOnePiece() = assertEquals(listOf("5 NONE"), shape(cuts(5)))

    @Test
    fun withoutPausesSegmentsAreIgnitionOffApart() = assertEquals(listOf("5 NONE", "3 IGNITION_OFF"), shape(cuts(5), cuts(3)))

    @Test
    fun aPauseSplitsTheSegment() = assertEquals(listOf("2 NONE", "3 PAUSE"), shape(cuts(5, 2)))

    @Test
    fun noFixIsLostOrMovedByTheCut() {
        val track = cuts(5, 4, 2)

        assertEquals(track.fixes, TrackPieces.of(listOf(track)).flatMap { it.fixes })
        assertEquals(listOf(2, 4), track.pauseIndexes)
    }

    @Test
    fun repeatedPausesCutOnce() = assertEquals(listOf("2 NONE", "3 PAUSE"), shape(cuts(5, 2, 2)))

    @Test
    fun aPauseBeforeTheFirstFixCutsNothing() = assertEquals(listOf("5 NONE"), shape(cuts(5, 0)))

    @Test
    fun aNegativeIndexIsIgnored() = assertEquals(listOf("5 NONE"), shape(cuts(5, -3)))

    @Test
    fun aPauseAtTheEndTurnsTheNextGapIntoAPause() = assertEquals(listOf("5 NONE", "3 PAUSE"), shape(cuts(5, 5), cuts(3)))

    @Test
    fun anIndexPastTheEndCountsAsTheEnd() = assertEquals(listOf("5 NONE", "3 PAUSE"), shape(cuts(5, 99), cuts(3)))

    @Test
    fun resumingWithoutAFixIsStillAPause() = assertEquals(listOf("5 NONE", "3 PAUSE"), shape(cuts(5, 5, resumed = true), cuts(3)))

    @Test
    fun oneFixAfterResumingMakesTheNextGapIgnitionOff() =
        assertEquals(listOf("5 NONE", "1 PAUSE", "3 IGNITION_OFF"), shape(cuts(6, 5, resumed = true), cuts(3)))

    @Test
    fun anEmptySegmentIsDropped() = assertEquals(listOf("3 NONE"), shape(cuts(0), cuts(3)))

    @Test
    fun anEmptySegmentDoesNotHideThePauseBeforeIt() = assertEquals(listOf("5 NONE", "3 PAUSE"), shape(cuts(5, 5), cuts(0), cuts(3)))

    @Test
    fun onlyAPauseCuts() {
        val bookmark = RideEvent.Marker(T0, null, null, MarkerKind.RIDER_BOOKMARK, fixIndex = 2)
        val withoutIndex = RideEvent.Marker(T0, null, null, MarkerKind.RIDER_PAUSED)

        assertEquals(listOf("5 NONE"), shape(cuts(5).copy(events = listOf(bookmark, withoutIndex))))
    }

    @Test
    fun thePhoneClockDoesNotMatter() {
        markerMillis = T0 + 5 * 3_600_000L

        aPauseSplitsTheSegment()
        repeatedPausesCutOnce()
        aPauseBeforeTheFirstFixCutsNothing()
        aPauseAtTheEndTurnsTheNextGapIntoAPause()
        anIndexPastTheEndCountsAsTheEnd()
        resumingWithoutAFixIsStillAPause()
        oneFixAfterResumingMakesTheNextGapIgnitionOff()
    }
}
