package com.opensab.domain.ride.metrics

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MotionDetector
import com.opensab.domain.ride.MotionState
import kotlinx.serialization.Serializable

enum class StopKind { STOPPED, IGNITION_OFF }

@Serializable
data class Stop(
    val kind: StopKind,
    val latitude: Double,
    val longitude: Double,
    val startMillis: Long,
    val durationMillis: Long,
) {
    override fun toString(): String = "Stop(kind=$kind, startMillis=$startMillis, durationMillis=$durationMillis)"
}

object Stops {

    const val MIN_DURATION_MILLIS = 120_000L
    const val RADIUS_METERS = 50.0

    /** Runs of stopped fixes that stay within [RADIUS_METERS] of their first one for at least [MIN_DURATION_MILLIS]. */
    fun detect(fixes: List<Fix>): List<Stop> {
        val detector = MotionDetector()
        val stops = mutableListOf<Stop>()
        var run = mutableListOf<Fix>()
        for (fix in fixes) {
            val stopped = detector.update(fix) == MotionState.STOPPED
            val inside = run.isNotEmpty() && GeoMath.haversineMeters(run.first().position, fix.position) <= RADIUS_METERS
            if (stopped && (run.isEmpty() || inside)) {
                run.add(fix)
                continue
            }
            close(run)?.let(stops::add)
            run = if (stopped) mutableListOf(fix) else mutableListOf()
        }
        close(run)?.let(stops::add)
        return stops
    }

    /** The ignition was off from the last fix of one segment to the first of the next. */
    fun betweenSegments(segments: List<List<Fix>>): List<Stop> = betweenPieces(TrackPieces.of(segments.map { RecordedTrack(it) }))

    /** Only where the ignition was off: a pause is no stop. */
    fun betweenPieces(pieces: List<TrackPiece>): List<Stop> =
        pieces.filter { it.fixes.isNotEmpty() }.zipWithNext().filter { (_, next) -> next.gap == GapBefore.IGNITION_OFF }.map { (previous, next) ->
            val at = previous.fixes.last()
            Stop(StopKind.IGNITION_OFF, at.latitude, at.longitude, at.timeMillis, next.fixes.first().timeMillis - at.timeMillis)
        }

    private fun close(run: List<Fix>): Stop? {
        if (run.size < 2) return null
        val duration = run.last().timeMillis - run.first().timeMillis
        if (duration < MIN_DURATION_MILLIS) return null
        return Stop(
            StopKind.STOPPED,
            run.map { it.latitude }.average(),
            run.map { it.longitude }.average(),
            run.first().timeMillis,
            duration,
        )
    }
}
