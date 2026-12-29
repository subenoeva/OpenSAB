package com.opensab.app.ui.rides

import com.opensab.app.ui.rides.map.ChartPoint
import com.opensab.app.ui.rides.map.Lttb
import com.opensab.app.ui.rides.map.RideColoring
import com.opensab.app.ui.rides.map.RideMapScenes
import com.opensab.domain.geo.GeoMath
import com.opensab.domain.ride.metrics.Elevation
import com.opensab.domain.ride.metrics.TrackPiece

/**
 * Speed and altitude against distance, which stands still while paused. [distances] has one entry per fix of the flattened ride, so a
 * finger on a chart finds its fix with [Lttb.indexAt]; the drawn series are downsampled to [BUDGET].
 */
data class RideCharts(
    val distances: List<Double>,
    val speed: List<ChartPoint>,
    val altitude: List<ChartPoint>,
    /** The estimated lean, either hand, in degrees: the same figures the map colours by. */
    val lean: List<ChartPoint> = emptyList(),
) {
    companion object {
        const val BUDGET = 300

        fun of(pieces: List<TrackPiece>): RideCharts {
            val distances = ArrayList<Double>()
            val speed = ArrayList<ChartPoint>()
            val altitude = ArrayList<ChartPoint>()
            val lean = ArrayList<ChartPoint>()
            var total = 0.0
            val at = HashMap<Long, Double>()
            for ((fixes, _) in pieces) {
                val speeds = RideMapScenes.values(fixes, RideColoring.SPEED)
                val leans = RideMapScenes.values(fixes, RideColoring.LEAN)
                fixes.forEachIndexed { i, fix ->
                    if (i > 0) total += GeoMath.haversineMeters(fixes[i - 1].position, fix.position)
                    distances += total
                    speed += ChartPoint(total, speeds[i])
                    lean += ChartPoint(total, leans[i])
                    at[fix.timeMillis] = total
                }
            }
            // The series the climb is counted on, over the whole ride as the summary counts it: one
            // barometer anchor, so a new segment does not step, and the chart agrees with the figures.
            Elevation.series(pieces).second.forEach { (time, meters) -> at[time]?.let { altitude += ChartPoint(it, meters) } }
            return RideCharts(distances, Lttb.downsample(speed, BUDGET), Lttb.downsample(altitude, BUDGET), Lttb.downsample(lean, BUDGET))
        }
    }
}
