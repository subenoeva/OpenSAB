package com.opensab.domain.safety

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashDetectorTest {

    private val g = CrashDetector.STANDARD_GRAVITY

    private fun sampleG(totalG: Double, timestampMillis: Long) = AccelSample(
        x = 0.0,
        y = 0.0,
        z = totalG * g,
        timestampMillis = timestampMillis,
    )

    @Test
    fun highImpactFollowedByStillnessTriggersCrashEventOnce() {
        val detector = CrashDetector(settleMillis = 1_500L, stillnessWindowMillis = 5_000L)

        assertNull(detector.onSample(sampleG(1.0, 0L), CrashSensitivity.NORMAL))
        // 5.2 G impact.
        assertNull(detector.onSample(sampleG(5.2, 1_000L), CrashSensitivity.NORMAL))
        // Tumbling during settle window is tolerated.
        assertNull(detector.onSample(sampleG(2.4, 2_000L), CrashSensitivity.NORMAL))
        // Stationary after settle window.
        assertNull(detector.onSample(sampleG(1.02, 3_000L), CrashSensitivity.NORMAL))
        assertNull(detector.onSample(sampleG(0.98, 4_500L), CrashSensitivity.NORMAL))

        val event = detector.onSample(sampleG(1.01, 6_000L), CrashSensitivity.NORMAL)
        assertNotNull(event)
        assertTrue(event!!.peakG >= 5.19)
        assertEquals(6_000L, event.detectedAtMillis)

        // Does not re-trigger until explicitly reset.
        assertNull(detector.onSample(sampleG(1.0, 7_000L), CrashSensitivity.NORMAL))
    }

    @Test
    fun potholeImpactFollowedByContinuedRidingResetsWithoutFalseAlarm() {
        val detector = CrashDetector(settleMillis = 1_500L, stillnessWindowMillis = 5_000L)

        assertNull(detector.onSample(sampleG(5.0, 1_000L), CrashSensitivity.NORMAL))
        // After settle window, rider is still moving/vibrating (> 1.35 G).
        assertNull(detector.onSample(sampleG(1.8, 3_000L), CrashSensitivity.NORMAL))
        // Subsequent stillness does NOT trigger because the candidate was cleared.
        assertNull(detector.onSample(sampleG(1.0, 6_500L), CrashSensitivity.NORMAL))
    }

    @Test
    fun sensitivityThresholdControlsTriggering() {
        val detector = CrashDetector(settleMillis = 1_000L, stillnessWindowMillis = 3_000L)

        // 4.0 G is below NORMAL (4.5 G) -> ignored.
        assertNull(detector.onSample(sampleG(4.0, 1_000L), CrashSensitivity.NORMAL))
        assertNull(detector.onSample(sampleG(1.0, 4_500L), CrashSensitivity.NORMAL))

        // 4.0 G exceeds HIGH (3.5 G) -> triggers after stillness.
        assertNull(detector.onSample(sampleG(4.0, 5_000L), CrashSensitivity.HIGH))
        assertNotNull(detector.onSample(sampleG(1.0, 8_100L), CrashSensitivity.HIGH))
    }

    @Test
    fun anImpactAwaitsConfirmationUntilItIsConfirmedOrDiscarded() {
        val detector = CrashDetector()
        detector.onSample(sampleG(1.0, 0L), CrashSensitivity.NORMAL)
        assertEquals(false, detector.isConfirmingImpact)

        detector.onSample(sampleG(5.2, 1_000L), CrashSensitivity.NORMAL)
        assertEquals(true, detector.isConfirmingImpact)
        detector.onSample(sampleG(1.0, 6_000L), CrashSensitivity.NORMAL)
        assertEquals("Confirmed", false, detector.isConfirmingImpact)

        detector.reset()
        detector.onSample(sampleG(5.2, 10_000L), CrashSensitivity.NORMAL)
        detector.onSample(sampleG(2.0, 12_000L), CrashSensitivity.NORMAL)
        assertEquals("Kept moving", false, detector.isConfirmingImpact)
    }
}
