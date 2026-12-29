package com.opensab.app.ui.rides

import com.opensab.app.ui.rides.map.RideMapScenes
import com.opensab.app.ui.rides.map.SceneMarkerKind
import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.RoutePreview
import com.opensab.domain.ride.store.RideDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AllRidesMapPickerTest {

    private fun rideWithPreview(id: String): RideDocument {
        val loaded = FakeRideLibrary.ride(id, 0, "Costa")
        val preview = RoutePreview.encode(loaded.segments.single().fixes.map { it.position })
        return loaded.document.copy(summary = loaded.document.summary!!.copy(preview = preview))
    }

    @Test
    fun tappingNearARideSelectsItAndFarTapsReturnNull() {
        val rideA = rideWithPreview("a")
        val entries = AllRidesMapPicker.decode(listOf(rideA))
        val target = entries.single().lines.single()[1]

        assertEquals("a", AllRidesMapPicker.pick(LatLon(target.latitude + 0.0002, target.longitude), entries, maxMeters = 500.0)?.id)
        assertNull(AllRidesMapPicker.pick(LatLon(target.latitude + 2.0, target.longitude), entries, maxMeters = 500.0))
    }

    @Test
    fun selectingARidePromotesItToAHighlightedSegmentWithStartAndEndMarkers() {
        val rideA = rideWithPreview("a")
        val entries = AllRidesMapPicker.decode(listOf(rideA))
        val base = RideMapScenes.all(listOf(rideA))

        val highlighted = AllRidesMapPicker.sceneWithSelection(base, entries, "a")

        assertEquals(1, highlighted.segments.size)
        assertEquals(listOf(SceneMarkerKind.START, SceneMarkerKind.END), highlighted.markers.map { it.kind })
    }

    private fun entry(id: String, vararg points: LatLon) = AllRidesMapPicker.Entry(rideWithPreview(id).copy(id = id), listOf(points.toList()))

    @Test
    fun aTapOnTheLineBetweenTwoFarApartPointsSelectsTheRide() {
        // Two vertices 2.2 km apart; the tap falls on the line halfway, 1.1 km from either.
        val entries = listOf(entry("a", LatLon(42.0, -8.8), LatLon(42.02, -8.8)))

        assertEquals("a", AllRidesMapPicker.pick(LatLon(42.01, -8.8), entries, maxMeters = 30.0)?.id)
    }

    @Test
    fun aTapFartherThanTheToleranceSelectsNothing() {
        // About 80 m east of the line.
        val entries = listOf(entry("a", LatLon(42.0, -8.8), LatLon(42.02, -8.8)))

        assertNull(AllRidesMapPicker.pick(LatLon(42.01, -8.799), entries, maxMeters = 30.0))
        assertEquals("a", AllRidesMapPicker.pick(LatLon(42.01, -8.799), entries, maxMeters = 120.0)?.id)
    }

    @Test
    fun aPausedPreviewIsPickedOnItsOwnLines() {
        val ride = PausedRide.ride().document
        val entries = AllRidesMapPicker.decode(listOf(ride))

        assertNull("half way across the pause", AllRidesMapPicker.pick(PausedRide.east(3_500.0), entries, maxMeters = 100.0))
        assertEquals("a", AllRidesMapPicker.pick(PausedRide.east(500.0), entries, maxMeters = 100.0)?.id)
        assertEquals("a", AllRidesMapPicker.pick(PausedRide.east(6_500.0), entries, maxMeters = 100.0)?.id)

        val chosen = AllRidesMapPicker.sceneWithSelection(RideMapScenes.all(listOf(ride)), entries, "a")
        assertEquals(2, chosen.segments.size)
        assertEquals(listOf(0.0, 7_000.0), chosen.markers.map { Math.round(GeoMath.haversineMeters(PausedRide.origin, it.position) / 10) * 10.0 })
    }

    @Test
    fun theClosestOfTwoRidesWins() {
        val entries = listOf(
            entry("west", LatLon(42.0, -8.8010), LatLon(42.02, -8.8010)),
            entry("east", LatLon(42.0, -8.7995), LatLon(42.02, -8.7995)),
        )

        assertEquals("east", AllRidesMapPicker.pick(LatLon(42.01, -8.8), entries, maxMeters = 200.0)?.id)
    }
}
