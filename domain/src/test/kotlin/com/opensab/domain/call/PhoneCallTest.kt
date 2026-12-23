package com.opensab.domain.call

import com.opensab.domain.audio.NoAudioFocus
import com.opensab.domain.call.LineState.IDLE
import com.opensab.domain.call.LineState.RINGING
import com.opensab.domain.call.LineState.UP
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The calls of the phone when the system tells what its lines do, whatever its phone app shows of them. */
@OptIn(ExperimentalCoroutinesApi::class)
class PhoneCallTest {

    private val bus = CallNotificationBus(shadeReads = Dispatchers.Unconfined)
    private val told = Channel<PhoneLines?>(Channel.UNLIMITED)
    private var stated: PhoneLines? = PhoneLines(IDLE, listOf(IDLE))

    /** What the system says when asked, if it is ahead of what it has told. */
    private var ahead: PhoneLines? = null
    private val up = LinkedHashMap<String, CallNotificationEvent.Posted>()
    private var readable = true
    private var now = 1_000L
    private val tried = mutableListOf<String>()

    private val phone = object : PhoneCalls {
        override var mayAct = true
        var ends = true
        override fun mayActOnCallsOf(packageName: String) = mayAct && packageName == DIALER
        override fun answerRingingCall() = tried.add("phone answers")
        override fun endCall(): Boolean {
            tried += "phone ends"
            return ends
        }
        override val lines = told.receiveAsFlow()
        override fun linesNow() = ahead ?: stated
    }

    private inner class Buttons(private vararg val names: String) : CallCommands {
        override fun answer() = press("answer")
        override fun reject() = press("decline")
        override fun disconnect() = press("hang up")
        override fun hasSameHandlesAs(other: CallCommands) = other is Buttons && other.names.contentEquals(names)
        private fun press(name: String) = (name in names).also { if (it) tried += name }
    }

    private val manager = DefaultCallManager(bus, NoAudioFocus, phone, nowMillis = { now })
    private val live: CallInfo get() = manager.activeCall.value!!
    private val seen = mutableListOf<CallInfo?>()
    private lateinit var clock: TestScope

    init {
        bus.shade = CallShade { up.values.toList().takeIf { readable } }
    }

    private fun tell(device: LineState, vararg sims: LineState) {
        tellAtOnce(PhoneLines(device, sims.toList()))
        clock.advanceTimeBy(1_001)
        clock.runCurrent()
    }

    /** Without giving the name the time it has to come. */
    private fun tellAtOnce(state: PhoneLines) {
        stated = state
        told.trySend(state)
        clock.runCurrent()
    }

    private fun rings() = tell(RINGING, RINGING)
    private fun answered() = tell(UP, UP)
    private fun over() = tell(IDLE, IDLE)

    private fun show(
        name: String?,
        vararg buttons: String,
        type: Int? = 1,
        key: String = "k",
        uri: String? = null,
        style: Boolean = true,
        category: String? = "call",
        packageName: String = DIALER
    ) = CallNotificationEvent.Posted(
        CallNotification(
            key, packageName, category, if (style) "android.app.Notification\$CallStyle" else null, type.takeIf { style },
            name, name.takeIf { style }, uri, postTimeMillis = now++, isOfThePhone = packageName == DIALER
        ),
        Buttons(*buttons)
    ).also { up[key] = it }

    private fun post(
        name: String?,
        vararg buttons: String,
        type: Int? = 1,
        key: String = "k",
        uri: String? = null,
        style: Boolean = true,
        category: String? = "call",
        packageName: String = DIALER
    ) = bus.post(show(name, *buttons, type = type, key = key, uri = uri, style = style, category = category, packageName = packageName))

    private fun remove(key: String = "k") {
        up.remove(key)
        bus.post(CallNotificationEvent.Removed(key))
    }

    private fun session(first: PhoneLines? = stated, block: suspend TestScope.() -> Unit) = runTest(UnconfinedTestDispatcher()) {
        clock = this
        stated = first
        told.trySend(first)
        manager.start(backgroundScope)
        runCurrent()
        backgroundScope.launch { manager.activeCall.collect { seen += it } }
        block()
        manager.stop()
    }

