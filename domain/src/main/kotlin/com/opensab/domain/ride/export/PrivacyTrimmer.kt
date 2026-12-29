package com.opensab.domain.ride.export

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.metrics.GapBefore
import com.opensab.domain.ride.metrics.RecordedTrack
import com.opensab.domain.ride.metrics.TrackPiece
import com.opensab.domain.settings.PrivateZone

/**
 * A track that has been through [PrivacyTrimmer]. Its constructor is internal so a writer cannot be
 * handed raw fixes: every export passes the trim, even at 0 m with no zones.
 */
class ExportableTrack internal constructor(val pieces: List<TrackPiece>) {
    val segments: List<List<Fix>> get() = pieces.map { it.fixes }
    val fixes: List<Fix> get() = segments.flatten()
}

object PrivacyTrimmer {

    /**
     * Drops the fixes closer than [trimMeters] in a straight line to the first or the last fix of
     * their segment, and those inside any [zones]. Every run of dropped fixes splits the segment, so
     * no line is drawn across a hidden circle; a piece left empty is dropped.
     *
     * The trim is measured on the whole segment and only then is it split at its pauses: by piece, each
     * pause would open a hole around itself. A pause among hidden fixes is still a pause for what follows.
     */
    fun trim(segments: List<RecordedTrack>, trimMeters: Int, zones: List<PrivateZone>): ExportableTrack {
        val trim = trimMeters.coerceAtLeast(0).toDouble()
        val out = mutableListOf<TrackPiece>()
        var piece = mutableListOf<Fix>()
        var gap = GapBefore.NONE

        fun close() {
            if (piece.isEmpty()) return
            out += TrackPiece(piece, gap)
            gap = GapBefore.IGNITION_OFF
            piece = mutableListOf()
        }

        fun pause() {
            close()
            if (out.isNotEmpty()) gap = GapBefore.PAUSE
        }

        for (track in segments) {
            val segment = track.fixes
            if (segment.isEmpty()) continue
            val pauses = track.pauseIndexes.toSet()
            val first = segment.first().position
            val last = segment.last().position
            segment.forEachIndexed { index, fix ->
                if (index in pauses) pause()
                val nearEnd = trim > 0 &&
                    (GeoMath.haversineMeters(first, fix.position) < trim || GeoMath.haversineMeters(last, fix.position) < trim)
                val inZone = zones.any { zone ->
                    GeoMath.haversineMeters(LatLon(zone.latitude, zone.longitude), fix.position) <= zone.radiusMeters
                }
                if (inZone || nearEnd) close() else piece += fix
            }
            if (segment.size in pauses) pause() else close()
        }
        return ExportableTrack(out)
    }
}
