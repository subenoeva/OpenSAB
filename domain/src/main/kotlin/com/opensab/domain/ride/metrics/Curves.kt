package com.opensab.domain.ride.metrics

import com.opensab.domain.geo.GeoMath
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MotionDetector
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.sign

@Serializable
data class CurveStats(val left: Int, val right: Int, val curvinessDegreesPerKm: Double)

/**
 * A curve is a run of moving pairs turning the same way at [MIN_RATE_DEGREES_PER_SECOND] or more,
 * adding up to at least [MIN_TURN_DEGREES]. Curviness is the degrees turned in curves per kilometre:
 * what tells a mountain road from a motorway.
 */
object Curves {

    const val MIN_TURN_DEGREES = 30.0
    const val MIN_RATE_DEGREES_PER_SECOND = 3.0

    fun of(fixes: List<Fix>): CurveStats {
        var left = 0
        var right = 0
        var turned = 0.0
        var run = 0.0

        fun close() {
            if (abs(run) >= MIN_TURN_DEGREES) {
                if (run > 0) right++ else left++
                turned += abs(run)
            }
            run = 0.0
        }

        val _ = fixes.zipWithNext { a, b ->
            val from = a.bearingDegrees
            val to = b.bearingDegrees
            val seconds = (b.timeMillis - a.timeMillis) / 1_000.0
            val speed = b.speedMps ?: MotionDetector.impliedSpeed(a, b)
            if (from == null || to == null || seconds <= 0 || speed < MotionDetector.START_MOVING_MPS) {
                close()
                return@zipWithNext
            }
            val delta = GeoMath.angularDelta(from, to)
            if (abs(delta) / seconds < MIN_RATE_DEGREES_PER_SECOND) {
                close()
            } else {
                if (run != 0.0 && sign(delta) != sign(run)) close()
                run += delta
            }
        }
        close()

        val kilometres = Distance.meters(fixes) / 1_000.0
        return CurveStats(left, right, if (kilometres > 0) turned / kilometres else 0.0)
    }
}