    private fun TestScope.pass(millis: Long = 10_000) {
        advanceTimeBy(millis)
        runCurrent()
    }

    // ── What is on the screen ───────────────────────────────────────────────

    /** Every way a phone app has been seen, or may be expected, to show a call that rings. */
    private val oddities: Map<String, () -> Unit> = mapOf(
        "says it is up" to { post("Laura", "hang up", type = 2) },
        "no buttons" to { post("Laura", type = 2) },
        "being screened" to { post("Laura", type = 3) },
        "no style" to { post("Laura", style = false) },
        "no style nor category" to { post("Laura", style = false, category = null) },
        "no category" to { post("Laura", "answer", "decline", category = null) },
        "twice" to {
            post("Laura", "hang up", type = 2)
            post("Laura", style = false, key = "other")
        }
    )

    @Test
    fun theSystemSaysItRingsAndIsUpWhateverTheNotificationSays() = session {
        for ((what, post) in oddities) {
            seen.clear()
            rings()
            post()
            assertEquals(what, CallStatus.RINGING, live.status)
            assertEquals(what, "Laura", live.callerName)
            val ringing = live

            answered()
            post()
            assertEquals(what, CallStatus.ACTIVE, live.status)
            assertTrue(what, live.isSameCallAs(ringing))

            over()
            assertNull("$what: its notification is still there", manager.activeCall.value)
            post()
            assertNull(what, manager.activeCall.value)
            up.keys.toList().forEach(::remove)
            assertEquals("$what: one page", 1, seen.filterNotNull().map { it.identity }.toSet().size)
        }
    }

    @Test
    fun aNotificationAheadOfTheSystemWaitsForIt() = session {
        post("Laura", "hang up", type = 2)
        assertNull(manager.activeCall.value)

        rings()

        assertEquals("Laura", live.callerName)
    }

    /** The system is ahead of the notification. Without waiting, every call would be announced twice. */
    @Test
    fun theNameHasASecondToCome() = session {
        tellAtOnce(PhoneLines(RINGING, listOf(RINGING)))
        pass(900)
        assertNull(manager.activeCall.value)
        post("Laura", "hang up", type = 2)
        assertEquals("Laura", live.callerName)
        pass()
        assertEquals(listOf("Laura"), seen.filterNotNull().map { it.callerName })

        over()
        remove()
        tellAtOnce(PhoneLines(RINGING, listOf(RINGING)))
        tellAtOnce(PhoneLines(IDLE, listOf(IDLE)))
        pass()
        assertNull("over before it was shown", manager.activeCall.value)
    }

    @Test
    fun aNotificationThatComesOnceItsCallIsOverDoesNotNameTheNextOne() = session {
        rings()
        over()
        post("Laura", type = 2)
        now += 2_000

        rings()

        assertEquals("", live.callerName)
    }

    @Test
    fun withNoNotificationThereIsACallAndNoName() = session {
        rings()
        assertEquals(CallStatus.RINGING, live.status)
        assertEquals("", live.callerName + live.callerNumber)
        val ringing = live

        post("Laura", uri = "tel:600000001")
        assertEquals("Laura" to "600000001", live.callerName to live.callerNumber)
        assertTrue("late, but the same", live.isSameCallAs(ringing))

        remove()
        assertEquals("not forgotten", "Laura", live.callerName)
    }

    @Test
    fun theNotificationOfTheLastCallDoesNotNameTheNext() = session {
        rings()
        post("Laura", type = 2)
        over()
        post("Laura", type = 2)

        rings()

        assertEquals("", live.callerName)
        post("Marta", type = 2)
        assertEquals("Marta", live.callerName)
    }

    /** Before Telecom has it there is nothing to answer, and a blocked caller never gets there. */
    @Test
    fun aSimThatRingsBeforeTheSystemDoesIsNotYetACall() = session {
        tell(IDLE, RINGING)
        assertNull(manager.activeCall.value)

        rings()
        assertEquals(CallStatus.RINGING, live.status)
        manager.rejectCall(live)
        assertEquals(listOf("phone ends"), tried)
    }

