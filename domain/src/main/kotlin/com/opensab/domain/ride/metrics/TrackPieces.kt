package com.opensab.domain.ride.metrics

import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MarkerKind
import com.opensab.domain.ride.RideEvent

/** What separates a piece from the one before it. */
enum class GapBefore { NONE, IGNITION_OFF, PAUSE }

/** Fixes recorded without interruption. One fix is a valid piece: it only has no line. */
data class TrackPiece(val fixes: List<Fix>, val gap: GapBefore) {
    override fun toString(): String = "TrackPiece(fixes=${fixes.size}, gap=$gap)"
}

/** A segment as it is on disk. */
data class RecordedTrack(val fixes: List<Fix>, val events: List<RideEvent> = emptyList()) {

    /** Where the rider paused, as the index of the fix that follows. Sorted, distinct, at least 1 and at most `fixes.size`. */
    val pauseIndexes: List<Int>
        get() = events.asSequence()
            .filterIsInstance<RideEvent.Marker>()
            .filter { it.kind == MarkerKind.RIDER_PAUSED }
            .mapNotNull { it.fixIndex?.coerceAtMost(fixes.size) }
            .filter { it > 0 }
            .distinct().sorted().toList()

    override fun toString(): String = "RecordedTrack(fixes=${fixes.size}, events=${events.size})"
}

/**
 * The only place that reads a pause. It is an index and not an instant because the marker carries the
 * phone's clock and the fix the satellite's, and comparing them is not reliable.
 */
object TrackPieces {

    /**
     * A segment that got no fix after its last pause makes the gap to the next one a pause, resumed or
     * not: its last fix is from before the pause, so an ignition-off stop would count the pause in.
     */
    fun of(segments: List<RecordedTrack>): List<TrackPiece> {
        val pieces = mutableListOf<TrackPiece>()
        var gap = GapBefore.NONE
        for (segment in segments) {
            val size = segment.fixes.size
            if (size == 0) continue
            val pauses = segment.pauseIndexes
            var from = 0
            for (to in pauses.filter { it < size } + size) {
                pieces += TrackPiece(segment.fixes.subList(from, to), gap)
                gap = GapBefore.PAUSE
                from = to
            }
            if (pauses.lastOrNull() != size) gap = GapBefore.IGNITION_OFF
        }
        return pieces
    }

    /** [pieces] in groups that only an ignition-off parts: what is smoothed or drawn in one go. */
    fun betweenPauses(pieces: List<TrackPiece>): List<List<TrackPiece>> {
        val runs = mutableListOf<MutableList<TrackPiece>>()
        for (piece in pieces) {
            if (runs.isEmpty() || piece.gap == GapBefore.PAUSE) runs += mutableListOf(piece) else runs.last() += piece
        }
        return runs
    }
}
