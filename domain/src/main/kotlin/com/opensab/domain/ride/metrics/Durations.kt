package com.opensab.domain.ride.metrics

import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MotionDetector
import com.opensab.domain.ride.MotionState

/** First to last fix of a segment, and how much of it was spent moving. */
data class Durations(val totalMillis: Long, val movingMillis: Long) {

    companion object {
        /** An interval longer than this is a gap: it counts as moving only on its average speed. */
        const val GAP_MILLIS = 30_000L

        fun of(fixes: List<Fix>): Durations {
            if (fixes.size < 2) return Durations(0, 0)
            val detector = MotionDetector().apply { update(fixes.first()) }
            var moving = 0L
            val _ = fixes.zipWithNext { previous, fix ->
                val state = detector.update(fix)
                val interval = fix.timeMillis - previous.timeMillis
                val counts = if (interval > GAP_MILLIS) {
                    MotionDetector.impliedSpeed(previous, fix) >= MotionDetector.START_MOVING_MPS
                } else {
                    state == MotionState.MOVING
                }
                if (counts) moving += interval
            }
            return Durations(fixes.last().timeMillis - fixes.first().timeMillis, moving)
        }
    }
}
