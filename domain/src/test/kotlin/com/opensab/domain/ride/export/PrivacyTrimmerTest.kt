package com.opensab.domain.ride.export

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.east
import com.opensab.domain.ride.fixAt
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.metrics.GapBefore
import com.opensab.domain.ride.metrics.RecordedTrack
import com.opensab.domain.settings.PrivateZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Golden vector G9. */
class PrivacyTrimmerTest {

    private val origin = LatLon(42.5, -8.8)
    private val fixes = (0..10).map { fixAt(it.toLong() * 10, east(origin, it * 120.0)) }

    private fun indices(track: ExportableTrack) =
        track.segments.map { segment -> segment.map { fixes.indexOf(it) } }

    @Test
    fun trimmingThreeHundredMetresKeepsIndicesThreeToSeven() {
        val track = PrivacyTrimmer.trim(listOf(RecordedTrack(fixes)), trimMeters = 300, zones = emptyList())

        assertEquals(listOf(listOf(3, 4, 5, 6, 7)), indices(track))
    }

    @Test
    fun aPrivateZoneSplitsTheSegmentInTwo() {
        val zone = PrivateZone(fixes[5].latitude, fixes[5].longitude, radiusMeters = 100)

        val track = PrivacyTrimmer.trim(listOf(RecordedTrack(fixes)), trimMeters = 300, zones = listOf(zone))

        assertEquals(listOf(listOf(3, 4), listOf(6, 7)), indices(track))
    }

    @Test
    fun theDefaultSettingsExportAllElevenFixes() {
        val track = PrivacyTrimmer.trim(listOf(RecordedTrack(fixes)), trimMeters = 0, zones = emptyList())

        assertEquals(listOf((0..10).toList()), indices(track))
    }

    @Test
    fun eachSegmentIsTrimmedAtItsOwnEnds() {
        val track = PrivacyTrimmer.trim(listOf(RecordedTrack(fixes), RecordedTrack(fixes)), trimMeters = 300, zones = emptyList())

        assertEquals(listOf(listOf(3, 4, 5, 6, 7), listOf(3, 4, 5, 6, 7)), indices(track))
    }

    @Test
    fun aSegmentLeftEmptyIsDropped() {
        val short = fixes.take(2)

        assertEquals(emptyList<List<Int>>(), indices(PrivacyTrimmer.trim(listOf(RecordedTrack(short)), 300, emptyList())))
        assertEquals(T0, fixes.first().timeMillis)
    }

    /** Twenty fixes 100 m apart, paused after the first [at]. */
    private fun paused(vararg at: Int) = RecordedTrack(
        (0 until 20).map { fixAt(it.toLong() * 10, east(origin, it * 100.0)) },
        at.map { RideEvent.Marker(T0, null, null, MarkerKind.RIDER_PAUSED, fixIndex = it) },
    )

    private fun shape(track: RecordedTrack, vararg more: RecordedTrack, trim: Int = 0, zones: List<PrivateZone> = emptyList()) =
        PrivacyTrimmer.trim(listOf(track) + more, trim, zones).pieces.map { piece -> piece.gap to piece.fixes.map { track.fixes.indexOf(it) } }

    private fun hiding(track: RecordedTrack, index: Int, radius: Int = 150) =
        listOf(PrivateZone(track.fixes[index].latitude, track.fixes[index].longitude, radiusMeters = radius))

    @Test
    fun trimmingOpensNoGapAroundAPause() {
        assertEquals(
            listOf(GapBefore.NONE to (3..9).toList(), GapBefore.PAUSE to (10..16).toList()),
            shape(paused(10), trim = 250),
        )
    }

    @Test
    fun aPauseCutsWithNoTrimAndNoZones() {
        assertEquals(listOf(GapBefore.NONE to (0..9).toList(), GapBefore.PAUSE to (10..19).toList()), shape(paused(10)))
    }

    @Test
    fun aPauseInsideAHiddenZoneIsStillAPause() {
        val track = paused(10)

        assertEquals(
            listOf(GapBefore.NONE to (0..8).toList(), GapBefore.PAUSE to (12..19).toList()),
            shape(track, zones = hiding(track, 10)),
        )
    }

    @Test
    fun aHiddenZoneAloneIsNoPause() {
        val track = paused()

        assertEquals(
            listOf(GapBefore.NONE to (0..8).toList(), GapBefore.IGNITION_OFF to (12..19).toList()),
            shape(track, zones = hiding(track, 10)),
        )
    }

    @Test
    fun whatComesFirstHasNoGapThoughThePauseWasHidden() {
        assertEquals(listOf(GapBefore.NONE to (3..16).toList()), shape(paused(2), trim = 250))
    }

    @Test
    fun aSegmentEndedInAPauseIsAPauseFromTheNext() {
        val track = paused(20)

        assertEquals(listOf(GapBefore.NONE, GapBefore.PAUSE), shape(track, paused(), trim = 250).map { it.first })
        assertEquals(listOf(GapBefore.NONE, GapBefore.IGNITION_OFF), shape(paused(), paused(), trim = 250).map { it.first })
    }

    @Test
    fun theTrimMayLeaveASingleFix() {
        assertEquals(listOf(GapBefore.NONE to listOf(9), GapBefore.PAUSE to listOf(10)), shape(paused(10), trim = 850))
    }

    /** Out and back past the start: the fixes near it are dropped and the line does not cross them. */
    @Test
    fun comingBackPastTheStartSplitsTheSegmentInsteadOfJoiningAcrossIt() {
        val outAndBack = (0..10).map { fixAt(it.toLong() * 10, east(origin, it * 120.0)) } +
            (1..20).map { fixAt(100L + it * 10, east(origin, 1_200.0 - it * 120.0)) }

        val track = PrivacyTrimmer.trim(listOf(RecordedTrack(outAndBack)), trimMeters = 300, zones = emptyList())

        for (piece in track.segments) {
            piece.zipWithNext().forEach { (a, b) ->
                assertTrue(com.opensab.domain.geo.GeoMath.haversineMeters(a.position, b.position) < 200.0)
            }
        }
    }
}
