package com.opensab.domain.maintenance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParkedRuleTest {

    @Test
    fun theWaitCountsFromTheLatestSignOfRiding() {
        assertEquals(100 + ParkedRule.QUIET_MILLIS, ParkedRule.parkedFrom(RidingMark(false, 100), null, 500))
        assertEquals(300 + ParkedRule.QUIET_MILLIS, ParkedRule.parkedFrom(RidingMark(false, 100), 300, 500))
        assertEquals("a position from the future says nothing", 100 + ParkedRule.QUIET_MILLIS, ParkedRule.parkedFrom(RidingMark(false, 100), 900, 500))
    }

    @Test
    fun aMarkThatCannotBeTrustedDecidesNothing() {
        assertNull(ParkedRule.parkedFrom(null, 100, 500))
        assertNull(ParkedRule.parkedFrom(RidingMark(true, 100), 100, 500))
        assertNull(ParkedRule.parkedFrom(RidingMark(false, 900), 100, 500))
    }
}
