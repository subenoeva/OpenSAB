package com.opensab.domain.call

import com.opensab.domain.audio.NoAudioFocus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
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

    /** Read right where it is asked for, so that virtual time rules. The real thread is [ReadingTheShadeTest]'s. */
    private val bus = CallNotificationBus(shadeReads = Dispatchers.Unconfined)
    private val phone = Phone()

    /** The notifications of the phone. What is up can be ahead of what the bus has been told. */
    private inner class Phone {
        val up = LinkedHashMap<String, CallNotificationEvent.Posted>()
        var readable = true
        private var clock = 100L

        init {
            bus.shade = CallShade { up.values.toList().takeIf { readable } }
        }

        fun show(
            name: String,
            callType: Int? = 1,
            key: String = "dialer",
            packageName: String = "com.google.android.dialer",
            template: String? = "android.app.Notification\$CallStyle",
            commands: CallCommands = Buttons(answerOpensScreen = true),
            uri: String? = "tel:600000001".takeIf { name != "Private" }
        ): CallNotificationEvent.Posted = CallNotificationEvent.Posted(
            CallNotification(key, packageName, "call", template, callType, name, name, uri, postTimeMillis = clock++),
            commands
        ).also { up[key] = it }

        fun post(name: String, callType: Int = 1, key: String = "dialer", commands: CallCommands) =
            bus.post(show(name, callType, key, commands = commands))

        fun remove(key: String = "dialer") {
            up.remove(key)
            bus.post(CallNotificationEvent.Removed(key))
        }
    }

    /** Every way tried, in order. */
    private val tried = mutableListOf<String>()

    private inner class Telephony(var allowed: Boolean = true, var takes: Boolean = true) : PhoneCalls {
        override fun mayActOnCallsOf(packageName: String) = allowed && packageName == "com.google.android.dialer"
        override val mayAct get() = allowed
        override val lines = flowOf(null)
        override fun linesNow() = null
        override fun endCall() = tried.add("phone ends")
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
        override fun hasSameHandlesAs(other: CallCommands) = other is Buttons && other.name == name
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
        phone.post("Marta", key = "up", callType = 2, commands = Buttons(answerOpensScreen = false))
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))

        manager.acceptCall(live)

        assertEquals(listOf("phone"), tried)
    }

    @Test
    fun anotherAppsCallIsOnlyForItsOwnButton() = session {
        bus.post(phone.show("Laura", key = "w", packageName = "com.whatsapp"))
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

    @Test
    fun aRepostOfTheSameCallKeepsTheSecondWay() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = true, name = "A"))
        manager.acceptCall(live)

        phone.post("Laura", commands = Buttons(answerOpensScreen = true, name = "A"))
        pass()

        assertEquals(listOf("phone", "A"), tried)
    }

    /** Google Dialer gives every call the same buttons, and they answer whatever rings. */
    @Test
    fun aCallAlreadyReplacedIsNotAnsweredThoughNobodyHasSaidSoYet() = session {
        phone.post("Private", commands = Buttons(answerOpensScreen = true))
        val first = live
        phone.up.clear()
        val next = phone.show("Private")

        manager.acceptCall(first)
        assertEquals(emptyList<String>(), tried)

        bus.post(CallNotificationEvent.Removed("dialer"))
        bus.post(next)
        pass()
        assertEquals(emptyList<String>(), tried)
        assertFalse(live.isSameCallAs(first))
        assertFalse(live.answerFailed)
    }

    @Test
    fun theSecondWayIsNotTakenForACallAlreadyReplacedEither() = session {
        phone.post("Private", commands = Buttons(answerOpensScreen = false))
        manager.acceptCall(live)

        phone.up.clear()
        phone.show("Private", commands = Buttons(answerOpensScreen = false))
        pass()

        assertEquals(listOf("button"), tried)
    }

    @Test
    fun aCallNoLongerUpIsNotAnswered() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))
        phone.up.clear()

        manager.acceptCall(live)
        pass()

        assertEquals(emptyList<String>(), tried)
    }

    @Test
    fun anotherOneThatRingsOrMayRingKeepsThePhoneOutBeforeAnybodySaysSo() {
        for ((callType, template) in listOf(1 to CALL_STYLE, 3 to CALL_STYLE, null to CALL_STYLE, null to null)) {
            session {
                tried.clear()
                phone.post("Laura", commands = Buttons(answerOpensScreen = true))
                phone.show("Marta", callType, key = "other", packageName = "org.example", template = template)

                manager.acceptCall(live)

                assertEquals("$callType $template", listOf("button"), tried)
            }
        }
    }

    @Test
    fun whenNothingCanBeReadNothingIsSentAndItCanBePressedAgain() = session {
        phone.readable = false
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))

        manager.acceptCall(live)
        pass()
        assertEquals(emptyList<String>(), tried)
        assertTrue(live.answerFailed)

        phone.readable = true
        manager.acceptCall(live)
        assertEquals(listOf("phone"), tried)
        assertFalse(live.answerFailed)
    }

    @Test
    fun aReadingThatBreaksIsAsGoodAsNone() = session {
        bus.shade = CallShade { error("binder") }
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))

        manager.acceptCall(live)
        pass()

        assertEquals(emptyList<String>(), tried)
        assertTrue(live.answerFailed)
    }

    /** The same buttons, as Google Dialer gives them, and nobody has said that the first one is over. */
    @Test
    fun aHiddenCallerPostedAgainIsNotTriedAgainButCanBePressedAgain() = session {
        phone.post("Private", commands = Buttons(answerOpensScreen = true))
        manager.acceptCall(live)
        pass(2_499)

        phone.post("Private", commands = Buttons(answerOpensScreen = true))
        pass()
        assertEquals(listOf("phone"), tried)
        assertTrue(live.answerFailed)

        manager.acceptCall(live)
        assertEquals(listOf("phone", "phone"), tried)
    }

    /** What is compared is the post that was pressed, and not the last one seen. */
    @Test
    fun aHiddenCallerPostedAgainRightAfterThePressIsNotTriedAgainEither() = session {
        phone.post("Private", commands = Buttons(answerOpensScreen = true))
        manager.acceptCall(live)

        phone.post("Private", commands = Buttons(answerOpensScreen = true))
        phone.post("Private", commands = Buttons(answerOpensScreen = true))
        pass()

        assertEquals(listOf("phone"), tried)
    }

    @Test
    fun aHiddenCallerNotPostedAgainKeepsTheSecondWay() = session {
        phone.post("Private", commands = Buttons(answerOpensScreen = true))

        manager.acceptCall(live)
        pass()

        assertEquals(listOf("phone", "button"), tried)
    }

    @Test
    fun aNameWithNothingBehindItIdentifiesNobody() = session {
        for (uri in listOf(null, "", "tel:", "tel:-2")) {
            tried.clear()
            bus.post(phone.show("Laura", uri = uri))
            manager.acceptCall(live)
            bus.post(phone.show("Laura", uri = uri))
            pass()

            assertEquals("$uri", listOf("phone"), tried)
            phone.remove()
        }
    }

    @Test
    fun aContactPostedAgainIsStillThatContact() = session {
        val contact = "content://com.android.contacts/contacts/lookup/0r1-41/1"
        bus.post(phone.show("Laura", uri = contact))
        manager.acceptCall(live)

        bus.post(phone.show("Laura", uri = contact))
        pass()

        assertEquals(listOf("phone", "button"), tried)
    }

    @Test
    fun theSameNameFromAnotherNumberIsAnotherCall() = session {
        bus.post(phone.show("Laura", uri = "tel:600000001"))
        val first = live
        bus.post(phone.show("Laura", uri = "content://com.android.contacts/contacts/lookup/0r2-41/2"))
        phone.show("Laura", uri = "content://com.android.contacts/contacts/lookup/0r3-41/3")

        manager.acceptCall(first)
        manager.acceptCall(live)

        assertEquals(emptyList<String>(), tried)
    }

    /** As when the phone is locked: Google Dialer posts the call again without its category. */
    @Test
    fun theFirstWayGoesOutForACallPostedAgainThatNobodyHasToldYet() = session {
        phone.post("Laura", commands = Buttons(answerOpensScreen = true))
        phone.show("Laura")

        manager.acceptCall(live)

        assertEquals(listOf("phone"), tried)
    }

    @Test
    fun theCallThatTookItsPlaceIsNotToldAsFailed() = session {
        phone.post("Private", commands = Buttons(answerOpensScreen = true, name = "A"))
        manager.acceptCall(live)
        pass(2_499)

        phone.post("Private", commands = Buttons(answerOpensScreen = true, name = "B"))
        pass()

        assertEquals(listOf("phone"), tried)
        assertFalse(live.answerFailed)
    }

    @Test
    fun aFailureIsNotInheritedByTheCallThatTakesItsPlace() = session {
        telephony.allowed = false
        phone.post("Private", commands = Buttons(answerOpensScreen = true, name = "A"))
        manager.acceptCall(live)
        pass()
        assertTrue(live.answerFailed)

        phone.post("Private", commands = Buttons(answerOpensScreen = true, name = "B"))
        runCurrent()

        assertFalse(live.answerFailed)
    }

    private companion object {
        const val CALL_STYLE = "android.app.Notification\$CallStyle"
    }
}
