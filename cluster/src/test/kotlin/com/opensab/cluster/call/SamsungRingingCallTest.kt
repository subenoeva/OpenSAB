package com.opensab.cluster.call

import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.NoAudioFocus
import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.call.CallShade
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.DefaultCallManager
import com.opensab.domain.call.LineState
import com.opensab.domain.call.PhoneCalls
import com.opensab.domain.call.PhoneLines
import com.opensab.domain.message.MessageNotificationBus
import com.opensab.domain.nav.NavigationNotificationBus
import com.opensab.domain.notifications.ListenedNotification
import com.opensab.domain.notifications.ListenedNotification.Companion.EXTRA_CALL_TYPE
import com.opensab.domain.notifications.ListenedNotification.Companion.EXTRA_TITLE
import com.opensab.domain.notifications.NotificationDispatcher
import com.opensab.domain.speech.SpeechRequest
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A phone call that rings on One UI, from its notifications to the handlebar. Its call screen posts it as a
 * call that is up, three times alike, and the hang up button it brings ends nothing while it rings.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SamsungRingingCallTest {

    private val orders = mutableListOf<String>()
    private val state = MutableStateFlow<PhoneLines?>(linesOf(LineState.IDLE))

    /** Whether the phone does as it is told. */
    private var obeys = true

    private val phone = object : PhoneCalls {
        override fun mayActOnCallsOf(packageName: String) = packageName == CALL_SCREEN
        override val mayAct = true
        override fun answerRingingCall() = order("telecom answers", LineState.UP)
        override fun endCall() = order("telecom ends", LineState.IDLE)
        override val lines = state
        override fun linesNow() = state.value
        private fun order(name: String, then: LineState): Boolean {
            orders += name
            if (obeys) phoneIs(then)
            return true
        }
    }

    private val bus = CallNotificationBus(shadeReads = Dispatchers.Unconfined)
    private val dispatcher = NotificationDispatcher<String, String>(
        callBus = bus,
        messageBus = MessageNotificationBus(),
        navigationBus = NavigationNotificationBus(),
        arrowReferences = { emptyMap() },
        interceptNavigation = { false },
        sendIntent = { orders += it },
        isOfThePhone = { it == CALL_SCREEN },
        fireStop = {},
        sendReply = { _, _, _ -> false }
    )
    private var shown: ListenedNotification<String, String>? = null
    private val calls = DefaultCallManager(bus, NoAudioFocus, phone, nowMillis = { clock.testScheduler.currentTime })
    private val page = CallPageProvider(calls.activeCall, englishClusterText, calls, volumeSource = null)
    private val statuses = mutableListOf<CallStatus?>()
    private lateinit var clock: TestScope

    private fun linesOf(line: LineState) = PhoneLines(line, mapOf(1 to line))

    private fun phoneIs(line: LineState) {
        state.value = linesOf(line)
    }

    /** What the call screen posts, always the same: type 2, with nothing but a button to hang up. */
    private fun post() {
        val notification = ListenedNotification<String, String>(
            key = "0|$CALL_SCREEN|1|null|1000",
            packageName = CALL_SCREEN,
            postTimeMillis = clock.testScheduler.currentTime,
            category = "call",
            template = "android.app.Notification\$CallStyle",
            isOngoing = true,
            texts = mapOf(EXTRA_TITLE to "Laura"),
            ints = mapOf(EXTRA_CALL_TYPE to 2),
            hangUpIntent = "button hangs up"
        )
        shown = notification
        dispatcher.onPosted(notification) { null }
        clock.runCurrent()
    }

    private fun pass(millis: Long) {
        clock.advanceTimeBy(millis)
        clock.runCurrent()
    }

    private fun press(id: FunctionId) {
        page.onInput(id)
        clock.runCurrent()
    }

    private fun session(block: () -> Unit) = runTest(UnconfinedTestDispatcher()) {
        clock = this
        bus.shade = CallShade { dispatcher.callsIn(listOfNotNull(shown).asSequence()) }
        calls.start(backgroundScope)
        backgroundScope.launch { calls.activeCall.collect { statuses += it?.status } }
        runCurrent()
        pass(5_000)
        block()
        calls.stop()
    }

    /** The three posts, as far apart as they came, and the wait until the rider first pressed. */
    private fun rings(stateComesFirst: Boolean = true) {
        if (stateComesFirst) phoneIs(LineState.RINGING)
        pass(221)
        post()
        if (!stateComesFirst) phoneIs(LineState.RINGING)
        pass(4)
        post()
        pass(2_277)
        post()
        pass(2_000)
    }

    private fun assertShowsAnIncomingCall() {
        val screen = page.render(1) as ProjectionFrame.LiveScreen
        assertEquals("Laura", screen.contentTextLine1)
        assertEquals("Ringing", screen.contentTextLine2)
        val enabled = page.mirror().actions.filter { it.enabled }.map { it.token }
        assertTrue(enabled.containsAll(listOf(MirrorActionToken.ACCEPT_CALL, MirrorActionToken.REJECT_CALL)))
        assertEquals("never up, and one call", listOf(null, CallStatus.RINGING), statuses.distinct())
    }

    @Test
    fun `it shows as an incoming call to answer or decline`() = session {
        rings()
        assertShowsAnIncomingCall()
        assertEquals(emptyList<String>(), orders)
    }

    @Test
    fun `it shows the same when the notification is ahead of the state of the phone`() = session {
        rings(stateComesFirst = false)
        assertShowsAnIncomingCall()
    }

    @Test
    fun `SELECT answers it through Telecom, once however many times it is pressed, and it is then up`() = session {
        rings()
        // Once it is up the same key ends it, and the engine is what keeps a second press from doing so.
        repeat(9) {
            if (calls.activeCall.value?.status == CallStatus.RINGING) press(FunctionId.SELECT)
            pass(330)
        }
        assertEquals(listOf("telecom answers"), orders)
        assertEquals("In Call", (page.render(1) as ProjectionFrame.LiveScreen).contentTextLine2)
        assertEquals(listOf(null, CallStatus.RINGING, CallStatus.ACTIVE), statuses.distinct())
    }

    @Test
    fun `BACK declines it through Telecom and leaves its button alone`() = session {
        rings()
        press(FunctionId.BACK)
        assertEquals(listOf("telecom ends"), orders)
        assertNull(calls.activeCall.value)
    }

    @Test
    fun `answered on the phone itself it turns into a call that is up, and SELECT hangs it up through Telecom`() = session {
        rings()
        phoneIs(LineState.UP)
        pass(100)
        assertEquals(CallStatus.ACTIVE, calls.activeCall.value?.status)
        press(FunctionId.SELECT)
        assertEquals(listOf("telecom ends"), orders)
        assertNull(calls.activeCall.value)
    }

    @Test
    fun `if the phone does not decline it the dash says so`() = session {
        obeys = false
        rings()
        press(FunctionId.BACK)
        pass(6_000)
        assertEquals("telecom ends", orders.first())
        assertEquals("End on phone", (page.render(1) as ProjectionFrame.LiveScreen).contentTextLine2)
        assertEquals(CallStatus.RINGING, calls.activeCall.value?.status)
    }

    /** The button of the notification is sent without an error and ends nothing, so it settles nothing either. */
    @Test
    fun `every BACK tries Telecom again while the call goes on`() = session {
        obeys = false
        rings()
        for (untilNext in listOf(2_789L, 1_784L, 621L)) {
            press(FunctionId.BACK)
            pass(untilNext)
        }
        assertEquals(3, orders.count { it == "telecom ends" })
        assertEquals("the button only once", 1, orders.count { it == "button hangs up" })
        obeys = true
        press(FunctionId.BACK)
        assertEquals("telecom ends", orders.last())
        assertNull(calls.activeCall.value)
    }

    @Test
    fun `pressing BACK over and over does not put off saying that the call goes on`() = session {
        obeys = false
        rings()
        repeat(12) {
            press(FunctionId.BACK)
            pass(500)
            if (calls.activeCall.value?.endFailed == true) return@session
        }
        throw AssertionError("never said")
    }

    /** The type of a call that is answered is right, so losing the lines leaves it as it was. */
    @Test
    fun `it is announced once though the phone stops telling and tells again`() = session {
        val said = mutableListOf<List<SpeechRequest>>()
        clock.backgroundScope.launch { page.speech.collect { said += it } }
        rings()
        assertEquals(1, said.size)
        phoneIs(LineState.UP)
        state.value = null
        pass(1_000)
        assertEquals("In Call", (page.render(1) as ProjectionFrame.LiveScreen).contentTextLine2)
        phoneIs(LineState.UP)
        pass(1_000)

        assertEquals("one announcement and its end", 2, said.size)
        assertEquals(CallStatus.ACTIVE, calls.activeCall.value?.status)
    }

    private companion object {
        const val CALL_SCREEN = "com.samsung.android.incallui"
    }
}
