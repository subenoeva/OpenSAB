package com.opensab.domain.ride

enum class FixVerdict { ACCEPTED, REJECTED_TIME, REJECTED_ACCURACY, REJECTED_JUMP }

/**
 * Drops fixes that would lie about the route: out of order, too imprecise, or a jump no motorcycle
 * makes. It does not smooth; the track keeps what was measured.
 *
 * Its only state is the last accepted fix. Owned by whoever feeds it, one per segment.
 */
class FixFilter(private val maxAccuracyMeters: Double = MAX_ACCURACY_METERS) {

    private var last: Fix? = null

    fun accept(fix: Fix): FixVerdict {
        val previous = last
        val verdict = when {
            previous != null && fix.timeMillis <= previous.timeMillis -> FixVerdict.REJECTED_TIME
            (fix.horizontalAccuracyMeters ?: 0.0) > maxAccuracyMeters -> FixVerdict.REJECTED_ACCURACY
            previous != null && isJump(previous, fix) -> FixVerdict.REJECTED_JUMP
            else -> FixVerdict.ACCEPTED
        }
        if (verdict == FixVerdict.ACCEPTED) last = fix
        return verdict
    }

    private fun isJump(from: Fix, to: Fix): Boolean {
        val implied = MotionDetector.impliedSpeed(from, to)
        if (implied > MAX_SPEED_MPS) return true
        if (to.timeMillis - from.timeMillis > DOPPLER_WINDOW_MILLIS) return false
        val start = from.speedMps ?: return false
        val end = to.speedMps ?: return false
        return start >= 0.0 && end >= 0.0 && implied > maxOf(start, end) + DOPPLER_MARGIN_MPS
    }

    companion object {
        const val MAX_ACCURACY_METERS = 25.0

        /** 306 km/h. */
        const val MAX_SPEED_MPS = 85.0
        private const val DOPPLER_WINDOW_MILLIS = 5_000L
        private const val DOPPLER_MARGIN_MPS = 20.0
    }
}
