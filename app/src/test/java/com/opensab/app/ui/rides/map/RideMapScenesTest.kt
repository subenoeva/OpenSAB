package com.opensab.app.ui.rides.map

import com.opensab.app.ui.rides.PausedRide
import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.RideSummary
import com.opensab.domain.ride.RoutePreview
import com.opensab.domain.ride.metrics.Stop
import com.opensab.domain.ride.metrics.StopKind
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.LoadedSegment
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.SegmentDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RideMapScenesTest {

    private val t0 = 1_781_429_400_000L

    /** The four fixes of golden vector G1, with speeds 10, 20, 30, 15 m/s. */
    private val g1 = listOf(
        Fix(t0, 42.5000, -8.8000, altitudeMeters = 10.0, speedMps = 10.0),
        Fix(t0 + 60_000, 42.5090, -8.8000, altitudeMeters = 30.0, speedMps = 20.0),
        Fix(t0 + 120_000, 42.5090, -8.7878, altitudeMeters = 20.0, speedMps = 30.0),
        Fix(t0 + 180_000, 42.5180, -8.7878, altitudeMeters = 25.0, speedMps = 15.0),
    )

    private fun ride(vararg segments: List<Fix>) = LoadedRide(
        RideDocument("r", segmentIds = segments.indices.map { "s$it" }),
        segments.mapIndexed { i, fixes ->
            LoadedSegment(SegmentDocument("s$i", startMillis = fixes.first().timeMillis, endMillis = fixes.last().timeMillis, closeKind = CloseKind.SESSION_CLOSED), fixes, emptyList())
        },
    )

    @Test
    fun theG1RideIsOneSegmentColouredBySpeedWithStartEndAndBounds() {
        val scene = RideMapScenes.detail(ride(g1), RideColoring.SPEED, cursor = null, stops = emptyList())

        assertEquals(1, scene.segments.size)
        assertEquals(g1.map { it.position }, scene.segments.single().points)
        assertEquals(listOf(0f, 0.5f, 1f, 0.25f), scene.segments.single().ramp)
        assertEquals(SceneMarker(SceneMarkerKind.START, g1.first().position), scene.markers.first { it.kind == SceneMarkerKind.START })
        assertEquals(SceneMarker(SceneMarkerKind.END, g1.last().position), scene.markers.first { it.kind == SceneMarkerKind.END })
        assertEquals(SceneBounds(42.5, -8.8, 42.518, -8.7878), scene.bounds)
    }

    @Test
    fun colouringByAltitudeUsesTheAltitudeRange() {
        val scene = RideMapScenes.detail(ride(g1), RideColoring.ALTITUDE, cursor = null, stops = emptyList())

        assertEquals(listOf(0f, 1f, 0.5f, 0.75f), scene.segments.single().ramp)
    }

    @Test
    fun theChartCursorIsAMarkerOfTheScene() {
        val scene = RideMapScenes.detail(ride(g1.take(2), g1.drop(2)), RideColoring.SPEED, cursor = 2, stops = emptyList())

        assertEquals(2, scene.segments.size)
        assertEquals(SceneMarker(SceneMarkerKind.CURSOR, g1[2].position), scene.markers.single { it.kind == SceneMarkerKind.CURSOR })
    }

    @Test
    fun stopsAreMarkers() {
        val stop = Stop(StopKind.STOPPED, 42.509, -8.8, t0, 150_000)

        val scene = RideMapScenes.detail(ride(g1), RideColoring.SPEED, cursor = null, stops = listOf(stop))

        assertTrue(SceneMarker(SceneMarkerKind.STOP, LatLon(42.509, -8.8)) in scene.markers)
    }

    @Test
    fun allMyRidesIsOnePreviewPerRide() {
        val preview = RoutePreview.encode(g1.map { it.position })
        val rides = listOf("a", "b", "c").map { RideDocument(it, summary = RideSummary(1, t0, t0, 0.0, 0, 0, preview = preview)) }

        val scene = RideMapScenes.all(rides + RideDocument("none"))

        assertEquals(3, scene.previews.size)
        assertEquals(SceneBounds(42.5, -8.8, 42.518, -8.7878), scene.bounds)
    }

    @Test
    fun theRampColoursAreSharedByEveryLayer() {
        assertEquals(RideRamp.STOPS.first().second, RideRamp.colorAt(0f))
        assertEquals(RideRamp.STOPS.last().second, RideRamp.colorAt(1f))
    }

    @Test
    fun startAndEndAreDrawnOverAStopAtTheSamePlace() {
        val stopAtStart = Stop(StopKind.STOPPED, g1.first().latitude, g1.first().longitude, t0, 150_000)

        val kinds = RideMapScenes.detail(ride(g1), RideColoring.SPEED, cursor = 1, stops = listOf(stopAtStart)).markers.map { it.kind }

        assertEquals(listOf(SceneMarkerKind.STOP, SceneMarkerKind.START, SceneMarkerKind.END, SceneMarkerKind.CURSOR), kinds)
    }

    @Test
    fun theLeanOfAFixStaysOnItsFixAfterASlowStretch() {
        // Fast and straight, slow, then fast turning ten degrees a second: the lean is at the end.
        val fixes = listOf(
            Fix(t0, 42.5, -8.8, speedMps = 20.0, bearingDegrees = 90.0),
            Fix(t0 + 1_000, 42.5, -8.7998, speedMps = 2.0, bearingDegrees = 90.0),
            Fix(t0 + 2_000, 42.5, -8.79978, speedMps = 2.0, bearingDegrees = 90.0),
            Fix(t0 + 3_000, 42.5, -8.79954, speedMps = 20.0, bearingDegrees = 90.0),
            Fix(t0 + 4_000, 42.5, -8.7993, speedMps = 20.0, bearingDegrees = 100.0),
        )

        val lean = RideMapScenes.values(fixes, RideColoring.LEAN)

        assertEquals(fixes.size, lean.size)
        assertEquals(0.0, lean[3], 1e-9)
        assertEquals(19.59, lean[4], 0.01)
    }

    @Test
    fun aDetailSceneCarriesItsTimesAndCanBeReplayed() {
        val scene = RideMapScenes.detail(ride(g1), RideColoring.SPEED, cursor = null, stops = emptyList())

        assertTrue(scene.replayable)
    }

    private fun marker(kind: MarkerKind, at: LatLon?, fixIndex: Int? = null) = RideEvent.Marker(t0, at?.latitude, at?.longitude, kind, fixIndex)

    /** One segment of [sizes] fixes, paused between one and the next. */
    private fun sceneOf(vararg sizes: Int): RideMapScene {
        val fixes = PausedRide.fixes.take(sizes.sum())
        val pauses = sizes.runningFold(0, Int::plus).drop(1).dropLast(1).map { marker(MarkerKind.RIDER_PAUSED, null, fixIndex = it) }
        return RideMapScenes.detail(PausedRide.ride(fixes = fixes, events = pauses), RideColoring.SPEED, cursor = null, stops = emptyList())
    }

    @Test
    fun aPauseIsNotDrawn() {
        val scene = RideMapScenes.detail(PausedRide.ride(), RideColoring.SPEED, cursor = 101, stops = emptyList())

        assertEquals(listOf(101, 101), scene.segments.map { it.points.size })
        assertEquals(PausedRide.fixes.map { it.position }, scene.segments.flatMap { it.points })
        assertEquals(RideMapScenes.bounds(PausedRide.fixes.map { it.position }), scene.bounds)
        assertEquals(PausedRide.fixes[101].position, scene.markers.single { it.kind == SceneMarkerKind.CURSOR }.position)
    }

    @Test
    fun aPieceOfOneFixIsInTheSceneButHasNoLine() {
        val scene = sceneOf(1, 3, 1)

        assertEquals(listOf(1, 3, 1), scene.segments.map { it.points.size })
        assertEquals(listOf(3), scene.lines.map { it.points.size })
        assertEquals(RideMapScenes.bounds(PausedRide.fixes.take(5).map { it.position }), scene.bounds)
    }

    @Test
    fun aRideOfSingleFixesCannotBeReplayed() {
        assertFalse(sceneOf(1, 1).replayable)
        assertTrue(sceneOf(1, 2).replayable)
    }

    @Test
    fun aBookmarkIsPinnedOverTheStart() {
        val start = PausedRide.fixes.first().position
        val ride = PausedRide.ride(events = listOf(marker(MarkerKind.RIDER_BOOKMARK, start), marker(MarkerKind.CALL_INCOMING, start)))
        val stop = Stop(StopKind.STOPPED, start.latitude, start.longitude, t0, 150_000)

        val markers = RideMapScenes.detail(ride, RideColoring.SPEED, cursor = 0, stops = listOf(stop)).markers

        assertEquals(
            listOf(SceneMarkerKind.STOP, SceneMarkerKind.START, SceneMarkerKind.END, SceneMarkerKind.BOOKMARK, SceneMarkerKind.CURSOR),
            markers.map { it.kind },
        )
        assertEquals(start, markers.single { it.kind == SceneMarkerKind.BOOKMARK }.position)
    }

    @Test
    fun aBookmarkWithoutAPlaceIsNotPinned() {
        val ride = PausedRide.ride(events = listOf(marker(MarkerKind.RIDER_BOOKMARK, null)))

        assertFalse(RideMapScenes.detail(ride, RideColoring.SPEED, cursor = null, stops = emptyList()).markers.any { it.kind == SceneMarkerKind.BOOKMARK })
    }

    @Test
    fun allMyRidesLeavesThePausesOut() {
        val scene = RideMapScenes.all(listOf(PausedRide.ride().document))

        assertEquals(2, scene.previews.size)
        assertTrue(scene.previews.all { GeoMath.haversineMeters(it.first(), it.last()) < 1_010.0 })
    }

    @Test
    fun previewLinesAndUntimedSegmentsCannotBeReplayed() {
        val line = g1.map { it.position }

        assertFalse(RideMapScene(previews = listOf(line)).replayable)
        assertFalse(RideMapScene(segments = listOf(SceneSegment(line, line.map { 0.5f }))).replayable)
    }
}
