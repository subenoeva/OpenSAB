package com.opensab.domain.safety

import com.opensab.domain.safety.SosLocationGap.APPROXIMATE
import com.opensab.domain.safety.SosLocationGap.NOT_ALLOWED
import com.opensab.domain.safety.SosLocationGap.TURNED_OFF
import org.junit.Assert.assertEquals
import org.junit.Test

class SosLocationGapTest {

    @Test
    fun `precise location with the phone's switch on leaves nothing to say`() =
        assertEquals(emptyList<SosLocationGap>(), sosLocationGaps(hasPrecise = true, hasApproximate = true, isTurnedOn = true))

    @Test
    fun `each thing that costs the place is named, the worst first`() {
        assertEquals(listOf(NOT_ALLOWED), sosLocationGaps(hasPrecise = false, hasApproximate = false, isTurnedOn = true))
        assertEquals(listOf(TURNED_OFF), sosLocationGaps(hasPrecise = true, hasApproximate = true, isTurnedOn = false))
        assertEquals(listOf(APPROXIMATE), sosLocationGaps(hasPrecise = false, hasApproximate = true, isTurnedOn = true))
        assertEquals(listOf(NOT_ALLOWED, TURNED_OFF), sosLocationGaps(hasPrecise = false, hasApproximate = false, isTurnedOn = false))
        assertEquals(listOf(TURNED_OFF, APPROXIMATE), sosLocationGaps(hasPrecise = false, hasApproximate = true, isTurnedOn = false))
    }
}