    @Test
    fun aCallOverTheInternetIsNotOneOfThePhone() = session {
        post("Marta", "answer", "decline", key = "chat", packageName = CHAT)
        tell(RINGING, IDLE)
        assertEquals("Marta", live.callerName)
        assertFalse(live.isKnownById)
        manager.acceptCall(live)

        post("Marta", "hang up", type = 2, key = "chat", packageName = CHAT)
        tell(UP, IDLE)
        manager.endCall(live)
        tell(IDLE, IDLE)
        remove("chat")

        assertEquals(listOf("answer", "hang up"), tried)
        assertNull(manager.activeCall.value)
    }

    @Test
    fun thePhoneRingsOverACallOfAnAppAndEachHasItsOwnWay() = session {
        post("Marta", "hang up", type = 2, key = "chat", packageName = CHAT)
        tell(UP, IDLE)
        tell(UP, RINGING)
        assertEquals("Marta", live.callerName)

        rings()
        post("Laura", "hang up", type = 2)
        assertEquals("Laura", live.callerName)
        phone.ends = false
        manager.rejectCall(live)
        assertEquals("Telecom would end the other one, and says no", listOf("phone ends", "hang up"), tried)

        tell(UP, IDLE)
        assertEquals("Marta", live.callerName)
        manager.endCall(live)
        assertEquals("hang up", tried.last())
    }

    @Test
    fun withoutTheSystemItIsAllAsTheNotificationsSay() = session(first = null) {
        post("Laura", "decline")
        assertEquals(CallStatus.RINGING, live.status)
        assertFalse(live.isKnownById)
        manager.rejectCall(live)
        assertEquals(listOf("decline"), tried)

        post("Laura", style = false)
        assertNull(manager.activeCall.value)
    }

    @Test
    fun thePermissionGivenWithACallUpLeavesOnePage() = session(first = null) {
        post("Laura", "hang up", type = 2)

        answered()

        assertTrue(live.isKnownById)
        assertEquals("Laura", live.callerName)
        remove()
        over()
        assertNull(manager.activeCall.value)
    }

    @Test
    fun theListenerGoingAwayDoesNotEndTheCallOfThePhone() = session {
        rings()
        post("Laura")
        seen.clear()

        bus.post(CallNotificationEvent.ListenerDisconnected)

        assertEquals("Laura", live.callerName)
        assertEquals(emptyList<CallInfo?>(), seen)
    }

    // ── Answering ───────────────────────────────────────────────────────────

    @Test
    fun aRingingPhoneIsAnsweredWhateverItsNotification() = session {
        for ((what, post) in oddities + ("never comes" to {})) {
            tried.clear()
            rings()
            post()
            manager.acceptCall(live)
            answered()
            pass()

            assertEquals(what, listOf("phone answers"), tried)
            assertFalse(what, live.answerFailed)
            over()
            up.keys.toList().forEach(::remove)
        }
    }

    @Test
    fun ifItRingsOnTheButtonIsTriedOnceAndThenItIsTold() = session {
        rings()
        post("Laura", "answer", "decline")

        manager.acceptCall(live)
        manager.acceptCall(live)
        pass()
        assertEquals(listOf("phone answers", "answer"), tried)
        assertTrue(live.answerFailed)

        pass(60_000)
        assertEquals(2, tried.size)
        manager.acceptCall(live)
        assertFalse("it can be tried again", live.answerFailed)
    }

    @Test
    fun withoutTheSystemOrTheNotificationsToReadNothingIsSent() = session {
        rings()
        post("Laura", "answer", "decline")
        readable = false
        manager.acceptCall(live)
        assertTrue(live.answerFailed)
        manager.rejectCall(live)
        assertTrue(live.endFailed)
        assertFalse(live.answerFailed)

        assertEquals(emptyList<String>(), tried)
    }

    @Test
    fun somebodyElseInThatPlaceIsNotAnsweredNorTurnedDown() = session {
        rings()
        post("Laura", "answer", "decline", uri = "tel:600000001")
        show("Marta", "answer", "decline", uri = "tel:600000002")

        manager.acceptCall(live)
        manager.rejectCall(live)
        pass()

        assertEquals(emptyList<String>(), tried)
    }

