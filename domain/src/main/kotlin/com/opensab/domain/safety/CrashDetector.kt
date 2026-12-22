package com.opensab.domain.safety

import kotlin.math.abs
import kotlin.math.sqrt

/** Confirmed crash candidate produced by [CrashDetector]. */
data class CrashEvent(
    val peakG: Double,
    val detectedAtMillis: Long,
)

/**
 * Pure JVM two-stage inertial crash detector:
 * 1. Detects an impact spike (`>= thresholdG`).
 * 2. Waits [settleMillis] for post-impact tumbling, then verifies the phone remains nearly still
 *    (`|g - 1.0| <= stillnessToleranceG`) through [stillnessWindowMillis].
 *
 * If significant motion continues after [settleMillis] (e.g. hitting a pothole and continuing to
 * ride, or picking up a dropped phone), the detector resets to monitoring without false-alarming.
 */
class CrashDetector(
    private val settleMillis: Long = DEFAULT_SETTLE_MILLIS,
    private val stillnessWindowMillis: Long = DEFAULT_STILLNESS_WINDOW_MILLIS,
    private val stillnessToleranceG: Double = DEFAULT_STILLNESS_TOLERANCE_G,
) {
    private enum class Phase { MONITORING, IMPACT_SUSPECTED, TRIGGERED }

    private var phase: Phase = Phase.MONITORING
    private var impactAtMillis: Long = 0L
    private var peakG: Double = 0.0

    /** An impact was felt and the stillness that would confirm it is still being checked. */
    val isConfirmingImpact: Boolean get() = phase == Phase.IMPACT_SUSPECTED

    fun reset() {
        phase = Phase.MONITORING
        impactAtMillis = 0L
        peakG = 0.0
    }

    fun onSample(sample: AccelSample, sensitivity: CrashSensitivity): CrashEvent? {
        val gForce = magnitudeG(sample)
        return when (phase) {
            Phase.MONITORING -> {
                if (gForce >= sensitivity.impactThresholdG) {
                    phase = Phase.IMPACT_SUSPECTED
                    impactAtMillis = sample.timestampMillis
                    peakG = gForce
                }
                null
            }
            Phase.IMPACT_SUSPECTED -> {
                if (gForce > peakG) peakG = gForce
                val elapsed = sample.timestampMillis - impactAtMillis
                if (elapsed < settleMillis) {
                    null
                } else if (abs(gForce - 1.0) > stillnessToleranceG) {
                    reset()
                    null
                } else if (elapsed >= stillnessWindowMillis) {
                    phase = Phase.TRIGGERED
                    CrashEvent(peakG = peakG, detectedAtMillis = sample.timestampMillis)
                } else {
                    null
                }
            }
            Phase.TRIGGERED -> null
        }
    }

    companion object {
        const val STANDARD_GRAVITY = 9.80665
        const val DEFAULT_SETTLE_MILLIS = 1_500L
        const val DEFAULT_STILLNESS_WINDOW_MILLIS = 5_000L
        const val DEFAULT_STILLNESS_TOLERANCE_G = 0.35

        fun magnitudeG(sample: AccelSample): Double =
            sqrt(sample.x * sample.x + sample.y * sample.y + sample.z * sample.z) / STANDARD_GRAVITY
    }
}
