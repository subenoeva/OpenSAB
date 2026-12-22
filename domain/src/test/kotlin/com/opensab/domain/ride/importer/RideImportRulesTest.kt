package com.opensab.domain.ride.importer

import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.T0
import com.opensab.domain.ride.referenceRide
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RideImportRulesTest {

    private fun accepts(vararg segments: List<Fix>) = RideImportRules.accepts(segments.toList(), T0 + 3_600_000)

    @Test
    fun onlyATrackTheMetricsCanTakeIsAccepted() {
        assertTrue(accepts(referenceRide))
        assertFalse(accepts())
        assertFalse(accepts(emptyList()))
        assertFalse("time goes backwards", accepts(referenceRide.reversed()))
        assertFalse("segments out of order", accepts(referenceRide, referenceRide))
        assertFalse("from the future", accepts(referenceRide.map { it.copy(timeMillis = it.timeMillis + 100L * 86_400_000) }))
        assertFalse("off the globe", accepts(referenceRide.map { it.copy(latitude = 120.0) }))
        assertFalse("a thousand fixes at once", accepts(List(1_000) { referenceRide[0] }))
        assertFalse(
            "round the world again and again",
            accepts(List(10_000) { Fix(T0 + it * 100L, 0.0, if (it % 2 == 0) 0.0 else 179.0) }),
        )
    }
}