    @Test
    fun aPhoneThatNoLongerRingsIsNotAnswered() = session {
        rings()
        ahead = PhoneLines(IDLE, listOf(IDLE))
        manager.acceptCall(live)
        manager.rejectCall(live)

        assertEquals(emptyList<String>(), tried)
    }

    @Test
    fun aPressOnTheCallBeforeDoesNothingToThisOne() = session {
        rings()
        val first = live
        over()
        rings()
        assertNotEquals(first.identity, live.identity)

        manager.acceptCall(first)
        manager.rejectCall(first)

        assertEquals(emptyList<String>(), tried)
    }

    @Test
    fun turningItDownWinsOverAnswering() = session {
        rings()
        manager.acceptCall(live)
        manager.rejectCall(live)
        pass()

        assertEquals(listOf("phone answers", "phone ends"), tried)
        assertFalse(live.answerFailed)
        assertTrue(live.endFailed)
    }

    // ── Turning it down and hanging up ──────────────────────────────────────

    @Test
    fun theOnlyCallIsEndedByThePhoneWhateverItsNotification() = session {
        for ((what, post) in oddities + ("never comes" to {})) {
            for (isUp in listOf(false, true)) {
                tried.clear()
                rings()
                post()
                if (isUp) answered()
                if (isUp) manager.endCall(live) else manager.rejectCall(live)
                over()
                pass()

                assertEquals("$what up=$isUp", listOf("phone ends"), tried)
                up.keys.toList().forEach(::remove)
            }
        }
    }

    @Test
    fun aDialledCallIsEndedByThePhone() = session {
        answered()
        manager.endCall(live)
        assertEquals(listOf("phone ends"), tried)
    }

    @Test
    fun aButtonThatCanDoNothingSaysSo() = session {
        phone.mayAct = false
        rings()
        manager.rejectCall(live)

        assertEquals(emptyList<String>(), tried)
        assertTrue(live.endFailed)

        answered()
        assertFalse("that was about the ringing", live.endFailed)
    }

    /** The system would end the one that is up, and not the one on the screen. */
    @Test
    fun aSecondCallThatRingsIsNeverEndedByThePhone() = session {
        for (type in listOf(1, 2)) {
            tried.clear()
            answered()
            post("Laura", "hang up", type = 2, key = "first")
            val first = live
            rings()
            post("Marta", "decline".takeIf { type == 1 } ?: "hang up", type = type, key = "second")
            assertEquals(CallStatus.RINGING, live.status)
            assertEquals("Marta", live.callerName)
            assertFalse(live.isSameCallAs(first))

            manager.rejectCall(live)
            pass()
            assertEquals(if (type == 1) listOf("decline") else emptyList(), tried)
            assertTrue(live.endFailed)

            over()
            up.keys.toList().forEach(::remove)
        }
    }

    @Test
    fun aSecondCallThatRingsIsAnswered() = session {
        answered()
        post("Laura", "hang up", type = 2, key = "first")
        rings()

        manager.acceptCall(live)

        assertEquals("only one can ring", listOf("phone answers"), tried)
    }

    @Test
    fun theFirstCallDoesNotLendItsNameToTheSecond() = session {
        answered()
        post("Laura", "hang up", type = 2)
        rings()
        post("Laura", "hang up", type = 2)

        assertEquals("", live.callerName)
    }

    /** One of the two is left, and nothing says which. */
    @Test
    fun afterASecondCallThePhoneEndsNothingUntilItHasBeenIdle() = session {
        answered()
        rings()
        val second = live
        answered()
        assertFalse(live.isSameCallAs(second))
        manager.endCall(second)
        manager.endCall(live)
        assertEquals(emptyList<String>(), tried)
        assertTrue(live.endFailed)

        post("Laura", "hang up", type = 2)
        manager.endCall(live)
        assertEquals("the one notification there is", listOf("hang up"), tried)

        over()
        remove()
        rings()
        manager.rejectCall(live)
        assertEquals("phone ends", tried.last())
    }

    @Test
    fun aCallThereBeforeTheSessionMayNotBeTheOnlyOne() {
        for (first in listOf(PhoneLines(UP, listOf(UP)), PhoneLines(RINGING, listOf(RINGING)), PhoneLines(UP, listOf(RINGING)))) {
            tried.clear()
            session(first) {
                if (manager.activeCall.value == null) rings()
                manager.rejectCall(live)
                assertEquals("$first", emptyList<String>(), tried)
                assertTrue(live.endFailed)
            }
        }
    }

