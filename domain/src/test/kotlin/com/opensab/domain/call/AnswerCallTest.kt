package com.opensab.domain.call

import com.opensab.domain.audio.NoAudioFocus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which way a call is answered, and what happens when it goes on ringing. */
@OptIn(ExperimentalCoroutinesApi::class)
class AnswerCallTest {

    private val bus = CallNotificationBus()
    private val phone = CallNotificationDriver(bus)

    /** Every way tried, in order. */
    private val tried = mutableListOf<String>()

    private inner class Telephony(var allowed: Boolean = true, var takes: Boolean = true) : RingingCallAnswerer {
        override fun canAnswerCallsOf(packageName: String) = allowed && packageName == "com.google.android.dialer"
        override fun answerRingingCall(): Boolean {
            tried += "phone"
            return takes
        }
    }

    private inner class Buttons(
        override val answerOpensScreen: Boolean,
        private val name: String = "button",
        private val takes: Boolean = true
    ) : CallCommands {
        override fun answer(): Boolean {
            tried += name
            return takes
        }
        override fun reject() = tried.add("reject")
        override fun disconnect() = tried.add("hang up")
    }

    private val telephony = Telephony()
    private val manager = DefaultCallManager(bus, NoAudioFocus, telephony, nowMillis = { 1L })

    private val live: CallInfo get() = manager.activeCall.value!!

    private fun session(block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) {
        manager.start(backgroundScope)
        runCurrent()
        block()
        manager.stop()
    }

    private fun TestScope.pass(millis: Long = 10_000) {
        advanceTimeBy(millis)
        runCurrent()
    }

    @Test
    fun aButtonThatOpensAScreenGoesAfterThePhone() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))

        manager.acceptCall(live)
        assertEquals(listOf("phone"), tried)

        phone.post("Laura", callType = 2, commands = Buttons(answerOpensScreen = false))
        pass()
        assertEquals(listOf("phone"), tried)
        assertFalse(live.answerFailed)
    }

    @Test
    fun aButtonThatOpensNothingGoesFirst() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = false))

        manager.acceptCall(live)

        assertEquals(listOf("button"), tried)
    }

    @Test
    fun aCallThatGoesOnRingingIsTriedTheOtherWayOnceAndThenTold() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))

        manager.acceptCall(live)
        pass(2_000)
        assertEquals(listOf("phone"), tried)
        assertFalse(live.answerFailed)

        pass()
        assertEquals(listOf("phone", "button"), tried)
        assertTrue(live.answerFailed)

        pass(60_000)
        assertEquals(listOf("phone", "button"), tried)
    }

    @Test
    fun anOrderNotEvenSentGoesStraightToTheOtherWay() = session {
        telephony.takes = false
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))

        manager.acceptCall(live)

        assertEquals(listOf("phone", "button"), tried)
    }

    @Test
    fun withNoOtherWayItIsToldToo() = session {
        telephony.allowed = false
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))

        manager.acceptCall(live)
        pass()

        assertEquals(listOf("button"), tried)
        assertTrue(live.answerFailed)
    }

    @Test
    fun theFailureGoesWhenTheRiderAnswersAgainOrTheCallIsUp() = session {
        telephony.allowed = false
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))
        manager.acceptCall(live)
        pass()

        phone.post("Laura", commands = Buttons(answerOpensScreen = true))
        runCurrent()
        assertTrue("a repost changes nothing", live.answerFailed)

        manager.acceptCall(live)
        assertFalse(live.answerFailed)
        pass()
        assertTrue(live.answerFailed)

        phone.post("Laura", callType = 2, commands = Buttons(answerOpensScreen = false))
        runCurrent()
        assertFalse(live.answerFailed)
        assertEquals(listOf("button", "button"), tried)
    }

    @Test
    fun pressingWhileItIsBeingAnsweredAddsNothing() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))

        repeat(3) { manager.acceptCall(live) }

        assertEquals(listOf("phone"), tried)
    }

    @Test
    fun aCallThatIsOverIsNotTriedAgain() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))
        manager.acceptCall(live)

        phone.remove()
        pass()

        assertEquals(listOf("phone"), tried)
        assertNull(manager.activeCall.value)
    }

    @Test
    fun theNextCallIsNotAnsweredForThePreviousOne() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))
        manager.acceptCall(live)

        phone.remove()
        phone.post("Marta", commands = Buttons(answerOpensScreen = true, name = "Marta's button"))
        pass()

        assertEquals(listOf("phone"), tried)
        assertFalse(live.answerFailed)
    }

    @Test
    fun turningItDownStopsAnsweringIt() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))
        manager.acceptCall(live)

        manager.rejectCall(live)
        pass()

        assertEquals(listOf("phone", "reject"), tried)
        assertFalse(live.answerFailed)
    }

    /** The phone does not say which one it answers. */
    @Test
    fun withTwoRingingOnlyTheButtonOfTheOneShownCounts() = session {
        phone.post("Marta", key = "whatsapp", commands = Buttons(answerOpensScreen = true, name = "Marta's button"))
        phone.post("Laura", commands = Buttons(answerOpensScreen = true, name = "Laura's button"))

        manager.acceptCall(live)
        pass()

        assertEquals(listOf("Laura's button"), tried)
        assertTrue(live.answerFailed)
    }

    @Test
    fun aSecondOneThatStartsRingingMeanwhileKeepsThePhoneOut() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = false, name = "Laura's button"))
        val laura = live
        manager.acceptCall(laura)

        phone.post("Marta", key = "whatsapp", commands = Buttons(answerOpensScreen = false, name = "Marta's button"))
        pass()

        assertEquals(listOf("Laura's button"), tried)
        phone.remove("whatsapp")
        runCurrent()
        assertTrue(live.isSameCallAs(laura) && live.answerFailed)
    }

    @Test
    fun aCallThatIsUpDoesNotKeepThePhoneFromAnsweringTheOneThatRings() = session {
        phone.post("Marta", key = "up", callType = 2)
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))

        manager.acceptCall(live)

        assertEquals(listOf("phone"), tried)
    }

    @Test
    fun anotherAppsCallIsOnlyForItsOwnButton() = session {
        bus.post(
            CallNotificationEvent.Posted(
                CallNotification("w", "com.whatsapp", "call", "android.app.Notification\$CallStyle", 1, "Laura", "Laura", null),
                Buttons(answerOpensScreen = true)
            )
        )
        runCurrent()

        manager.acceptCall(live)
        pass()

        assertEquals(listOf("button"), tried)
        assertTrue(live.answerFailed)
    }

    @Test
    fun aSessionThatEndsStopsAnswering() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))
        manager.acceptCall(live)

        manager.stop()
        pass()

        assertEquals(listOf("phone"), tried)
    }
}
