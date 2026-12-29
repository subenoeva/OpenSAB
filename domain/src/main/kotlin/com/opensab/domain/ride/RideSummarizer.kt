package com.opensab.domain.ride

import com.opensab.domain.ride.metrics.CurveStats
import com.opensab.domain.ride.metrics.Curves
import com.opensab.domain.ride.metrics.Distance
import com.opensab.domain.ride.metrics.Durations
import com.opensab.domain.ride.metrics.Elevation
import com.opensab.domain.ride.metrics.Lean
import com.opensab.domain.ride.metrics.RecordedTrack
import com.opensab.domain.ride.metrics.Speeds
import com.opensab.domain.ride.metrics.Splits
import com.opensab.domain.ride.metrics.Stops
import com.opensab.domain.ride.metrics.TrackPiece
import com.opensab.domain.ride.metrics.TrackPieces

/** Builds a [RideSummary] from the recorded pieces of a ride, in order. Pure. */
object RideSummarizer {

    /** Bump when any metric changes: older summaries are then rebuilt from their tracks. */
    const val VERSION = 5

    /** Segments with no pause in them. */
    fun summarize(segments: List<List<Fix>>, events: List<RideEvent> = emptyList()): RideSummary? =
        summarizePieces(TrackPieces.of(segments.map { RecordedTrack(it) }), events)

    /** No figure takes in what happened between two pieces: every sum is made piece by piece. */
    fun summarizePieces(pieces: List<TrackPiece>, events: List<RideEvent> = emptyList()): RideSummary? {
        val recorded = pieces.filter { it.fixes.isNotEmpty() }
        if (recorded.isEmpty()) return null
        val ridden = recorded.map { it.fixes }
        val all = ridden.flatten()

        val distance = Distance.rideMeters(ridden)
        val durations = ridden.map(Durations::of)
        val total = durations.sumOf { it.totalMillis }
        val moving = durations.sumOf { it.movingMillis }
        val curves = ridden.map(Curves::of)
        val lean = ridden.flatMap(Lean::series)
        val preview = RoutePreview.simplifyRuns(TrackPieces.betweenPauses(recorded).map { run -> run.flatMap { it.fixes }.map { it.position } })
        val curved = ridden.zip(curves).sumOf { (fixes, stats) -> stats.curvinessDegreesPerKm * Distance.meters(fixes) / 1_000.0 }

        return RideSummary(
            summaryVersion = VERSION,
            startMillis = all.first().timeMillis,
            endMillis = all.last().timeMillis,
            distanceMeters = distance,
            durationMillis = total,
            movingMillis = moving,
            averageMovingSpeedMps = Speeds.average(distance, moving),
            averageSpeedMps = Speeds.average(distance, total),
            maxSpeedMps = Speeds.robustMax(ridden.flatMap(Speeds::perFix)),
            elevation = Elevation.of(recorded),
            stops = (ridden.flatMap(Stops::detect) + Stops.betweenPieces(recorded)).sortedBy { it.startMillis },
            curves = CurveStats(
                left = curves.sumOf { it.left },
                right = curves.sumOf { it.right },
                curvinessDegreesPerKm = if (distance > 0) curved / (distance / 1_000.0) else 0.0,
            ),
            maxLeanRightDegrees = Lean.maxRight(lean),
            maxLeanLeftDegrees = Lean.maxLeft(lean),
            splits = Splits.of(recorded),
            preview = RoutePreview.encode(preview.points),
            weather = RideWeather.of(events),
            previewBreaks = preview.breaks,
        )
    }
}
