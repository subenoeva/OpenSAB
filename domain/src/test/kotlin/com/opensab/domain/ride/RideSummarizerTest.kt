package com.opensab.domain.ride

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.metrics.GapBefore
import com.opensab.domain.ride.metrics.Stop
import com.opensab.domain.ride.metrics.StopKind
import com.opensab.domain.ride.metrics.TrackPiece
import com.opensab.domain.ride.store.RideJson
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class RideSummarizerTest {

    @Test
    fun summariesThatCountedStationaryDriftAreRebuilt() {
        assertTrue(RideSummarizer.VERSION >= 5)
    }

    @Test
    fun goldenReferenceRideSummary() {
        val summary = RideSummarizer.summarize(listOf(referenceRide))!!

        assertEquals(RideSummarizer.VERSION, summary.summaryVersion)
        assertEquals(T0, summary.startMillis)
        assertEquals(T0 + 180_000, summary.endMillis)
        assertEquals(2_640.266, summary.distanceMeters, 0.01)
        assertEquals(180_000L, summary.durationMillis)
        assertEquals(180_000L, summary.movingMillis)
        assertEquals(14.668, summary.averageMovingSpeedMps!!, 0.001)
        assertEquals(14.668, summary.averageSpeedMps!!, 0.001)
        assertEquals(3, summary.splits.size)
    }

    @Test
    fun thePreviewDrawsTheRideFromStartToEnd() {
        val preview = RoutePreview.decode(RideSummarizer.summarize(listOf(referenceRide))!!.preview)

        assertEquals(42.5, preview.first().latitude, 1e-5)
        assertEquals(-8.8, preview.last().longitude, 1e-5)
    }

    @Test
    fun twoSegmentsAreOneRideWithTheIgnitionOffBetweenThem() {
        val first = referenceRide.take(2)
        val second = referenceRide.drop(2).map { it.copy(timeMillis = it.timeMillis + 600_000) }

        val summary = RideSummarizer.summarize(listOf(first, second))!!

        assertEquals(1_639.512, summary.distanceMeters, 0.01)
        assertEquals(120_000L, summary.durationMillis)
        assertEquals(T0 + 780_000, summary.endMillis)
        assertEquals(listOf(StopKind.IGNITION_OFF), summary.stops.map { it.kind })
        assertEquals(660_000L, summary.stops.single().durationMillis)
    }

    @Test
    fun withoutPausesTheSummaryIsTheOneOfBefore() {
        for ((name, segments) in listOf("one-segment" to listOf(referenceRide), "two-segments" to twoSegments, "hilly" to hilly)) {
            val before = RideJson.json.decodeFromString(RideSummary.serializer(), rideResource("summary-v5-$name.json"))
            val pieces = segments.mapIndexed { i, fixes -> TrackPiece(fixes, if (i == 0) GapBefore.NONE else GapBefore.IGNITION_OFF) }

            assertSame(name, before, RideSummarizer.summarize(segments)!!)
            assertSame("$name, in pieces", before, RideSummarizer.summarizePieces(pieces)!!)
        }
    }

    /** Whole numbers and lists to the letter; decimals to a hundredth, as another machine may round the last digit. */
    private fun assertSame(name: String, before: RideSummary, now: RideSummary) {
        fun RideSummary.decimals() = listOf(
            distanceMeters, averageMovingSpeedMps, averageSpeedMps, maxSpeedMps, elevation.gainMeters, elevation.lossMeters,
            elevation.minMeters, elevation.maxMeters, curves.curvinessDegreesPerKm, maxLeanRightDegrees, maxLeanLeftDegrees,
        ) + stops.flatMap { listOf(it.latitude, it.longitude) } + splits.flatMap { listOf(it.distanceMeters, it.elevationDeltaMeters) }

        fun RideSummary.exact() = listOf(
            summaryVersion, startMillis, endMillis, durationMillis, movingMillis, elevation.source, curves.left, curves.right, preview, weather,
        ) + stops.map { Triple(it.kind, it.startMillis, it.durationMillis) } + splits.map { Triple(it.index, it.durationMillis, it.endMillis) }

        assertEquals(name, before.exact(), now.exact())
        assertEquals(name, before.decimals().size, now.decimals().size)
        before.decimals().zip(now.decimals()).forEach { (old, new) ->
            if (old == null || new == null) assertEquals(name, old, new) else assertEquals(name, old, new, 0.01)
        }
        assertEquals(name, emptyList<Int>(), now.previewBreaks)
    }

    private val twoSegments = listOf(referenceRide.take(2), referenceRide.drop(2).map { it.copy(timeMillis = it.timeMillis + 600_000) })

    /** Bends and climbs in both segments; only the first one has a barometer. */
    private val hilly = listOf(0L, 1_000L).map { from ->
        (0 until 300).map { i ->
            val along = (from + i) * 15.0
            fixAt(
                from + i,
                GeoMath.offsetMeters(LatLon(42.5, -8.8), northMeters = 60 * sin(along / 200), eastMeters = along),
                speed = 15.0,
                bearing = 90 - 17 * cos(along / 200),
                altitude = 100 + 40 * sin(along / 900),
                pressure = if (from == 0L) 1_000 - 5 * sin(along / 900) else null,
            )
        }
    }

    @Test
    fun aPauseCountsInNoFigure() {
        val summary = RideSummarizer.summarizePieces(pausedRide())!!

        assertEquals(2_000.0, summary.distanceMeters, 5.0)
        assertEquals(200_000L, summary.durationMillis)
        assertEquals(200_000L, summary.movingMillis)
        assertEquals(10.0, summary.averageSpeedMps!!, 0.05)
        assertEquals(0.0, summary.elevation.gainMeters!!, 0.5)
        assertEquals(emptyList<Stop>(), summary.stops)
        assertEquals(2_000.0, summary.splits.sumOf { it.distanceMeters }, 5.0)
        assertEquals(0.0, summary.splits.sumOf { it.elevationDeltaMeters!! }, 0.5)
        assertEquals(T0, summary.startMillis)
        assertEquals(T0 + 800_000, summary.endMillis)
    }

    @Test
    fun tenMinutesStoppedInAPauseIsNoStop() {
        val at = LatLon(42.5, -8.8)
        val before = (0L..10L).map { fixAt(it, at, speed = 0.0) }
        val after = (610L..620L).map { fixAt(it, at, speed = 0.0) }

        val summary = RideSummarizer.summarizePieces(listOf(TrackPiece(before, GapBefore.NONE), TrackPiece(after, GapBefore.PAUSE)))!!

        assertEquals(emptyList<Stop>(), summary.stops)
        assertEquals(20_000L, summary.durationMillis)
    }

    @Test
    fun aTurnAcrossAPauseIsNeitherACurveNorALean() {
        val origin = LatLon(42.5, -8.8)
        val north = (0L..5L).map { fixAt(it, east(origin, it * 15.0), speed = 15.0, bearing = 0.0) }
        val turned = (6L..11L).map { fixAt(it, east(origin, it * 15.0), speed = 15.0, bearing = 40.0) }

        val summary = RideSummarizer.summarizePieces(listOf(TrackPiece(north, GapBefore.NONE), TrackPiece(turned, GapBefore.PAUSE)))!!

        assertEquals(0, summary.curves.left + summary.curves.right)
        assertNull(summary.maxLeanRightDegrees)
        assertEquals("ridden without the pause it is one", 1, RideSummarizer.summarize(listOf(north + turned))!!.curves.right)
    }

    @Test
    fun aPieceOfOneFixAddsNoDistanceNorTime() {
        val origin = LatLon(42.5, -8.8)
        val pieces = listOf(TrackPiece(listOf(fixAt(0, origin)), GapBefore.NONE), TrackPiece(listOf(fixAt(60, east(origin, 500.0))), GapBefore.PAUSE))

        val summary = RideSummarizer.summarizePieces(pieces)!!

        assertEquals(0.0, summary.distanceMeters, 0.0)
        assertEquals(0L, summary.durationMillis)
        assertEquals(emptyList<List<LatLon>>(), summary.previewLines())
    }

    @Test
    fun thePreviewLeavesTheGapOut() {
        val summary = RideSummarizer.summarizePieces(pausedRide())!!

        val lines = summary.previewLines()
        assertEquals(2, lines.size)
        assertEquals(1, summary.previewBreaks.size)
        for (line in lines) assertEquals(1_000.0, GeoMath.haversineMeters(line.first(), line.last()), 5.0)
    }

    @Test
    fun aRideWithoutFixesHasNoSummary() {
        assertNull(RideSummarizer.summarize(listOf(emptyList(), emptyList())))
    }

    @Test
    fun summariesWrittenBeforeTheClimbWasSmoothedByTimeAreRebuilt() {
        // Version 1 counted barometer swings at speed as climb (145 m on 5 km of flat coast).
        assertTrue(RideSummarizer.VERSION >= 2)
    }

    @Test
    fun summariesWhoseLeanWasPinnedToTheCeilingAreRebuilt() {
        // Version 2 clamped bearing glitches to 60 degrees and took them as the maximum lean.
        assertTrue(RideSummarizer.VERSION >= 3)
    }

    @Test
    fun summariesWhoseSplitsDoNotKnowWhenTheyEndedAreRebuilt() {
        // Version 3 splits had no end time, so the table could not mark the kilometre with a stop.
        assertTrue(RideSummarizer.VERSION >= 4)
    }
}
