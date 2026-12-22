package com.opensab.domain.maintenance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParkedRuleTest {

    private val quiet = ParkedRule.QUIET_MILLIS
    private fun mark(at: Long, active: Boolean = false, boot: String = "1") = RidingMark(active, BootTime(boot, at))
    private fun left(mark: RidingMark?, sinceLastFix: Long? = null, now: Long = 500) = ParkedRule.remaining(mark, sinceLastFix, BootTime("1", now))

    @Test
    fun theWaitCountsFromTheLatestSignOfRiding() {
        assertEquals(quiet - 400, left(mark(100)))
        assertEquals(0L, left(mark(100), now = 100 + quiet))
        assertEquals(0L, left(mark(100), now = 100 + 5 * quiet))
    }

    @Test
    fun aPositionInTheLogOnlyMakesItLonger() {
        assertEquals(quiet - 50, left(mark(100), sinceLastFix = 50))
        assertEquals(quiet - 400, left(mark(100), sinceLastFix = 90 * quiet))
        assertEquals(quiet - 400, left(mark(100), sinceLastFix = -1))
    }

    @Test
    fun aMarkThatSaysNothingDecidesNothing() {
        assertNull(left(null))
        assertNull("still riding", left(mark(100, active = true)))
        assertNull("another boot", left(mark(100, boot = "0"), now = 100 + 5 * quiet))
        assertNull("ahead of now", left(mark(900)))
    }
}