    /** Its notification outlives it, and for a second there is nothing else to say who is left. */
    @Test
    fun theFirstCallDoesNotTakeTheNameOfTheSecondNorItsButtons() = session {
        answered()
        rings()
        post("Marta", "decline", type = 1)
        val second = live

        tellAtOnce(PhoneLines(UP, listOf(UP)))
        manager.rejectCall(second)
        manager.endCall(second)
        assertEquals("it is over", emptyList<String>(), tried)
        pass(1_001)
        assertFalse(live.isSameCallAs(second))
        assertEquals("" to CallStatus.ACTIVE, live.callerName to live.status)

        post("Laura", "hang up", type = 2)
        assertEquals("Laura", live.callerName)
    }

    @Test
    fun theFirstCallThatComesBackIsNotTheSecondThatWasHungUp() = session {
        answered()
        rings()
        answered()
        post("Marta", "hang up", type = 2)
        val second = live
        manager.endCall(second)
        assertEquals(listOf("hang up"), tried)

        post("Laura", "hang up", type = 2)
        assertFalse(live.isSameCallAs(second))
        manager.endCall(second)
        pass()

        assertEquals(listOf("hang up"), tried)
        assertFalse(live.endFailed)
    }

    /** A call that goes for a moment lets go of the audio, and the music comes back in the middle of it. */
    @Test
    fun theFirstCallStaysUntilTheNameOfTheSecondComes() = session {
        answered()
        post("Laura", "hang up", type = 2)
        val first = live
        seen.clear()

        tellAtOnce(PhoneLines(RINGING, listOf(RINGING)))
        assertTrue(live.isSameCallAs(first))
        manager.endCall(first)
        assertEquals("the one that rings is on its way", emptyList<String>(), tried)

        post("Marta", type = 1, key = "second")
        assertEquals("Marta", live.callerName)
        answered()
        over()
        assertEquals("never without a call in between", 1, seen.count { it == null })
    }

    @Test
    fun withTwoSimsBusyThePhoneEndsNothing() = session(PhoneLines(IDLE, listOf(IDLE, IDLE))) {
        tell(UP, UP, IDLE)
        tell(RINGING, UP, RINGING)
        manager.rejectCall(live)
        assertEquals(emptyList<String>(), tried)
    }

    @Test
    fun twoCallsThatOnlyShowInTheirNotificationsAreNotEndedByThePhone() = session {
        answered()
        post("Laura", type = 2, key = "first", uri = "tel:600000001")
        post("Marta", type = 2, key = "second", uri = "tel:600000002")

        manager.endCall(live)

        assertEquals(emptyList<String>(), tried)
        assertTrue(live.endFailed)
    }

    @Test
    fun aSecondCallComingInAsItIsHungUpStopsIt() = session {
        answered()
        ahead = PhoneLines(RINGING, listOf(RINGING))

        manager.endCall(live)

        assertEquals(emptyList<String>(), tried)
    }

    private companion object {
        const val DIALER = "some.phone.app"
        const val CHAT = "com.discord"
    }

    @Test
    fun `a notification that comes when its call is over does not name the next one`() = session {
        rings()
        over()
        post("Ana", "hang up", type = 2)
        now += 500
        rings()
        assertEquals("", live.callerName)
    }

    @Test
    fun pressingAgainToDeclineASecondCallNeverEndsTheFirst() = session {
        answered()
        post("Laura", "hang up", type = 2, key = "first")
        rings()
        post("Marta", "decline", key = "second")

        repeat(4) {
            manager.rejectCall(live)
            pass(600)
        }

        assertEquals("its button, once", listOf("decline"), tried)
    }

    @Test
    fun aSecondCallComingInBetweenTwoPressesStopsTheNextOne() = session {
        answered()
        manager.endCall(live)
        pass(600)
        ahead = PhoneLines(RINGING, listOf(RINGING))
        manager.endCall(live)
        pass(600)

        assertEquals(listOf("phone ends"), tried)
    }
}
