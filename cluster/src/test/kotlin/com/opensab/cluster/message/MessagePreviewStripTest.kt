package com.opensab.cluster.message

import com.opensab.cluster.strip.IdleStripChoices
import com.opensab.cluster.strip.RecordingStripBand
import com.opensab.cluster.strip.StripStage
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.message.DefaultMessageSource
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.message.MessageNotification
import com.opensab.domain.message.MessageNotificationBus
import com.opensab.domain.message.MessageNotificationEvent
import com.opensab.domain.message.MockMessageSource
import com.opensab.domain.settings.MessagePreviewMode
import com.opensab.domain.settings.MessagePreviewMode.OFF
import com.opensab.domain.settings.MessagePreviewMode.SENDER
import com.opensab.domain.settings.MessagePreviewMode.SENDER_AND_TEXT
import com.opensab.sab.session.projection.PopUpFunction.Companion.IDLE_STRIPS
import com.opensab.sab.session.projection.PopUpFunction.MESSAGE_PREVIEW
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class MessagePreviewStripTest {

    /** One world for each case, so that several fit in a test. */
    private open class Inbox(
        val test: TestScope,
        mode: MessagePreviewMode = SENDER_AND_TEXT,
        source: StateFlow<MessageInfo?>? = null
    ) {
        val band = RecordingStripBand(MESSAGE_PREVIEW)
        val choices = MutableStateFlow(IdleStripChoices().next(mode, nowPlaying = false, rideSummary = false))
        val message = MutableStateFlow<MessageInfo?>(null)
        val stage = MutableStateFlow(StripStage(IDLE_STRIPS, turn = 1))
        val strip = MessagePreviewStrip(
            choices, source ?: message, stage, MutableStateFlow(VehicleCapabilitiesHolder().state.value), band, englishClusterText
        )

        fun start() {
            strip.start(test.backgroundScope)
            test.runCurrent()
        }

        fun receive(info: MessageInfo?) {
            message.value = info
            test.runCurrent()
        }

        /** Runs [change] once [info] has been asked for and before it is shown. */
        fun receiveAndThen(info: MessageInfo, change: () -> Unit) {
            message.value = info
            test.backgroundScope.launch { change() }
            test.runCurrent()
        }

        fun choose(mode: MessagePreviewMode) = choices.update { it.next(mode, it.nowPlaying.value, it.rideSummary.value) }

        fun pass(time: Duration) {
            test.advanceTimeBy(time)
            test.runCurrent()
        }
    }

    /** With the source of the app, which forgets what it has seen more often than the strip. */
    private class Phone(
        test: TestScope,
        mode: MessagePreviewMode = SENDER_AND_TEXT,
        private val bus: MessageNotificationBus = MessageNotificationBus(),
        private val source: DefaultMessageSource = DefaultMessageSource(bus)
    ) : Inbox(test, mode, source.currentMessage) {

        init {
            open()
        }

        fun open() {
            start()
            source.start(test.backgroundScope)
            test.runCurrent()
        }

        fun close() {
            source.stop()
            strip.stop()
            test.runCurrent()
        }

        fun post(key: String, text: String = "Hi", at: Long = 1) = send(
            MessageNotificationEvent.Posted(
                MessageNotification(
                    packageName = "com.whatsapp", key = key, title = key, text = text, conversationTitle = null,
                    isGroupConversation = false, isGroupSummary = false, isOngoing = false, postTimeMillis = at
                )
            )
        )

        fun send(event: MessageNotificationEvent) {
            bus.post(event)
            test.runCurrent()
        }

        /** What has been shown since the last time it was asked. */
        fun news(): List<String> = band.shown.also { band.asked.clear() }
    }

    private fun from(sender: String, body: String = "Hi", at: Long = 1, key: String? = sender) =
        MessageInfo(sender, body, appName = "Chat", timestamp = at, notificationKey = key)

    private fun TestScope.inbox(mode: MessagePreviewMode = SENDER_AND_TEXT) = Inbox(this, mode).also { it.start() }

    @Test
    fun aMessageIsShownForSixSeconds() = runTest {
        val inbox = inbox()
        inbox.receive(from("Ana"))
        inbox.pass(5_999.milliseconds)
        assertEquals(listOf("Ana: Hi"), inbox.band.asked)
        inbox.pass(1.milliseconds)
        assertEquals(listOf("Ana: Hi", null), inbox.band.asked)
    }

    @Test
    fun anotherOneTakesItsPlaceWithItsOwnTime() = runTest {
        val inbox = inbox()
        inbox.receive(from("Ana"))
        inbox.pass(4.seconds)
        inbox.receive(from("Leo"))
        inbox.pass(5_999.milliseconds)
        assertEquals(listOf("Ana: Hi", "Leo: Hi"), inbox.band.asked)
        inbox.pass(1.milliseconds)
        assertEquals(listOf("Ana: Hi", "Leo: Hi", null), inbox.band.asked)
    }

    @Test
    fun readingItOnThePhoneTakesItDown() = runTest {
        val inbox = inbox()
        inbox.receive(from("Ana"))
        inbox.pass(1.seconds)
        inbox.receive(null)
        assertEquals(listOf("Ana: Hi", null), inbox.band.asked)
    }

    @Test
    fun aRepostIsNotANewMessage() = runTest {
        val phone = Phone(this)
        phone.post("Ana")
        phone.post("Leo")
        assertEquals(listOf("Ana: Hi", "Leo: Hi"), phone.news())
        phone.send(MessageNotificationEvent.Removed("Leo"))
        phone.post("Ana")
        assertEquals("the source has forgotten it", emptyList<String>(), phone.news())

        phone.post("Ana", "Where are you?")
        phone.send(MessageNotificationEvent.ListenerDisconnected)
        assertEquals(listOf("Ana: Where are you?", null), phone.band.asked)
        phone.band.asked.clear()
        phone.post("Ana", "Where are you?")
        phone.post("Leo")
        assertEquals("everything comes again", emptyList<String>(), phone.news())

        phone.post("Ana", "Where are you?", at = 2)
        assertEquals("she says it twice", listOf("Ana: Where are you?"), phone.news())
        phone.post("Ana", "Hi", at = 1)
        assertEquals("one from before", emptyList<String>(), phone.news())
    }

    @Test
    fun aRepostDoesNotCutTheOneInSight() = runTest {
        val inbox = inbox()
        inbox.receive(from("Ana"))
        inbox.receive(from("Eva"))
        inbox.pass(3.seconds)
        inbox.receive(from("Ana"))
        inbox.pass(2_999.milliseconds)
        assertEquals(listOf("Ana: Hi", "Eva: Hi"), inbox.band.asked)
        inbox.pass(1.milliseconds)
        assertEquals(listOf("Ana: Hi", "Eva: Hi", null), inbox.band.asked)
    }

    @Test
    fun withoutAKeyTheSenderTellsThemApart() = runTest {
        val inbox = inbox()
        for (sender in listOf("Ana", "Leo", "Ana")) inbox.receive(from(sender, key = null))
        assertEquals(listOf("Ana: Hi", "Leo: Hi"), inbox.band.shown)
    }

    @Test
    fun theLastSixtyFourThreadsAreRemembered() = runTest {
        val inbox = inbox()
        for (i in 1..65) inbox.receive(from("$i"))
        inbox.band.asked.clear()
        for (i in 2..65) inbox.receive(from("$i"))
        assertEquals(emptyList<String>(), inbox.band.shown)
        inbox.receive(from("1"))
        assertEquals(listOf("1: Hi"), inbox.band.shown)
    }

    @Test
    fun theMemoryIsCompleteWithTheSettingOff() = runTest {
        val phone = Phone(this, OFF)
        phone.post("Ana")
        phone.send(MessageNotificationEvent.ListenerDisconnected)
        phone.choose(SENDER_AND_TEXT)
        runCurrent()
        phone.post("Ana")
        assertEquals(emptyList<String>(), phone.news())
        phone.post("Ana", "Hello?")
        assertEquals(listOf("Ana: Hello?"), phone.news())
    }

    @Test
    fun whatWasThereAtTheStartIsNotShown() = runTest {
        val inbox = Inbox(this)
        inbox.message.value = from("Ana")
        inbox.start()
        inbox.receive(null)
        inbox.receive(from("Ana"))
        assertEquals(emptyList<String?>(), inbox.band.asked)
    }

    @Test
    fun withoutRoomItIsConsumed() = runTest {
        val inbox = inbox()
        inbox.stage.value = StripStage(IDLE_STRIPS - MESSAGE_PREVIEW, turn = 1)
        inbox.receive(from("Ana"))
        inbox.stage.value = StripStage(IDLE_STRIPS, turn = 1)
        inbox.pass(10.seconds)
        assertEquals(emptyList<String?>(), inbox.band.asked)
    }

    @Test
    fun aMessageDoesNotCrossToTheNextHold() = runTest {
        val inbox = inbox()
        inbox.receiveAndThen(from("Ana")) { inbox.stage.update { it.copy(turn = 3) } }
        inbox.pass(10.seconds)
        assertEquals(emptyList<String?>(), inbox.band.asked)
    }

    /** A link that comes back stops everything and starts it again, and every message is posted anew. */
    @Test
    fun theMemoryOutlivesTheSession() = runTest {
        val phone = Phone(this)
        phone.post("Ana")
        assertEquals(1, phone.news().size)
        phone.close()
        phone.open()
        phone.post("Ana")
        assertEquals(emptyList<String>(), phone.news())
        phone.post("Ana", "Hello?")
        assertEquals(listOf("Ana: Hello?"), phone.news())
    }

    @Test
    fun turningItOffDropsTheOneStillWaiting() = runTest {
        val off = inbox()
        off.receiveAndThen(from("Ana")) { off.choose(OFF) }
        off.pass(10.seconds)
        assertEquals(emptyList<String?>(), off.band.asked)

        val again = inbox()
        again.receiveAndThen(from("Ana")) {
            again.choose(OFF)
            again.choose(SENDER_AND_TEXT)
        }
        again.pass(10.seconds)
        assertEquals("another choice", emptyList<String?>(), again.band.asked)

        val up = inbox()
        up.receive(from("Ana"))
        up.choose(OFF)
        runCurrent()
        assertEquals(listOf("Ana: Hi", null), up.band.asked)
    }

    @Test
    fun theTextIsNeverShownAfterAskingForTheSenderOnly() = runTest {
        val waiting = inbox()
        waiting.receiveAndThen(from("Ana", "secret")) { waiting.choose(SENDER) }
        waiting.pass(10.seconds)
        assertEquals(emptyList<String?>(), waiting.band.asked)

        val up = inbox()
        up.receive(from("Ana", "secret"))
        up.choose(SENDER)
        runCurrent()
        assertEquals(listOf("Ana: secret", null), up.band.asked)
        up.pass(10.seconds)
        assertEquals(2, up.band.asked.size)
        up.receive(from("Ana", "another secret", at = 2))
        up.pass(10.seconds)
        assertEquals(listOf("Messages: Ana", null), up.band.asked.drop(2))
    }

    /** That nothing takes presses or claims keys is checked by the band of the tests. */
    @Test
    fun itTouchesNothingOfTheMessage() = runTest {
        val source = MockMessageSource()
        val inbox = Inbox(this, source = source.currentMessage).also { it.start() }
        source.setMessage(from("Ana"))
        runCurrent()
        inbox.pass(10.seconds)
        assertEquals(listOf("Ana: Hi", null), inbox.band.asked)
        assertEquals(0, source.yieldCalls)
        assertTrue(source.claimingScreen.value)
    }
}
