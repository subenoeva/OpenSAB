package com.opensab.cluster.call

import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallsShownTest {

    private val shown = CallsShown()
    private val ana = CallInfo("Ana", "+34600000000", CallStatus.ACTIVE, id = 1L)
    private val ringing = ana.copy(status = CallStatus.RINGING)
    private val m1 = Any()
    private val m2 = Any()
    private val confirmed = ScreenHold(ScreenGrant.CONFIRMED)
    private val assumed = ScreenHold(ScreenGrant.ASSUMED)

    private var drawings = 0L

    private fun show(call: CallInfo?, since: Long, mount: Any = m1, hold: ScreenHold = confirmed) =
        shown.show(call, since, renderToken = ++drawings, mount, hold)

    private fun upSince(call: CallInfo, moment: Long, mount: Any = m1, hold: ScreenHold = confirmed): Long? =
        shown.upSince(call, moment, mount, hold)

    @Test
    fun aNameThatChangesKeepsTheStart() {
        show(ana, 100)
        show(ana.copy(callerName = "Leo"), 200)

        assertEquals(100L, upSince(ana, 250))
    }

    @Test
    fun theStartOutlivesTheEntryItCameFrom() {
        show(ana, 100)
        for (change in 1..10) show(ana.copy(callerName = "Ana $change"), 100 + change * 100L)

        assertEquals(100L, upSince(ana, 1200))
        assertTrue(shown.isForgotten(100))
    }

    @Test
    fun anotherIdStartsAgain() {
        val luis = ana.copy(id = 2L)
        show(ana, 100)
        show(luis, 200)

        assertEquals(200L, upSince(luis, 250))
        assertNull(upSince(ana, 250))
    }

    @Test
    fun aPageInBetweenStartsAgain() {
        show(ana, 100)
        show(null, 200)
        show(ana, 300)

        assertEquals(300L, upSince(ana, 350))
        assertNull(upSince(ana, 250))
    }

    @Test
    fun ringingDoesNotCount() {
        show(ringing, 100)
        show(ana, 200)

        assertEquals(200L, upSince(ana, 250))
        assertNull(upSince(ana, 150))
    }

    @Test
    fun theSameCallInAnotherMountStartsAgain() {
        show(ana, 100, mount = m1)
        show(ana, 300, mount = m2)

        assertEquals(300L, upSince(ana, 350, mount = m2))
        assertNull(upSince(ana, 350, mount = m1))
    }

    @Test
    fun theSameCallInAnotherHoldStartsAgain() {
        show(ana, 100, hold = assumed)
        show(ana, 300, hold = confirmed)

        assertEquals(300L, upSince(ana, 350, hold = confirmed))
        assertNull(upSince(ana, 350, hold = assumed))
    }

    /** Only hanging up asks for the mount and the hold. Answering goes on reading the same few entries. */
    @Test
    fun aRingingCallDrawnAgainElsewhereIsNotAnotherEntry() {
        show(ringing, 100, mount = m1)
        show(ringing, 200, mount = m2)
        for (again in 1..8) show(ringing, 200 + again * 100L, mount = Any())

        assertFalse(shown.isForgotten(0))
        assertEquals(ringing, shown.at(100))
    }

    @Test
    fun itKnowsWhetherTheLastOneIsOfNow() {
        assertFalse(shown.isCurrentIn(m1, confirmed))
        show(ana, 100)

        assertTrue(shown.isCurrentIn(m1, confirmed))
        assertFalse(shown.isCurrentIn(m2, confirmed))
        assertFalse(shown.isCurrentIn(m1, assumed))
    }
}
