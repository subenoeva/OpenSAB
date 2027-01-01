package com.opensab.cluster.call

import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundedCallsTest {

    private val calls = BackgroundedCalls()
    private val ana = CallInfo("Ana", "+34600000000", CallStatus.ACTIVE, id = 1L)

    @Test
    fun aCallIsKnownByItsIdAndNotByItsName() {
        calls.send(ana)

        assertTrue(ana.copy(callerName = "Leo") in calls)
        assertFalse(ana.copy(id = 2L) in calls)
    }

    @Test
    fun aRingingCallIsNeverOneOfThem() {
        calls.send(ana)

        for (status in listOf(CallStatus.RINGING, CallStatus.DISCONNECTED, CallStatus.IDLE)) {
            assertFalse("$status", ana.copy(status = status) in calls)
        }
        assertFalse(null in calls)
    }

    @Test
    fun sendingItTwiceRemembersItOnce() {
        repeat(2) { calls.send(ana) }

        assertEquals(listOf(1L), calls.ids.value)
    }

    @Test
    fun onlyTheLastSixteenAreRemembered() {
        for (id in 1L..17L) calls.send(ana.copy(id = id))

        assertEquals((2L..17L).toList(), calls.ids.value)
    }
}
