package com.opensab.domain.call

import com.opensab.logging.Log
import com.opensab.domain.audio.NoAudioFocus
import com.opensab.logging.LogSink
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The single owner of the live call.
 *
 * The platform edge translates and posts; this class decides nothing about what a call is —
 * [CallNotificationParser] does — and keeps everything about which one is live: its status, its
 * identity and its timestamp. The PHONE bit is lit on the cluster side from `activeCall`, and
 * tested there (`CallIndicatorTest`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallManagerTest {

    private val testDispatcher = UnconfinedTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    /** A fresh instance per test: the bus is owned, not a global. */
    private val bus = CallNotificationBus()

    private fun manager(nowMillis: () -> Long = { FIRST_STAMP }) = DefaultCallManager(
        notifications = bus,
        audioFocus = NoAudioFocus,
        nowMillis = nowMillis
    )

    private fun ringing(
        key: String = DIALER_KEY,
        callType: Int = 1,
        title: String? = "Laura",
        commands: CallCommands = CountingCallCommands(),
        personUri: String? = null
    ) = CallNotificationEvent.Posted(
        notification = CallNotification(
            key = key,
            packageName = "com.google.android.dialer",
            category = "call",
            template = "android.app.Notification\$CallStyle",
            callType = callType,
            title = title,
            personName = null,
            personUri = personUri
        ),
        commands = commands
    )

    @Test
    fun postingAnIncomingCallPublishesIt() = testScope.runTest {
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing())
        runCurrent()

        assertEquals("Laura", callManager.activeCall.value?.callerName)
        assertEquals(CallStatus.RINGING, callManager.activeCall.value?.status)
        assertEquals(FIRST_STAMP, callManager.activeCall.value?.timestamp)

        callManager.stop()
    }

    /**
     * The notification key does not move between RINGING and ACTIVE
     * (`0|com.google.android.dialer|1|null|10137` in both), so the
     * same call keeps its name, its number **and** its timestamp — which is what lets
     * `CallInterruptSource` re-emit one page instance for the whole call.
     */
    @Test
    fun theSameKeyWithANewStatusKeepsTheIdentity() = testScope.runTest {
        var now = FIRST_STAMP
        val callManager = manager { now }
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing(callType = 1))
        runCurrent()
        val whileRinging = callManager.activeCall.value

        now = SECOND_STAMP
        bus.post(ringing(callType = 2))
        runCurrent()
        val whileActive = callManager.activeCall.value

        assertEquals(CallStatus.RINGING, whileRinging?.status)
        assertEquals(CallStatus.ACTIVE, whileActive?.status)
        assertEquals(whileRinging?.callerName, whileActive?.callerName)
        assertEquals(whileRinging?.callerNumber, whileActive?.callerNumber)
        assertEquals(
            "The clock moved but the call did not: the timestamp is stamped once per key",
            FIRST_STAMP,
            whileActive?.timestamp
        )

        callManager.stop()
    }

    /**
     * The storm that never happens.
     *
     * A dialer reposts its call notification whenever its own UI refreshes. With the timestamp
     * stamped in the parser every repost would build a different `CallInfo`, the StateFlow would
     * emit, `CallInterruptSource` would re-emit and the engine would repaint — with the call sitting
     * perfectly still.
     */
    @Test
    fun fiftyIdenticalRepostsEmitOnce() = testScope.runTest {
        var now = FIRST_STAMP
        val callManager = manager { now }
        callManager.start(backgroundScope)
        runCurrent()

        val emissions = mutableListOf<CallInfo?>()
        backgroundScope.launch { callManager.activeCall.collect { emissions += it } }
        runCurrent()

        repeat(50) {
            bus.post(ringing())
            runCurrent()
            // The clock moves under the call precisely so that a stamped repost would show up.
            now += 1_000
        }

        assertEquals(
            "The initial null plus one call, and nothing else",
            listOf(null, CallInfo("Laura", "", CallStatus.RINGING, FIRST_STAMP, id = 1)),
            emissions
        )

        callManager.stop()
    }

    @Test
    fun aNewKeyStartsANewCall() = testScope.runTest {
        var now = FIRST_STAMP
        val callManager = manager { now }
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing())
        runCurrent()
        val first = callManager.activeCall.value

        now = SECOND_STAMP
        bus.post(ringing(key = OTHER_KEY, title = "Marta"))
        runCurrent()
        val second = callManager.activeCall.value

        assertEquals("Marta", second?.callerName)
        assertEquals(SECOND_STAMP, second?.timestamp)
        assertNotSame(first, second)

        callManager.stop()
    }

    /**
     * The one way a call ends here, and it is deliberately not "the notification left the shade":
     * [CallNotificationEvent.Removed] means the key stopped being a live call, however it stopped.
     * Google Dialer answers a rejection by re-posting the very same key without its `CallStyle` and
     * retires nothing, and the edge announces that by key like any other ending. Read as "left the
     * shade", the cluster sat on a ringing call for six and a half minutes.
     */
    @Test
    fun removalOfTheCurrentKeyClearsTheCall() = testScope.runTest {
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing())
        runCurrent()

        bus.post(CallNotificationEvent.Removed(DIALER_KEY))
        runCurrent()

        assertNull(callManager.activeCall.value)

        callManager.stop()
    }

    @Test
    fun removalOfAnotherKeyLeavesTheCallAlone() = testScope.runTest {
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing())
        runCurrent()

        bus.post(CallNotificationEvent.Removed(OTHER_KEY))
        runCurrent()

        assertEquals("Laura", callManager.activeCall.value?.callerName)

        callManager.stop()
    }

    /**
     * A second call over a live one takes the screen; when it goes, the first is still live and
     * comes back, with its own commands. Forgetting it gave the music back in the middle of a call.
     */
    @Test
    fun removingTheNewerOfTwoLiveCallsFallsBackToTheOlderOne() = testScope.runTest {
        var now = FIRST_STAMP
        val callManager = manager { now }
        callManager.start(backgroundScope)
        runCurrent()
        val firstCommands = CountingCallCommands()

        bus.post(ringing(commands = firstCommands))
        runCurrent()
        now = SECOND_STAMP
        bus.post(ringing(key = OTHER_KEY, title = "Marta"))
        runCurrent()
        bus.post(CallNotificationEvent.Removed(OTHER_KEY))
        runCurrent()

        assertEquals("Laura", callManager.activeCall.value?.callerName)
        assertEquals(FIRST_STAMP, callManager.activeCall.value?.timestamp)
        callManager.acceptCall(callManager.activeCall.value!!)
        assertEquals(1, firstCommands.answers)

        callManager.stop()
    }

    @Test
    fun removingTheOlderOfTwoLiveCallsLeavesTheNewerOnScreen() = testScope.runTest {
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing())
        runCurrent()
        bus.post(ringing(key = OTHER_KEY, title = "Marta"))
        runCurrent()
        bus.post(CallNotificationEvent.Removed(DIALER_KEY))
        runCurrent()
        bus.post(CallNotificationEvent.Removed(OTHER_KEY))
        runCurrent()

        assertNull(callManager.activeCall.value)

        callManager.stop()
    }

    /** The dialer's missed-call notification travels the same bus and must move nothing. */
    @Test
    fun aNotificationTheParserRejectsDoesNotTouchTheState() = testScope.runTest {
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing())
        runCurrent()
        val live = callManager.activeCall.value

        bus.post(
            CallNotificationEvent.Posted(
                notification = CallNotification(
                    key = "0|com.google.android.dialer|1|MissedCall_content://call_log/calls/2|10137",
                    packageName = "com.google.android.dialer",
                    category = "missed_call",
                    template = null,
                    callType = null,
                    title = "Laura",
                    personName = null,
                    personUri = null
                ),
                commands = CountingCallCommands()
            )
        )
        runCurrent()

        assertSame(live, callManager.activeCall.value)

        callManager.stop()
    }

    @Test
    fun listenerDisconnectedClearsTheCall() = testScope.runTest {
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing())
        runCurrent()

        bus.post(CallNotificationEvent.ListenerDisconnected)
        runCurrent()

        assertNull(callManager.activeCall.value)

        callManager.stop()
    }

    @Test
    fun answerRoutesToTheCommandsThatCameWithTheCall() = testScope.runTest {
        val commands = CountingCallCommands()
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing(commands = commands))
        runCurrent()

        callManager.acceptCall(callManager.activeCall.value!!)

        assertEquals(1, commands.answers)
        assertEquals(0, commands.rejects)
        assertEquals(0, commands.disconnects)

        callManager.stop()
    }

    @Test
    fun rejectAndDisconnectRouteToTheirOwnCommands() = testScope.runTest {
        val commands = CountingCallCommands()
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing(commands = commands))
        runCurrent()

        callManager.rejectCall(callManager.activeCall.value!!)
        callManager.endCall(callManager.activeCall.value!!)

        assertEquals(0, commands.answers)
        assertEquals(1, commands.rejects)
        assertEquals(1, commands.disconnects)

        callManager.stop()
    }

    /** Hanging up on the phone a moment before pressing SELECT on the handlebar. */
    @Test
    fun commandsAfterTheCallIsGoneDoNothing() = testScope.runTest {
        val commands = CountingCallCommands()
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing(commands = commands))
        runCurrent()
        val shown = callManager.activeCall.value!!
        bus.post(CallNotificationEvent.Removed(DIALER_KEY))
        runCurrent()

        callManager.acceptCall(shown)
        callManager.rejectCall(shown)
        callManager.endCall(shown)

        assertEquals(0, commands.answers)
        assertEquals(0, commands.rejects)
        assertEquals(0, commands.disconnects)

        callManager.stop()
    }

    /** The same person, the same notification and the same instant: still another call. */
    @Test
    fun commandsForACallThatIsOverDoNotReachTheNextOne() = testScope.runTest {
        val next = CountingCallCommands()
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()
        bus.post(ringing())
        runCurrent()
        val shown = callManager.activeCall.value!!
        bus.post(CallNotificationEvent.Removed(DIALER_KEY))
        bus.post(ringing(commands = next))
        runCurrent()

        callManager.acceptCall(shown)
        callManager.rejectCall(shown)

        assertEquals(0, next.answers + next.rejects)
        callManager.rejectCall(callManager.activeCall.value!!)
        assertEquals(1, next.rejects)

        callManager.stop()
    }

    /** Answered on the headset just as the rider rejects it: they want it over, and only hanging up does that now. */
    @Test
    fun rejectingACallSinceAnsweredHangsItUp() = testScope.runTest {
        val commands = CountingCallCommands()
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()
        bus.post(ringing(commands = CountingCallCommands()))
        runCurrent()
        val shown = callManager.activeCall.value!!
        bus.post(ringing(callType = 2, commands = commands))
        runCurrent()

        callManager.acceptCall(shown)
        assertEquals(0, commands.answers)
        callManager.rejectCall(shown)

        assertEquals(1, commands.disconnects)
        assertEquals(0, commands.rejects)

        callManager.stop()
    }

    /** What the bus says of one notification that several calls go through, and what the manager makes of it. */
    private fun oneNotification(scenario: suspend TestScope.(post: (Int, CallCommands) -> CallInfo) -> Unit) = testScope.runTest {
        var now = FIRST_STAMP
        val callManager = manager { now }
        callManager.start(backgroundScope)
        runCurrent()
        scenario { callType, commands ->
            now += 1_000
            bus.post(ringing(callType = callType, title = null, commands = commands))
            runCurrent()
            callManager.activeCall.value!!
        }
        callManager.stop()
    }

    private fun handles(answer: String? = null, decline: String? = null, hangUp: String? = null) =
        PendingIntentCallCommands(answer, decline, hangUp, fallback = null) {}

    @Test
    fun anActiveCallThatRingsIsAnotherOne() = oneNotification { post ->
        val sameHandles = handles(answer = "answer", decline = "decline", hangUp = "hang up")
        val active = post(2, sameHandles)

        val incoming = post(1, sameHandles)

        assertFalse(incoming.isSameCallAs(active))
        assertNotEquals(active.timestamp, incoming.timestamp)
    }

    /** It may be the one coming in, answered, or the one it covered, back: nothing says which. */
    @Test
    fun whatFollowsACallThatCoveredAnotherIsNeitherOfThem() = oneNotification { post ->
        val covered = post(2, CountingCallCommands())
        val incoming = post(1, CountingCallCommands())

        val next = post(2, CountingCallCommands())

        assertFalse(next.isSameCallAs(covered))
        assertFalse(next.isSameCallAs(incoming))
        assertFalse("nor is the one after", post(2, CountingCallCommands()).isSameCallAs(next))
    }

    @Test
    fun aCoveredCallIsBackIfItHasTheSameHangUpHandle() = oneNotification { post ->
        val covered = post(2, handles(hangUp = "first"))
        val incoming = post(1, handles(answer = "answer", decline = "decline"))

        val back = post(2, handles(hangUp = "first"))

        assertEquals(covered, back)
        assertFalse(post(1, handles(answer = "answer", decline = "decline")).isSameCallAs(incoming))
    }

    @Test
    fun aCallThatCoveredAnotherIsTheSameWhileItsHandlesAre() = oneNotification { post ->
        post(2, handles(hangUp = "first"))
        val incoming = post(1, handles(answer = "answer", decline = "decline"))

        assertEquals(incoming, post(1, handles(answer = "answer", decline = "decline")))
        val another = post(1, handles(answer = "answer 2", decline = "decline 2"))
        assertFalse(another.isSameCallAs(incoming))

        val answered = post(2, handles(hangUp = "second"))
        assertFalse(answered.isSameCallAs(another))
        assertEquals(answered, post(2, handles(hangUp = "second")))
        assertFalse("the first one, back", post(2, handles(hangUp = "first")).isSameCallAs(answered))
    }

    @Test
    fun handlesThatAreMissingProveNothing() = oneNotification { post ->
        val covered = post(2, handles())
        val incoming = post(1, handles())

        assertFalse(post(1, handles()).isSameCallAs(incoming))
        assertFalse(post(2, handles()).isSameCallAs(covered))
    }

    /** A dialler that sends the same handles for every call: they match both, so they settle nothing. */
    @Test
    fun handlesThatMatchBothCallsProveNothing() = oneNotification { post ->
        val alike = handles(answer = "answer", decline = "decline", hangUp = "hang up")
        val covered = post(2, alike)
        val incoming = post(1, alike)
        assertEquals("only one of them was ringing", incoming, post(1, alike))

        val next = post(2, alike)

        assertFalse(next.isSameCallAs(incoming))
        assertFalse(next.isSameCallAs(covered))
    }

    /** Handles that a dialler shares between incoming calls do not make two callers one, not even once the name is back. */
    @Test
    fun anotherNameOrNumberInASharedNotificationIsAnotherCall() = testScope.runTest {
        for ((title, uri) in listOf("Marta" to null, "Laura" to "tel:600111222")) {
            val alike = handles(answer = "answer", decline = "decline")
            val callManager = manager()
            callManager.start(backgroundScope)
            runCurrent()
            bus.post(ringing(callType = 2, title = null))
            bus.post(ringing(commands = alike))
            runCurrent()
            val first = callManager.activeCall.value!!

            bus.post(ringing(title = title, personUri = uri, commands = alike))
            runCurrent()
            val second = callManager.activeCall.value!!
            bus.post(ringing(commands = alike))
            runCurrent()
            val third = callManager.activeCall.value!!

            assertEquals("$title $uri", 3, setOf(first.id, second.id, third.id).size)
            assertFalse("$title $uri", third.isSameCallAs(first))

            bus.post(CallNotificationEvent.Removed(DIALER_KEY))
            runCurrent()
            callManager.stop()
        }
    }

    @Test
    fun aNameFoundLateInANotificationOfOneCallKeepsTheCall() = testScope.runTest {
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()
        bus.post(ringing(title = null))
        runCurrent()
        val unnamed = callManager.activeCall.value!!

        bus.post(ringing(title = "Laura"))
        runCurrent()

        assertEquals(unnamed.copy(callerName = "Laura"), callManager.activeCall.value)

        callManager.stop()
    }

    /** The one it covered is still on, but this notification no longer says how to hang it up. */
    @Test
    fun aCallCoveredInItsOwnNotificationGetsNoCommand() = testScope.runTest {
        val covered = CountingCallCommands()
        val incoming = CountingCallCommands()
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()
        bus.post(ringing(callType = 2, title = null, commands = covered))
        runCurrent()
        val shown = callManager.activeCall.value!!
        bus.post(ringing(title = null, commands = incoming))
        runCurrent()

        callManager.endCall(shown)
        callManager.rejectCall(shown)

        assertEquals(0, covered.disconnects + covered.rejects + incoming.disconnects + incoming.rejects)

        callManager.stop()
    }

    @Test
    fun aNotificationUnderAnotherTellsItsCallsApartToo() = testScope.runTest {
        val incoming = CountingCallCommands()
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()
        bus.post(ringing(callType = 2, title = null))
        runCurrent()
        val shown = callManager.activeCall.value!!
        bus.post(ringing(key = OTHER_KEY, title = "Marta"))
        bus.post(ringing(title = null, commands = incoming))
        runCurrent()

        callManager.endCall(shown)
        assertEquals(0, incoming.disconnects)

        bus.post(CallNotificationEvent.Removed(OTHER_KEY))
        runCurrent()
        callManager.rejectCall(callManager.activeCall.value!!)
        assertEquals(1, incoming.rejects)

        callManager.stop()
    }

    @Test
    fun aCallUnderAnotherCanStillBeHungUp() = testScope.runTest {
        val commands = CountingCallCommands()
        val waiting = CountingCallCommands()
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()
        bus.post(ringing(callType = 2, commands = commands))
        runCurrent()
        val shown = callManager.activeCall.value!!
        bus.post(ringing(key = OTHER_KEY, title = "Marta", commands = waiting))
        runCurrent()

        callManager.endCall(shown)

        assertEquals(1, commands.disconnects)
        assertEquals(0, waiting.disconnects + waiting.rejects)

        callManager.stop()
    }

    @Test
    fun eventsAfterStopDoNotMoveTheState() = testScope.runTest {
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()

        callManager.stop()
        bus.post(ringing())
        runCurrent()

        assertNull(callManager.activeCall.value)
    }

    /**
     * A ride that starts an hour after the only call of the day ended. The manager starts with the
     * session, long after that call's notifications were posted and retired, and must not rebuild
     * it: no `Call from` in the log, and [DefaultCallManager.activeCall] never leaves `null` — a
     * single non-null value lights PHONE, takes the audio focus and mounts the call page.
     */
    @Test
    fun startingAfterACallEndedNeverPublishesIt() = testScope.runTest {
        bus.post(ringing(callType = 1))
        bus.post(ringing(callType = 1))
        bus.post(CallNotificationEvent.Removed(DIALER_KEY))
        bus.post(ringing(callType = 2))
        bus.post(ringing(callType = 2))
        bus.post(CallNotificationEvent.Removed(DIALER_KEY))
        repeat(5) { bus.post(CallNotificationEvent.Removed("$OTHER_KEY-$it")) }

        val lines = mutableListOf<String>()
        val sink = LogSink { _, _, message, args ->
            lines += if (args.isEmpty()) message.orEmpty() else String.format(message.orEmpty(), *args)
        }
        Log.install(sink)
        try {
            val callManager = manager()
            val values = mutableListOf<CallInfo?>()
            backgroundScope.launch { callManager.activeCall.collect { values += it } }
            callManager.start(backgroundScope)
            runCurrent()

            // The log is the only observable of the flicker: `activeCall` is a StateFlow and
            // conflates a dead call set and cleared in one pass, so `values` stays `[null]` even
            // when the call was rebuilt. Do not drop the log check in favour of `values`.
            assertEquals(listOf<CallInfo?>(null), values)
            assertTrue(lines.none { it.startsWith("Call ") })

            callManager.stop()
        } finally {
            Log.uninstall(sink)
        }
    }

    /**
     * The session thread busy while the phone posts: the manager's collector has subscribed but does
     * not run until a hundred other notifications and the end of the call are behind it. The call
     * must still end, or PHONE, the page and the audio focus stay up for a call nobody is on.
     */
    @Test
    fun aCallThatEndsWhileTheCollectorIsFarBehindStillEnds() = runTest {
        val callManager = manager()
        callManager.start(backgroundScope)
        runCurrent()

        bus.post(ringing())
        repeat(100) { bus.post(CallNotificationEvent.Removed("$OTHER_KEY-$it")) }
        bus.post(CallNotificationEvent.Removed(DIALER_KEY))
        runCurrent()

        assertNull(callManager.activeCall.value)

        callManager.stop()
    }

    @Test
    fun callLogsKeepAnchorWithoutLeakingCallerOrKey() = runTest {
        val lines = mutableListOf<String>()
        val sink = LogSink { _, _, message, args ->
            lines += if (args.isEmpty()) message.orEmpty() else String.format(message.orEmpty(), *args)
        }
        Log.install(sink)
        try {
            val callManager = manager()
            callManager.start(backgroundScope)
            runCurrent()

            bus.post(ringing(title = "Maria Secret +34600111222"))
            runCurrent()
            bus.post(CallNotificationEvent.Removed(DIALER_KEY))
            runCurrent()
            callManager.stop()

            assertTrue("expected Call from anchor in logs: $lines", lines.any { it.contains("Call from ") })
            assertTrue("expected Call ... is gone anchor in logs: $lines", lines.any { it == "Call [redacted] is gone" })
            assertTrue("caller name leaked in logs: $lines", lines.none { it.contains("Maria Secret") })
            assertTrue("caller number leaked in logs: $lines", lines.none { it.contains("+34600111222") })
            assertTrue("notification key leaked in logs: $lines", lines.none { it.contains(DIALER_KEY) })
        } finally {
            Log.uninstall(sink)
        }
    }

    private class CountingCallCommands : CallCommands {
        var answers = 0
        var rejects = 0
        var disconnects = 0

        override fun answer(): Boolean {
            answers++
            return true
        }
        override fun reject(): Boolean {
            rejects++
            return true
        }
        override fun disconnect(): Boolean {
            disconnects++
            return true
        }
    }

    private companion object {
        const val DIALER_KEY = "0|com.google.android.dialer|1|null|10137"
        const val OTHER_KEY = "0|com.whatsapp|1|null|10222"
        const val FIRST_STAMP = 1_700_000_000_000L
        const val SECOND_STAMP = 1_700_000_030_000L
    }
}
