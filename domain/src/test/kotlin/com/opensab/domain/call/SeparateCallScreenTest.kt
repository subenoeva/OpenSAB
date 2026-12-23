package com.opensab.domain.call

import com.opensab.domain.audio.NoAudioFocus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A phone whose call screen is an app of its own, and posts every call as one that is up already: the one
 * that rings, the one dialled and the one being talked on, with a button to hang up at most.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SeparateCallScreenTest {

    private val bus = CallNotificationBus(shadeReads = Dispatchers.Unconfined)
    private val sound = MutableStateFlow(CallAudio.NORMAL)
    private val up = LinkedHashMap<String, CallNotificationEvent.Posted>()
    private var readable = true
    private var clock = 100L

    /** What the system says when asked, if it is ahead of what the manager has been told. */
    private var soundWhenRead: CallAudio? = null

    private val tried = mutableListOf<String>()

    private val phone = object : PhoneCalls {
        var allowed = true
        var takes = true
        override val audio = sound
        override fun mayActOnCallsOf(packageName: String) = allowed && packageName == SCREEN
        override fun answerRingingCall(): Boolean {
            tried += "phone answers"
            return takes
        }
        override fun endCall(): Boolean {
            tried += "phone ends"
            return takes
        }
    }

    private inner class Buttons(private vararg val names: String) : CallCommands {
        override val canReject = "decline" in names
        override val canDisconnect = "hang up" in names
        override val hasHandles = names.isNotEmpty()
        override fun answer() = press("answer")
        override fun reject() = press("decline")
        override fun disconnect() = press("hang up")
        override fun hasSameHandlesAs(other: CallCommands) =
            hasHandles && other is Buttons && other.names.contentEquals(names)
        private fun press(name: String) = (name in names).also { if (it) tried += name }
    }

    private val manager = DefaultCallManager(bus, NoAudioFocus, phone, nowMillis = { 1L })
    private val live: CallInfo get() = manager.activeCall.value!!

    init {
        bus.shade = CallShade {
            up.values.map { it.copy(notification = it.notification.copy(audio = soundWhenRead ?: sound.value)) }
                .takeIf { readable }
        }
    }

    private fun show(
        name: String,
        vararg buttons: String,
        callType: Int = 2,
        key: String = "screen",
        packageName: String = SCREEN,
        uri: String? = "tel:600000001"
    ): CallNotificationEvent.Posted = CallNotificationEvent.Posted(
        CallNotification(
            key, packageName, "call", "android.app.Notification\$CallStyle", callType, name, name, uri,
            postTimeMillis = clock++, isOfThePhone = packageName == SCREEN, audio = sound.value
        ),
        Buttons(*buttons)
    ).also { up[key] = it }

    private fun post(
        name: String,
        vararg buttons: String,
        callType: Int = 2,
        key: String = "screen",
        packageName: String = SCREEN,
        uri: String? = "tel:600000001"
    ) = bus.post(show(name, *buttons, callType = callType, key = key, packageName = packageName, uri = uri))

    private fun remove(key: String = "screen") {
        up.remove(key)
        bus.post(CallNotificationEvent.Removed(key))
    }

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

    // ── What the page shows ─────────────────────────────────────────────────

    @Test
    fun aCallPostedAsUpRingsWhileThePhoneRingsAndIsUpOnceAnswered() = session {
        post("Laura", "hang up")
        val before = live
        sound.value = CallAudio.RINGTONE
        assertEquals(CallStatus.RINGING, live.status)
        assertTrue(live.isSameCallAs(before))

        post("Laura", "hang up")
        assertEquals("a repost changes nothing", CallStatus.RINGING, live.status)

        sound.value = CallAudio.IN_CALL
        assertEquals(CallStatus.ACTIVE, live.status)
        assertTrue(live.isSameCallAs(before))

        post("Laura", "hang up")
        sound.value = CallAudio.NORMAL
        pass()
        assertEquals("over, and its notification still there", CallStatus.ACTIVE, live.status)
    }

    @Test
    fun aPhoneThatRangFirstAndPostedAfterwards() = session {
        sound.value = CallAudio.RINGTONE

        post("Laura")

        assertEquals(CallStatus.RINGING, live.status)
    }

    @Test
    fun aSessionThatStartsWithThePhoneRinging() = runTest(UnconfinedTestDispatcher()) {
        sound.value = CallAudio.RINGTONE
        post("Laura")

        manager.start(backgroundScope)
        runCurrent()

        assertEquals(CallStatus.RINGING, live.status)
        manager.stop()
    }

    @Test
    fun aCallTheRiderDialsNeverRings() = session {
        post("Laura", "hang up")
        pass(300)
        sound.value = CallAudio.IN_CALL
        pass()

        assertEquals(CallStatus.ACTIVE, live.status)
    }

    /** Telecom leaves the audio alone when it rings in silence, and takes it from the first moment of any other call. */
    @Test
    fun aPhoneInSilenceRingsWhenItsAudioIsNotTakenInASecond() = session {
        post("Laura", "hang up")
        pass(900)
        assertEquals(CallStatus.ACTIVE, live.status)

        pass(200)
        assertEquals(CallStatus.RINGING, live.status)

        sound.value = CallAudio.IN_CALL
        assertEquals(CallStatus.ACTIVE, live.status)
    }

    @Test
    fun aCallOfAnotherAppIsWhatItSaysWhateverThePhoneDoes() = session {
        post("Marta", "hang up", key = "chat", packageName = "com.whatsapp")
        sound.value = CallAudio.RINGTONE
        pass()

        assertEquals(CallStatus.ACTIVE, live.status)
    }

    @Test
    fun withTwoCallsTheOneThatRingsIsTheOneThatSaysSo() = session {
        post("Marta", "answer", callType = 1, key = "chat", packageName = "com.whatsapp")
        post("Laura", "hang up")
        sound.value = CallAudio.RINGTONE
        pass()

        assertEquals("Laura", live.callerName)
        assertEquals(CallStatus.ACTIVE, live.status)
    }

    @Test
    fun aCallThatSaysItRingsDoesNotDependOnTheAudio() = session {
        CallAudio.entries.forEach { audio ->
            sound.value = audio
            post("Laura", "answer", "decline", callType = 1)
            pass()
            assertEquals(CallStatus.RINGING, live.status)
        }
    }

    @Test
    fun aSecondCallIsNotKnownToRingUntilTheFirstIsOver() = session {
        post("Laura", "hang up")
        sound.value = CallAudio.IN_CALL
        post("Marta", key = "second", uri = "tel:600000002")
        pass()
        assertEquals("Marta", live.callerName)
        assertEquals(CallStatus.ACTIVE, live.status)

        remove()
        sound.value = CallAudio.RINGTONE

        assertEquals("Marta", live.callerName)
        assertEquals(CallStatus.RINGING, live.status)
    }

    // ── Answering ───────────────────────────────────────────────────────────

    private fun rings(name: String, vararg buttons: String, uri: String? = "tel:600000001") {
        sound.value = CallAudio.RINGTONE
        post(name, *buttons, uri = uri)
        assertEquals(CallStatus.RINGING, live.status)
    }

    @Test
    fun withoutAButtonToAnswerThePhoneDoes() = session {
        rings("Laura", "hang up")

        manager.acceptCall(live)
        sound.value = CallAudio.IN_CALL
        pass()

        assertEquals(listOf("phone answers"), tried)
        assertEquals(CallStatus.ACTIVE, live.status)
        assertFalse(live.answerFailed)
    }

    @Test
    fun aRingThatGoesOnIsTold() = session {
        rings("Laura", "hang up")

        manager.acceptCall(live)
        pass()

        assertEquals(listOf("phone answers"), tried)
        assertTrue(live.answerFailed)
    }

    @Test
    fun aRepostWithNoButtonsIsStillWhoeverHasTheSameNumber() = session {
        rings("Laura")
        show("Laura")

        manager.acceptCall(live)

        assertEquals(listOf("phone answers"), tried)
    }

    @Test
    fun aRepostThatDoesNotSayWhoCallsAnswersNobody() = session {
        rings("Private", uri = null)
        show("Private", uri = null)

        manager.acceptCall(live)
        pass()

        assertEquals(emptyList<String>(), tried)
        assertTrue(live.answerFailed)
    }

    @Test
    fun itIsNotAnsweredTwiceWhenThePhoneIsAlreadyInACall() = session {
        rings("Laura", "hang up")
        soundWhenRead = CallAudio.IN_CALL

        manager.acceptCall(live)
        pass()

        assertEquals(emptyList<String>(), tried)
        assertFalse(live.answerFailed)
    }

    @Test
    fun withAnotherCallUpThePhoneAnswersNothing() = session {
        post("Marta", "hang up", key = "first", uri = "tel:600000002")
        sound.value = CallAudio.IN_CALL
        rings("Laura", "hang up")

        manager.acceptCall(live)
        pass()

        assertEquals(emptyList<String>(), tried)
        assertTrue(live.answerFailed)
    }

    // ── Turning it down and hanging up ──────────────────────────────────────

    @Test
    fun aRingingCallIsTurnedDownByThePhoneAndNotByAButtonToHangUp() = session {
        rings("Laura", "hang up")

        manager.rejectCall(live)
        assertEquals(listOf("phone ends"), tried)
        remove()
        pass()

        assertEquals(listOf("phone ends"), tried)
        assertEquals(null, manager.activeCall.value)
    }

    @Test
    fun ifThePhoneDoesNotTheButtonIsTriedAndThenItIsTold() = session {
        rings("Laura", "hang up")

        manager.rejectCall(live)
        manager.rejectCall(live)
        assertEquals(listOf("phone ends"), tried)
        pass()

        assertEquals(listOf("phone ends", "hang up"), tried)
        assertTrue(live.endFailed)
        assertEquals(CallStatus.RINGING, live.status)

        manager.rejectCall(live)
        assertFalse("pressed again", live.endFailed)
        assertEquals(3, tried.size)
    }

    @Test
    fun withAnotherCallAroundThePhoneEndsNothing() = session {
        post("Marta", "hang up", key = "chat", packageName = "com.whatsapp")
        rings("Laura", "hang up")

        manager.rejectCall(live)

        assertEquals(listOf("hang up"), tried)
    }

    @Test
    fun aButtonThatCanDoNothingSaysSo() = session {
        phone.allowed = false
        rings("Laura")

        manager.rejectCall(live)

        assertEquals(emptyList<String>(), tried)
        assertTrue(live.endFailed)
    }

    @Test
    fun withNoWayToTellWhatIsUpNothingIsSent() = session {
        rings("Laura", "hang up")
        readable = false

        manager.rejectCall(live)
        assertEquals(emptyList<String>(), tried)
        assertTrue(live.endFailed)

        manager.acceptCall(live)
        assertEquals(emptyList<String>(), tried)
        assertTrue(live.answerFailed)
        assertFalse("only the last press counts", live.endFailed)
    }

    @Test
    fun aCallThatHasTakenItsPlaceIsNotTurnedDown() = session {
        rings("Laura", "hang up")
        show("Marta", "hang up", uri = "tel:600000002")

        manager.rejectCall(live)
        pass()

        assertEquals(emptyList<String>(), tried)
        assertFalse(live.endFailed)
    }

    @Test
    fun turningItDownWinsOverAnswering() = session {
        rings("Laura", "hang up")
        manager.acceptCall(live)
        manager.rejectCall(live)
        pass()

        assertEquals(listOf("phone answers", "phone ends", "hang up"), tried)
        assertFalse(live.answerFailed)
        assertTrue(live.endFailed)
    }

    @Test
    fun aCallThatIsUpWithNoButtonIsHungUpByThePhone() = session {
        rings("Laura")
        sound.value = CallAudio.IN_CALL

        manager.endCall(live)

        assertEquals(listOf("phone ends"), tried)
    }

    @Test
    fun aCallThatIsUpUsesItsOwnButton() = session {
        rings("Laura", "hang up")
        sound.value = CallAudio.IN_CALL

        manager.endCall(live)
        assertEquals(listOf("hang up"), tried)
        assertFalse(live.endFailed)

        pass()
        assertEquals(listOf("hang up"), tried)
        assertTrue(live.endFailed)
    }

    /** One notification for two calls: it may be about the one that waits, and the phone would end the other. */
    @Test
    fun aCallThatChangedHandsOnceUpIsNotEndedByThePhone() = session {
        rings("Laura")
        sound.value = CallAudio.IN_CALL
        post("Marta", uri = "tel:600000002")

        manager.endCall(live)

        assertEquals(emptyList<String>(), tried)
        assertTrue(live.endFailed)
    }

    /** Two calls may have been there already, with one notification for both. */
    @Test
    fun aCallThatWasUpBeforeTheSessionIsNotEndedByThePhone() = runTest(UnconfinedTestDispatcher()) {
        sound.value = CallAudio.IN_CALL
        post("Laura")
        manager.start(backgroundScope)
        runCurrent()

        manager.endCall(live)

        assertEquals(emptyList<String>(), tried)
        assertTrue(live.endFailed)
        manager.stop()
    }

    @Test
    fun aCallTheRiderDialsWithNoButtonIsEndedByThePhone() = session {
        sound.value = CallAudio.IN_CALL
        post("Laura")

        manager.endCall(live)

        assertEquals(listOf("phone ends"), tried)
    }

    @Test
    fun aCallWithItsOwnButtonToDeclineNeverGoesThroughThePhone() = session {
        post("Laura", "answer", "decline", callType = 1)

        manager.rejectCall(live)
        assertEquals(listOf("decline"), tried)
        pass()

        assertEquals(listOf("decline"), tried)
        assertTrue(live.endFailed)
    }

    /** Chat apps take the audio their own way, and some not at all. */
    @Test
    fun aCallOfAnotherAppIsAnsweredAndHungUpWithItsOwnButtonsWhateverTheAudio() = session {
        CallAudio.entries.forEach { audio ->
            tried.clear()
            sound.value = audio
            post("Marta", "answer", "decline", callType = 1, key = "chat", packageName = CHAT, uri = null)
            pass(1_500)
            assertEquals("$audio", CallStatus.RINGING, live.status)
            manager.acceptCall(live)

            post("Marta", "hang up", key = "chat", packageName = CHAT, uri = null)
            pass(1_500)
            assertEquals("$audio", CallStatus.ACTIVE, live.status)
            manager.endCall(live)
            remove("chat")
            pass()

            assertEquals("$audio", listOf("answer", "hang up"), tried)
            assertEquals(null, manager.activeCall.value)
        }
    }

    @Test
    fun aRingingCallOfAnotherAppIsTurnedDownWithItsOwnButtonWhateverTheAudio() = session {
        CallAudio.entries.forEach { audio ->
            tried.clear()
            sound.value = audio
            post("Marta", "answer", "decline", callType = 1, key = "chat", packageName = CHAT, uri = null)

            manager.rejectCall(live)
            remove("chat")
            pass()

            assertEquals("$audio", listOf("decline"), tried)
        }
    }

    @Test
    fun aCallOfAnotherAppWithNoButtonsIsLeftAloneAndTold() = session {
        post("Marta", callType = 1, key = "chat", packageName = "com.whatsapp")

        manager.rejectCall(live)

        assertEquals(emptyList<String>(), tried)
        assertTrue(live.endFailed)
    }

    private companion object {
        const val SCREEN = "system.call.screen"
        const val CHAT = "com.discord"
    }
}
