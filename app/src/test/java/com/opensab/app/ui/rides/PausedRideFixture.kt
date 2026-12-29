package com.opensab.app.ui.rides

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.RideSummarizer
import com.opensab.domain.ride.metrics.RecordedTrack
import com.opensab.domain.ride.metrics.TrackPiece
import com.opensab.domain.ride.metrics.TrackPieces
import com.opensab.domain.ride.store.CloseKind
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.LoadedSegment
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.ride.store.SegmentDocument

/** Segments with no pause in them. */
internal fun pieces(segments: List<List<Fix>>): List<TrackPiece> = TrackPieces.of(segments.map { RecordedTrack(it) })

/** A ride of one segment, 101 fixes and 1 km east at 10 m/s on each side of a pause in which it moved 5 km more. */
internal object PausedRide {

    val origin = LatLon(42.5, -8.8)

    val fixes: List<Fix> = kilometre(fromSecond = 0, fromMeters = 0.0) + kilometre(fromSecond = 700, fromMeters = 6_000.0)

    val pause = RideEvent.Marker(FakeRideLibrary.START, null, null, MarkerKind.RIDER_PAUSED, fixIndex = 101)

    fun east(meters: Double): LatLon = GeoMath.offsetMeters(origin, northMeters = 0.0, eastMeters = meters)

    private fun kilometre(fromSecond: Long, fromMeters: Double) = (0..100).map {
        val at = east(fromMeters + it * 10.0)
        Fix(FakeRideLibrary.START + (fromSecond + it) * 1_000, at.latitude, at.longitude, speedMps = 10.0)
    }

    fun ride(id: String = "a", fixes: List<Fix> = this.fixes, events: List<RideEvent> = listOf(pause)): LoadedRide {
        val document = SegmentDocument("s-$id", startMillis = fixes.first().timeMillis, endMillis = fixes.last().timeMillis, closeKind = CloseKind.SESSION_CLOSED)
        val segment = LoadedSegment(document, fixes, events)
        return LoadedRide(
            RideDocument(id, segmentIds = listOf(document.id), summary = RideSummarizer.summarizePieces(TrackPieces.of(listOf(segment.track)), events)),
            listOf(segment),
        )
    }
}
