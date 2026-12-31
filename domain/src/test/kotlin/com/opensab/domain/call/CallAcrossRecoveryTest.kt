package com.opensab.domain.call

import com.opensab.domain.audio.AudioFocusKind
import com.opensab.domain.audio.RecordingAudioFocus
import com.opensab.domain.call.LineState.IDLE
import com.opensab.domain.call.LineState.RINGING
import com.opensab.domain.call.LineState.UP
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext

/** A session ends because its link was lost, and another one takes its place: the call in between is one call. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallAcrossRecoveryTest {

    /** Who tells of the call: the system, or nobody but the notification of an app. */
    private enum class Teller { PHONE, APP }

    private class Rig(private val test: TestScope, private val teller: Teller, watches: Boolean = true) {
        val focus = RecordingAudioFocus()
        val tried = mutableListOf<String>()
        val bus = CallNotificationBus(shadeReads = Dispatchers.Unconfined)
        private val told = Channel<PhoneLines?>(Channel.UNLIMITED)
        private var stated: PhoneLines? = null
        private val up = LinkedHashMap<String, CallNotificationEvent.Posted>()

        private val phone = object : PhoneCalls {
            override val mayAct = true
            override fun mayActOnCallsOf(packageName: String) = true
            override fun answerRingingCall() = tried.add("phone answers")
            override fun endCall() = tried.add("phone ends")
            override val lines = told.receiveAsFlow()
            override fun linesNow() = stated
        }

        private inner class Buttons : CallCommands {
            override fun answer() = tried.add("answer")
            override fun reject() = tried.add("decline")
            override fun disconnect() = tried.add("hang up")
            override fun hasSameHandlesAs(other: CallCommands) = other is Buttons
        }

        val calls = DefaultCallManager(
            bus, focus, phone,
            watchScope = test.backgroundScope.takeIf { watches },
            nowMillis = { test.testScheduler.currentTime }
        )
        val live: CallInfo? get() = calls.activeCall.value
        val seen = mutableListOf<CallInfo?>()
        private var session: CoroutineScope = newSession()

        init {
            bus.shade = CallShade { up.values.toList() }
        }

        private fun newSession() = test.backgroundScope + Job()

        fun begin() {
            say(IDLE)
            calls.start(session)
            pass()
            test.backgroundScope.launch { calls.activeCall.collect { seen += it } }
            test.runCurrent()
        }

        /** As the controller does it: the participants first, and then the scope. */
        fun loseLink() {
            calls.detach()
            session.cancel()
        }

        fun comeBack() {
            session = newSession()
            calls.resume(session)
            test.runCurrent()
        }

        fun pass(millis: Long = 2_000) {
            test.advanceTimeBy(millis)
            test.runCurrent()
        }

        private fun say(state: LineState) {
            stated = PhoneLines(state, mapOf(1 to state)).takeIf { teller == Teller.PHONE }
            told.trySend(stated)
        }

        /** Nobody has got to it when this returns. */
        fun rings(name: String? = "Ana") {
            say(RINGING)
            post(name, callType = 1)
        }

        fun isAnswered(name: String? = "Ana") {
            say(UP)
            post(name, callType = 2)
        }

        fun isOver() {
            say(IDLE)
            up.remove(KEY)
            bus.post(CallNotificationEvent.Removed(KEY))
        }

        private fun post(name: String?, callType: Int) = bus.post(
            CallNotificationEvent.Posted(
                CallNotification(
                    KEY, "app", "call", "android.app.Notification\$CallStyle", callType, name, name, null,
                    isOfThePhone = teller == Teller.PHONE
                ),
                Buttons()
            ).also { up[KEY] = it }
        )
    }

    private fun whoeverTells(watches: Boolean = true, scenario: TestScope.(Rig) -> Unit) {
        for (teller in Teller.entries) runTest {
            val rig = Rig(this, teller, watches)
            rig.begin()
            scenario(rig)
        }
    }

    @Test
    fun aCallStillRingingIsTheSameOneAfterTheCut() = whoeverTells { rig ->
        rig.rings()
        rig.pass()
        val before = rig.live!!
        rig.seen.clear()

        rig.loseLink()
        rig.pass(30_000)
        rig.comeBack()
        rig.pass()

        assertEquals(before, rig.live)
        assertEquals(emptyList<CallInfo?>(), rig.seen)
    }

    @Test
    fun aCallAnsweredDuringTheCutIsTheSameOne() = whoeverTells { rig ->
        rig.rings()
        rig.pass()
        val before = rig.live!!

        rig.loseLink()
        rig.isAnswered()
        rig.pass()
        assertEquals(CallStatus.ACTIVE, rig.live?.status)
        rig.comeBack()

        assertEquals(CallStatus.ACTIVE, rig.live?.status)
        assertEquals(before.id, rig.live?.id)
        assertEquals(before.timestamp, rig.live?.timestamp)
    }

    @Test
    fun aCallThatEndsDuringTheCutIsOver() = whoeverTells { rig ->
        rig.rings()
        rig.pass()

        rig.loseLink()
        rig.isOver()
        rig.pass()

        assertNull(rig.live)
        rig.comeBack()
        assertNull(rig.live)
    }

    @Test
    fun theSamePersonCallingAgainDuringTheCutIsAnotherCall() {
        for (name in listOf("Ana", null)) whoeverTells { rig ->
            rig.rings(name)
            rig.pass()
            val before = rig.live!!

            rig.loseLink()
            rig.isOver()
            rig.rings(name)
            rig.pass()
            rig.comeBack()

            assertEquals(CallStatus.RINGING, rig.live?.status)
            assertEquals(before.callerName, rig.live?.callerName)
            assertNotEquals(before.id, rig.live?.id)
        }
    }

    @Test
    fun nothingToldDuringTheChangeOfHandsIsLost() = whoeverTells { rig ->
        rig.rings("Ana")
        rig.pass()
        rig.seen.clear()

        rig.isOver()
        rig.calls.detach()
        rig.rings("Leo")
        rig.comeBack()
        rig.isAnswered("Leo")
        rig.pass()

        assertEquals("Leo", rig.live?.callerName)
        assertEquals(CallStatus.ACTIVE, rig.live?.status)
        assertEquals("Ana never comes back", 1, rig.seen.mapNotNull { it?.id }.distinct().size)
        rig.isOver()
        rig.calls.detach()
        rig.pass()
        assertNull(rig.live)
    }

    @Test
    fun aNameStillExpectedWhenTheLinkIsLostIsWaitedForAnew() = runTest {
        val rig = Rig(this, Teller.PHONE)
        rig.begin()
        rig.rings(name = null)
        rig.pass(500)
        assertNull(rig.live)

        rig.loseLink()
        rig.pass(999)
        assertNull(rig.live)
        rig.pass(1)

        assertEquals(CallStatus.RINGING, rig.live?.status)
    }

    @Test
    fun theAudioFocusIsHeldThroughTheCut() = whoeverTells { rig ->
        rig.rings()
        rig.pass()
        rig.loseLink()
        rig.pass(10_000)
        rig.comeBack()
        rig.pass()
        assertEquals(listOf(AudioFocusKind.TRANSIENT), rig.focus.requests)
        assertEquals(emptyList<AudioFocusKind>(), rig.focus.abandoned)

        rig.isOver()
        rig.pass()
        assertEquals(1, rig.focus.requests.size)
        assertEquals(listOf(AudioFocusKind.TRANSIENT), rig.focus.abandoned)
    }

    @Test
    fun anOrderUnderWayDiesWithItsSession() = whoeverTells { rig ->
        rig.rings()
        rig.pass()
        rig.calls.acceptCall(rig.live!!)
        runCurrent()
        assertEquals(1, rig.tried.size)

        rig.loseLink()
        rig.pass(10_000)
        rig.comeBack()
        rig.pass(10_000)

        assertEquals("the other way of answering is not tried", 1, rig.tried.size)
        assertEquals("nor is anybody told that it failed", false, rig.live?.answerFailed)
    }

    /** The thread of the session is busy, so it has heard and not dealt with it yet. */
    @Test
    fun anOrderComesAfterWhatHasBeenToldBeforeIt() = whoeverTells { rig ->
        val waiting = mutableListOf<Runnable>()
        val busy = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                waiting += block
            }
        }
        rig.rings()
        rig.pass()
        val call = rig.live!!
        rig.loseLink()
        rig.calls.resume(backgroundScope + busy)

        rig.isOver()
        rig.pass()
        rig.calls.rejectCall(call)

        assertTrue(waiting.isNotEmpty())
        assertEquals(emptyList<String>(), rig.tried)
        assertNull(rig.live)
    }

    @Test
    fun noOrderIsTakenDuringTheCut() = whoeverTells { rig ->
        rig.rings()
        rig.pass()
        val call = rig.live!!

        rig.loseLink()
        rig.calls.acceptCall(call)
        rig.calls.rejectCall(call)
        rig.calls.endCall(call)
        rig.pass(10_000)
        assertEquals(emptyList<String>(), rig.tried)

        rig.comeBack()
        rig.calls.acceptCall(call)
        runCurrent()
        assertEquals("and the next session takes them again", 1, rig.tried.size)
    }

    @Test
    fun givingUpForgetsTheCalls() = whoeverTells { rig ->
        rig.rings()
        rig.pass()
        rig.loseLink()
        rig.pass()

        thread { rig.calls.stop() }.join()
        assertNull(rig.live)
        assertEquals(emptyList<AudioFocusKind>(), rig.focus.held)

        rig.rings("Leo")
        rig.pass(10_000)
        assertNull(rig.live)
        assertEquals(1, rig.focus.requests.size)
    }

    @Test
    fun withoutAWatchScopeDetachingIsStopping() = whoeverTells(watches = false) { rig ->
        rig.rings()
        rig.pass()
        val before = rig.live!!

        rig.loseLink()
        assertNull(rig.live)
        rig.rings()
        rig.comeBack()
        rig.pass()

        assertTrue(rig.live != null)
        assertNotEquals(before.id, rig.live?.id)
    }

    private companion object {
        const val KEY = "k"
    }
}
