package com.opensab.app.ui.rides

import com.opensab.app.ui.rides.map.RideColoring
import com.opensab.app.ui.rides.map.RideMapScenes
import com.opensab.domain.geo.GeoMath
import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.metrics.Elevation
import com.opensab.domain.ride.metrics.Lean
import com.opensab.domain.ride.metrics.TrackPiece
import kotlin.math.abs

enum class HighlightKind {
    MAX_SPEED,
    MAX_ALTITUDE,
    MAX_LEAN_LEFT,
    MAX_LEAN_RIGHT,
}

/** A standout moment along the ride: tapping its chip moves the cursor and frames the point on the map. */
data class RideHighlight(
    val kind: HighlightKind,
    val distanceMeters: Double,
    val position: LatLon,
    val value: Double,
)

/**
 * Picks up to four standout points on a ride (top speed, highest point, deepest sustained left and
 * right lean), using the same series as the charts and summary so the numbers agree.
 */
object RideHighlights {

    private const val MIN_LEAN_DEGREES = 5.0

    fun of(pieces: List<TrackPiece>, maxSpeedMps: Double? = null): List<RideHighlight> {
        val nonEmpty = pieces.filter { it.fixes.isNotEmpty() }
        if (nonEmpty.isEmpty()) return emptyList()

        val fixes = ArrayList<Fix>()
        val distances = ArrayList<Double>()
        val speeds = ArrayList<Double>()
        val leans = ArrayList<Double?>()
        var total = 0.0
        val indexByTime = HashMap<Long, Int>()

        for ((segment, _) in nonEmpty) {
            val segSpeeds = RideMapScenes.values(segment, RideColoring.SPEED)
            val segLeans = Lean.aligned(segment)
            segment.forEachIndexed { i, fix ->
                if (i > 0) total += GeoMath.haversineMeters(segment[i - 1].position, fix.position)
                val idx = fixes.size
                fixes += fix
                distances += total
                speeds += segSpeeds[i]
                // Lean.aligned has one entry per pair (i-1 -> i); pair it with the second fix.
                leans += if (i == 0) null else segLeans[i - 1]
                indexByTime[fix.timeMillis] = idx
            }
        }

        val out = ArrayList<RideHighlight>(4)

        var bestSpeedIdx = -1
        var bestSpeed = 0.0
        speeds.forEachIndexed { i, v ->
            if (v > bestSpeed) {
                bestSpeed = v
                bestSpeedIdx = i
            }
        }
        if (bestSpeedIdx >= 0 && bestSpeed > 0.0) {
            // Agree with the ride summary's max speed when available so the chip never contradicts the header.
            out += RideHighlight(HighlightKind.MAX_SPEED, distances[bestSpeedIdx], fixes[bestSpeedIdx].position, maxSpeedMps ?: bestSpeed)
        }

        // 2. Highest altitude (from the same smoothed series the altitude chart draws)
        val elevation = Elevation.series(nonEmpty).second
        if (elevation.size >= 2) {
            val peak = elevation.maxBy { it.second }
            val idx = indexByTime[peak.first]
            if (idx != null) {
                out += RideHighlight(HighlightKind.MAX_ALTITUDE, distances[idx], fixes[idx].position, peak.second)
            }
        }

        // 3. Deepest sustained left & right lean (matching Lean.MAX_WINDOW moving median)
        val validLeans = leans.mapIndexedNotNull { idx, value -> value?.let { idx to it } }
        if (validLeans.isNotEmpty()) {
            val sustained: List<Pair<Int, Double>> = if (validLeans.size < Lean.MAX_WINDOW) {
                validLeans
            } else {
                validLeans.windowed(Lean.MAX_WINDOW) { window ->
                    val median = window.map { it.second }.sorted()[Lean.MAX_WINDOW / 2]
                    val centerIdx = window[Lean.MAX_WINDOW / 2].first
                    centerIdx to median
                }
            }
            sustained.filter { it.second < -MIN_LEAN_DEGREES }.minByOrNull { it.second }?.let { (idx, v) ->
                out += RideHighlight(HighlightKind.MAX_LEAN_LEFT, distances[idx], fixes[idx].position, abs(v))
            }
            sustained.filter { it.second > MIN_LEAN_DEGREES }.maxByOrNull { it.second }?.let { (idx, v) ->
                out += RideHighlight(HighlightKind.MAX_LEAN_RIGHT, distances[idx], fixes[idx].position, v)
            }
        }

        return out
    }
}
