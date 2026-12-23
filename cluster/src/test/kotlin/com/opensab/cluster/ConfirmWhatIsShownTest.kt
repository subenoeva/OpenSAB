package com.opensab.cluster

import com.opensab.cluster.call.CallDialPageProvider
import com.opensab.cluster.call.CallMenuPageProvider
import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.call.DialSeed
import com.opensab.cluster.garage.GaragePromptController
import com.opensab.cluster.garage.GaragePromptPageProvider
import com.opensab.cluster.garage.garageGate
import com.opensab.cluster.message.MessageComposePageProvider
import com.opensab.cluster.message.MessageContactSelectPageProvider
import com.opensab.cluster.message.MessagePageProvider
import com.opensab.cluster.message.MessageReplyPageProvider
import com.opensab.cluster.message.QuickMessagePageProvider
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.nav.NavVoiceSearchPageProvider
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.cluster.safety.CrashCountdownPageProvider
import com.opensab.cluster.safety.CrashInterruptSource
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishReadyText
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.MockCallDialer
import com.opensab.domain.call.RecordingTelecomAdapter
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.MockCallMenuAccess
import com.opensab.domain.contacts.MockContactDirectory
import com.opensab.domain.contacts.PhoneKind
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.message.MockMessageSource
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.music.RecordingVolumeSource
import com.opensab.domain.nav.FakeDeviceUnlockSource
import com.opensab.domain.nav.MockNavigationLauncher
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.speech.MockSpeechRecognizer
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.ReceiptStatus
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.ble.MockGattTransport
import com.opensab.sab.session.input.DefaultInputDispatcher
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.DefaultControlPointGateway
import com.opensab.sab.session.projection.DefaultScreenProjector
import com.opensab.sab.session.projection.ProjectionRejectedException
import com.opensab.sab.session.projection.ProjectionTimeoutException
import com.opensab.sab.session.projection.QueuedPopUp
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A press that sends, calls or opens something acts on what the cluster accepted, and on nothing
 * the page has moved on to since. Every case drives the real page through the real engine.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ConfirmWhatIsShownTest {

    private enum class Answer { ACCEPT, REJECT, NONE_YET }

    /** A cluster that accepts, rejects or keeps every base frame waiting until told otherwise. */
    private class Cluster(
        private val recording: RecordingScreenProjector = RecordingScreenProjector()
    ) : ScreenProjector by recording {
        var answer = Answer.ACCEPT
        private var waiting = CompletableDeferred<Unit>()

        /** One command at a time, as on the ControlPoint: a page written over a dismissal waits. */
        private val wire = Mutex()

        /** First content line of the last frame accepted: what the rider is reading. */
        var reads: String? = null
            private set

        /** Base frames written, answered or not. */
        var written = 0
            private set

        fun acceptWaiting() {
            answer = Answer.ACCEPT
            waiting.complete(Unit)
            waiting = CompletableDeferred()
        }

        /** Set to keep the modal up: the dismissal is written and gets no answer until completed. */
        var dismissal: CompletableDeferred<Result<Unit>>? = null
        var dismissals = 0
            private set

        override suspend fun dismissActivePopUp(): Result<Unit> = wire.withLock {
            dismissals++
            dismissal?.await() ?: recording.dismissActivePopUp()
        }

        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> = wire.withLock {
            written++
            if (answer == Answer.NONE_YET) waiting.await()
            if (answer == Answer.REJECT) return@withLock Result.failure(ProjectionRejectedException(0x0C))
            reads = when (frame) {
                is ProjectionFrame.LiveScreen -> frame.contentTextLine1
                is ProjectionFrame.MenuScreen -> frame.contentTextLine1
                else -> null
            }
            recording.updateBaseScreen(frame)
        }
    }

    private class Rig(private val scope: TestScope, root: PageProvider) {
        val sms = MockSmsSender()
        val crash = scope.crashAlert(sms)
        val cluster = Cluster()
        val input = FakeInputDispatcher()
        val mirror = ProjectionMirror()
        val claims = MutableStateFlow<PageProvider?>(null)
        val engine = BaseStateManager(
            screenProjector = cluster,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { root },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(cluster),
            projectionMirror = mirror,
            interruptSource = combineInterruptSources(
                CrashInterruptSource(crash, englishReadyText),
                object : InterruptSource {
                    override val interrupting: Flow<PageProvider?> = claims
                }
            ),
            pageVoice = null,
            cuePlayer = NoCuePlayer
        )

        val shown: MirrorState.Projecting get() = mirror.state.value as MirrorState.Projecting

        suspend fun press(vararg keys: FunctionId) {
            for (key in keys) {
                input.press(key)
                scope.runCurrent()
            }
        }

        /** Presses made one after the other before the engine gets to the first. */
        suspend fun pressAtOnce(vararg keys: FunctionId) {
            for (key in keys) input.press(key)
            scope.runCurrent()
        }
    }

    private suspend fun TestScope.started(root: PageProvider): Rig {
        val rig = Rig(this, root)
        rig.engine.start(rig.input, backgroundScope)
        runCurrent()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        return rig
    }

    /**
     * Runs [scenario] twice, with the cluster rejecting the next frames and with it not having
     * answered them yet. Neither may let the press through.
     */
    private fun whileTheNextFrameIsNotShown(scenario: suspend TestScope.(notShown: Answer) -> Unit) {
        for (answer in listOf(Answer.REJECT, Answer.NONE_YET)) runTest { scenario(answer) }
    }

    // --- Subjects ---------------------------------------------------------------------------

    /** One door per key, declared in the order of [doors]. The frame never says which is which. */
    private class DoorsPage(var doors: List<Pair<FunctionId, String>>) :
        PageProvider by StubPageProvider("Doors", LiveScreenPresets.callStandby(0, "Doors", "Open")) {

        val opened = mutableListOf<String>()

        override fun render(requestId: Int): ProjectionFrame =
            LiveScreenPresets.callStandby(requestId, "Doors", "Open")

        override fun mirror(): MirrorPage = mirrorPageOf(
            name,
            render(0),
            doors.map { (key, door) ->
                val slot = if (key == FunctionId.SELECT) MirrorSlot.PRIMARY else MirrorSlot.DOWN
                MirrorAction(MirrorActionToken.OPEN, key, slot, commitsHere = true, subject = door)
            }
        )

        override fun onInput(functionId: FunctionId): NavigationAction {
            opened += doors.toMap().getValue(functionId)
            return NavigationAction.None
        }
    }

    /** What [change] leaves open of a SELECT made on door A and read by the engine after it. */
    private fun openedAfter(change: List<Pair<FunctionId, String>>, check: (case: String, opened: List<String>) -> Unit) {
        for (fromPhone in listOf(false, true)) runTest {
            val page = DoorsPage(listOf(FunctionId.SELECT to "A", FunctionId.NEXT to "B"))
            val rig = started(page)
            if (fromPhone) {
                rig.input.injectMirrorPress(FunctionId.SELECT, rig.shown.renderToken)
            } else {
                rig.input.press(FunctionId.SELECT)
            }
            page.doors = change
            runCurrent()
            check("fromPhone=$fromPhone", page.opened)
        }
    }

    @Test
    fun `two doors that swap keys leave the press on neither`() =
        openedAfter(listOf(FunctionId.NEXT to "A", FunctionId.SELECT to "B")) { case, opened ->
            assertEquals(case, emptyList<String>(), opened)
        }

    @Test
    fun `declaring the same doors in another order does not discard the press`() =
        openedAfter(listOf(FunctionId.NEXT to "B", FunctionId.SELECT to "A")) { case, opened ->
            assertEquals(case, listOf("A"), opened)
        }

    // --- Messages ---------------------------------------------------------------------------

    private val replies = listOf("On my way", "Can't talk now")

    private fun listening() = MockSpeechRecognizer().apply { listensUntilReleased = true }

    private fun aliceWrote() = MockMessageSource().apply {
        setMessage(MessageInfo("Alice", "Hello", notificationKey = "A"))
        setCanReply(true)
    }

    private fun replyPage(source: MockMessageSource) = MessageReplyPageProvider(
        recognizer = listening(),
        messageSource = source,
        sentLinger = MutableStateFlow(2.seconds),
        copy = englishClusterText,
        quickReplies = MutableStateFlow(replies),
        volumeSource = null
    )

    private fun composePage(sender: MockSmsSender, recognizer: MockSpeechRecognizer = listening()) =
        MessageComposePageProvider(
            target = ana,
            recognizer = recognizer,
            smsSender = sender,
            sentLinger = MutableStateFlow(2.seconds),
            copy = englishClusterText,
            quickReplies = MutableStateFlow(replies),
            volumeSource = null
        )

    @Test
    fun `a quick reply the cluster is not showing is not sent`() = whileTheNextFrameIsNotShown { notShown ->
        val source = aliceWrote()
        val rig = started(replyPage(source))
        rig.press(FunctionId.SELECT)

        rig.cluster.answer = notShown
        rig.press(FunctionId.NEXT, FunctionId.SELECT)

        assertEquals("On my way", rig.cluster.reads)
        assertEquals(emptyList<String>(), source.replied)
    }

    @Test
    fun `a quick message the cluster is not showing is not sent`() = whileTheNextFrameIsNotShown { notShown ->
        val sender = MockSmsSender()
        val rig = started(composePage(sender))
        rig.press(FunctionId.SELECT)

        rig.cluster.answer = notShown
        rig.press(FunctionId.NEXT, FunctionId.SELECT)

        assertEquals("On my way", rig.cluster.reads)
        assertEquals(0, sender.sendCount)
    }

    @Test
    fun `a dictation the cluster is not showing is not sent`() = whileTheNextFrameIsNotShown { notShown ->
        val sender = MockSmsSender()
        val recognizer = listening()
        val rig = started(composePage(sender, recognizer))

        rig.cluster.answer = notShown
        recognizer.release("Running late")
        runCurrent()
        rig.press(FunctionId.SELECT)

        assertEquals(0, sender.sendCount)
    }

    /** BACK resends on this face, and the rider pressing it still reads "Sending". */
    @Test
    fun `a failed reply is not sent again before the cluster says it failed`() = whileTheNextFrameIsNotShown { notShown ->
        val source = aliceWrote().apply { replySucceeds = false }
        val rig = started(replyPage(source))
        rig.press(FunctionId.SELECT)

        rig.cluster.answer = notShown
        rig.press(FunctionId.SELECT)
        assertEquals(1, source.replied.size)
        rig.press(FunctionId.BACK)

        assertEquals(1, source.replied.size)
    }

    /** The reply page never says who it answers, so the choice is made here. */
    @Test
    fun `a message the cluster is not showing is not answered`() = whileTheNextFrameIsNotShown { notShown ->
        val source = aliceWrote()
        var opened = 0
        val rig = started(
            MessagePageProvider(
                currentMessage = source.currentMessage,
                copy = englishClusterText,
                messageSource = source,
                canReply = source.canReply,
                volumeSource = null,
                replyPageFactory = { opened++; replyPage(source) }
            )
        )

        rig.cluster.answer = notShown
        source.setMessage(MessageInfo("Bob", "Hi", notificationKey = "B"))
        runCurrent()
        rig.press(FunctionId.SELECT)

        assertEquals("Alice", rig.cluster.reads)
        assertEquals(0, opened)
    }

    /** Nor does the compose page. */
    @Test
    fun `a recipient the cluster is not showing is not chosen`() = whileTheNextFrameIsNotShown { notShown ->
        val chosen = mutableListOf<CallTarget>()
        val rig = started(
            MessageContactSelectPageProvider(
                seed = DialSeed.Favorites(listOf(ana, luis)),
                recognizer = listening(),
                directory = MockContactDirectory(),
                composePageFactory = { chosen += it; composePage(MockSmsSender()) },
                copy = englishClusterText,
                volumeSource = null
            )
        )

        rig.cluster.answer = notShown
        rig.press(FunctionId.NEXT, FunctionId.SELECT)

        assertEquals("Ana", rig.cluster.reads)
        assertEquals(emptyList<CallTarget>(), chosen)
    }

    /** Choosing an entry by touch moves the cursor like a key does, and confirms as little. */
    @Test
    fun `a recipient chosen by touch is not confirmed before the cluster shows it`() = whileTheNextFrameIsNotShown { notShown ->
        val chosen = mutableListOf<CallTarget>()
        val rig = started(
            MessageContactSelectPageProvider(
                seed = DialSeed.Favorites(listOf(ana, luis)),
                recognizer = listening(),
                directory = MockContactDirectory(),
                composePageFactory = { chosen += it; composePage(MockSmsSender()) },
                copy = englishClusterText,
                volumeSource = null
            )
        )

        rig.cluster.answer = notShown
        rig.input.injectMirrorSelection(1, rig.shown.renderToken)
        runCurrent()
        rig.press(FunctionId.SELECT)
        rig.input.injectMirrorPress(FunctionId.SELECT, rig.shown.renderToken)
        runCurrent()
        assertEquals("Ana", rig.cluster.reads)
        assertEquals(emptyList<CallTarget>(), chosen)

        rig.cluster.acceptWaiting()
        runCurrent()
        if (notShown == Answer.REJECT) rig.press(FunctionId.SELECT)
        rig.press(FunctionId.SELECT)
        assertEquals(listOf(luis), chosen)
    }

    // --- Calls ------------------------------------------------------------------------------

    private val ana = CallTarget("Ana", "600000001", PhoneKind.MOBILE)
    private val luis = CallTarget("Luis", "600000002", PhoneKind.MOBILE)

    private fun dialPage(dialer: MockCallDialer) = CallDialPageProvider(
        seed = DialSeed.Favorites(listOf(ana, luis)),
        recognizer = listening(),
        directory = MockContactDirectory(),
        dialer = dialer,
        copy = englishClusterText,
        volumeSource = null,
        activeCall = MutableStateFlow(null)
    )

    @Test
    fun `a contact the cluster is not showing is not called`() = whileTheNextFrameIsNotShown { notShown ->
        val dialer = MockCallDialer()
        val rig = started(dialPage(dialer))

        rig.cluster.answer = notShown
        rig.press(FunctionId.NEXT, FunctionId.SELECT)

        assertEquals("Ana", rig.cluster.reads)
        assertEquals(emptyList<String>(), dialer.placedNumbers)
    }

    /** BACK leaves while the call goes out and redials once it failed. */
    @Test
    fun `a failed call is not placed again before the cluster says it failed`() = whileTheNextFrameIsNotShown { notShown ->
        val dialer = MockCallDialer(succeeds = false)
        val rig = started(dialPage(dialer))

        rig.cluster.answer = notShown
        rig.press(FunctionId.SELECT)
        assertEquals(1, dialer.placeCalls)
        rig.press(FunctionId.BACK)

        assertEquals(1, dialer.placeCalls)
    }

    // --- Garage and navigation --------------------------------------------------------------

    @Test
    fun `a garage the cluster is not showing is not opened`() = whileTheNextFrameIsNotShown { notShown ->
        val opened = mutableListOf<String>()
        val controller = garage(opened)
        controller.present(home)
        val rig = started(GaragePromptPageProvider(controller, englishReadyText))

        rig.cluster.answer = notShown
        controller.dismiss()
        controller.present(office)
        runCurrent()
        rig.press(FunctionId.SELECT)

        assertEquals("Home", rig.cluster.reads)
        assertEquals(emptyList<String>(), opened)
    }

    private val home = GarageAction(id = "a", name = "Home", url = "https://home.local/hook")
    private val office = GarageAction(id = "b", name = "Office", url = "https://office.local/hook")

    private fun TestScope.garage(opened: MutableList<String>) = GaragePromptController(
        garageGate(
            webhookClient = { action, _ ->
                opened += action.name
                GarageTriggerResult.Success(200)
            },
            secretStore = InMemoryGarageSecretStore(),
            cuePlayer = NoCuePlayer,
            scope = backgroundScope,
        )
    )

    @Test
    fun `a destination the cluster is not showing is not launched`() = whileTheNextFrameIsNotShown { notShown ->
        val recognizer = listening()
        val launcher = MockNavigationLauncher()
        val rig = started(
            NavVoiceSearchPageProvider(
                recognizer = recognizer,
                launcher = launcher,
                unlockSource = FakeDeviceUnlockSource(),
                navInstructionFlow = MutableStateFlow(null),
                livePageFactory = { StubPageProvider("Navigation", LiveScreenPresets.idle(0)) },
                copy = englishClusterText,
                volumeSource = null
            )
        )

        rig.cluster.answer = notShown
        recognizer.release("Main Street")
        runCurrent()
        rig.press(FunctionId.SELECT)

        assertEquals(0, launcher.launchCalls)
    }

    // --- What makes a press count -----------------------------------------------------------

    /** The press is older than the frame: whoever made it was reading the one before. */
    @Test
    fun `a press made before the frame was accepted does not count when it is delivered after`() = runTest {
        val dialer = MockCallDialer()
        val page = dialPage(dialer)
        // This page moves on Invalidate, which keeps the engine busy until the cluster answers.
        val rig = started(object : PageProvider by page {
            override fun onInput(functionId: FunctionId): NavigationAction =
                page.onInput(functionId).let { if (functionId == FunctionId.NEXT) NavigationAction.Invalidate else it }
        })

        rig.cluster.answer = Answer.NONE_YET
        rig.press(FunctionId.NEXT, FunctionId.SELECT)
        rig.cluster.acceptWaiting()
        runCurrent()

        assertEquals("Luis", rig.cluster.reads)
        assertTrue("called ${dialer.placedNumbers}", dialer.placedNumbers.isEmpty())
    }

    @Test
    fun `once the cluster accepts it, the press goes through`() = runTest {
        val source = aliceWrote()
        val rig = started(replyPage(source))
        rig.press(FunctionId.SELECT)

        rig.cluster.answer = Answer.NONE_YET
        rig.press(FunctionId.NEXT, FunctionId.SELECT)
        rig.cluster.acceptWaiting()
        runCurrent()
        assertEquals("Can't talk now", rig.cluster.reads)
        rig.press(FunctionId.SELECT)

        assertEquals(listOf("Can't talk now"), source.replied)
    }

    /** Otherwise one lost frame would leave the page with a dead key until something else moved. */
    @Test
    fun `a press that does not count paints a rejected page again`() = runTest {
        val source = aliceWrote()
        val rig = started(replyPage(source))
        rig.press(FunctionId.SELECT)
        rig.cluster.answer = Answer.REJECT
        rig.press(FunctionId.NEXT)

        rig.cluster.answer = Answer.ACCEPT
        rig.press(FunctionId.SELECT)
        assertEquals("Can't talk now", rig.cluster.reads)
        assertEquals(emptyList<String>(), source.replied)
        rig.press(FunctionId.SELECT)

        assertEquals(listOf("Can't talk now"), source.replied)
    }

    @Test
    fun `painting the same content again does not discard the press`() = runTest {
        val source = aliceWrote()
        val rig = started(replyPage(source))
        rig.press(FunctionId.SELECT)

        val press = HandlebarEvent.ButtonPressed(FunctionId.SELECT)
        rig.engine.invalidate()
        rig.input.deliver(press)
        runCurrent()

        assertEquals(listOf("On my way"), source.replied)
    }

    @Test
    fun `a tap on the phone follows the same rule`() = runTest {
        val source = aliceWrote()
        val rig = started(replyPage(source))
        rig.press(FunctionId.SELECT)
        rig.cluster.answer = Answer.REJECT
        rig.press(FunctionId.NEXT)

        val token = (rig.mirror.state.value as MirrorState.Projecting).renderToken
        rig.input.injectMirrorPress(FunctionId.SELECT, token)
        runCurrent()

        assertEquals(emptyList<String>(), source.replied)
    }

    @Test
    fun `a tap on an earlier drawing of the same question sends it once`() = runTest {
        val source = aliceWrote()
        val rig = started(replyPage(source))
        rig.press(FunctionId.SELECT)

        val token = rig.shown.renderToken
        rig.engine.invalidate()
        runCurrent()
        assertNotEquals(token, rig.shown.renderToken)
        repeat(2) { rig.input.injectMirrorPress(FunctionId.SELECT, token) }
        runCurrent()

        assertEquals(listOf("On my way"), source.replied)
    }

    @Test
    fun `a tap on a choice sends nothing once another one is shown, accepted or not`() {
        for (answer in Answer.entries) runTest {
            val source = aliceWrote()
            val rig = started(replyPage(source))
            rig.press(FunctionId.SELECT)

            val token = rig.shown.renderToken
            rig.cluster.answer = answer
            rig.press(FunctionId.NEXT)
            rig.input.injectMirrorPress(FunctionId.SELECT, token)
            runCurrent()

            assertEquals("$answer", emptyList<String>(), source.replied)
        }
    }

    @Test
    fun `a tap on Repeat does not discard what was dictated since`() = runTest {
        val sender = MockSmsSender()
        val recognizer = listening()
        val rig = started(composePage(sender, recognizer))
        recognizer.release("Running late")
        runCurrent()
        val token = rig.shown.renderToken
        rig.press(FunctionId.BACK)
        recognizer.release("Almost there")
        runCurrent()
        val lines = rig.shown.page.lines

        rig.input.injectMirrorPress(FunctionId.BACK, token)
        runCurrent()

        assertTrue("$lines", lines.any { "Almost there" in it })
        assertEquals(lines, rig.shown.page.lines)
    }

    /** The key has one name on every step, and each one leads back to another. */
    @Test
    fun `a double tap on Back undoes one step`() = runTest {
        val rig = started(
            QuickMessagePageProvider(
                contacts = listOf(ana),
                quickMessages = MutableStateFlow(replies),
                smsSender = MockSmsSender(),
                sentLinger = MutableStateFlow(2.seconds),
                copy = englishClusterText,
                volumeSource = null
            )
        )
        val contacts = rig.shown.page.lines
        rig.press(FunctionId.SELECT)
        val phrases = rig.shown.page.lines
        rig.press(FunctionId.SELECT)
        assertNotEquals(contacts, phrases)

        val token = rig.shown.renderToken
        repeat(2) {
            rig.input.injectMirrorPress(FunctionId.BACK, token)
            runCurrent()
        }

        assertEquals(phrases, rig.shown.page.lines)
    }

    /** Pages build one action out of another, and the copy must not keep the old answer. */
    @Test
    fun `an action turned into a send commits like any other send`() {
        val open = MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY)

        assertFalse(open.commits)
        assertTrue(open.copy(token = MirrorActionToken.SEND_MESSAGE).commits)
    }

    /** The phone queues taps too: this one was made on Ana, and gets here once Luis is accepted. */
    @Test
    fun `a tap counts from when the finger made it`() = runTest {
        val dialer = MockCallDialer()
        val rig = started(dialPage(dialer))
        rig.cluster.answer = Answer.NONE_YET
        rig.press(FunctionId.NEXT)

        val token = rig.shown.renderToken
        val pressedAt = System.nanoTime()
        rig.cluster.acceptWaiting()
        runCurrent()
        assertEquals("Luis", rig.cluster.reads)
        rig.input.injectMirrorPress(FunctionId.SELECT, token, pressedAt)
        runCurrent()
        assertEquals(emptyList<String>(), dialer.placedNumbers)
        rig.input.injectMirrorPress(FunctionId.SELECT, rig.shown.renderToken, System.nanoTime())
        runCurrent()

        assertEquals(1, dialer.placeCalls)
    }

    /** Its page is drawn again every second, and its Cancel does not depend on which drawing it was. */
    @Test
    fun `a Cancel tapped on the phone as the last second passes stops the SOS`() = runTest {
        val rig = started(dialPage(MockCallDialer()))
        rig.crash.startCountdown()
        testScheduler.advanceTimeBy(13_999)
        runCurrent()
        val drawn = rig.shown
        testScheduler.advanceTimeBy(1)
        runCurrent()
        assertNotEquals("the last second is drawn", drawn.renderToken, rig.shown.renderToken)

        assertTrue(rig.crash.cancelIfCurrent(drawn.page.alertRun!!))
        testScheduler.advanceTimeBy(20_000)
        runCurrent()

        assertEquals(CrashAlertState.Idle, rig.crash.state.value)
        assertEquals(0, rig.sms.sendCount)
    }

    /** The real input and write paths over a simulated link, with the dialler as the root page. */
    private inner class RealPath(private val scope: TestScope) {
        val dialer = MockCallDialer()
        val mirror = ProjectionMirror()
        var lastFrame = ByteArray(0)
            private set
        private val transport =
            MockGattTransport(onCharacteristicWrite = { _, frame -> lastFrame = frame }).apply { connect() }
        private val gateway = DefaultControlPointGateway()
        val input = DefaultInputDispatcher(gateway)
        private val projector = DefaultScreenProjector(RequestIdGenerator(), gateway)
        private val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { dialPage(dialer) },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = mirror,
            interruptSource = object : InterruptSource {
                override val interrupting: Flow<PageProvider?> = MutableStateFlow(null)
            },
            pageVoice = null,
            cuePlayer = NoCuePlayer
        )

        suspend fun start() {
            input.startListening(transport, scope.backgroundScope)
            projector.start(transport, input.currentMode, scope.backgroundScope)
            engine.start(input, scope.backgroundScope)
            scope.runCurrent()
        }

        suspend fun notify(code: Int) = transport.emitNotification(
            SabGattUuids.SERVICE_DATA_COMM, SabGattUuids.CHAR_FUNCTION_NOTIFICATION, byteArrayOf(code.toByte())
        )

        suspend fun accept(frame: ByteArray) = transport.emitNotification(
            SabGattUuids.SERVICE_DATA_COMM,
            SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT,
            byteArrayOf(frame[0], frame[1], ReceiptStatus.SUCCESS.code.toByte())
        )

        suspend fun select(fromPhone: Boolean) {
            if (fromPhone) {
                val shown = mirror.state.value as MirrorState.Projecting
                input.injectMirrorPress(FunctionId.SELECT, shown.renderToken, System.nanoTime())
            } else {
                notify(FunctionId.SELECT.value)
            }
            scope.runCurrent()
        }
    }

    /** The press arrives, then the Receipt, and only then does the session get to run. */
    @Test
    fun `a handlebar press that arrived before the Receipt does not count after it`() = runTest {
        val path = RealPath(this).apply { start() }
        path.notify(SAB_MODE)
        runCurrent()

        path.notify(FunctionId.SELECT.value)
        path.accept(path.lastFrame)
        runCurrent()
        assertEquals(emptyList<String>(), path.dialer.placedNumbers)
        path.select(fromPhone = false)

        assertEquals(1, path.dialer.placeCalls)
    }

    /**
     * The screen goes and comes back, and the cluster answers the frame of before somewhere in
     * between. With [drainedAfter] the engine gets to run after that many of the three; with none, it
     * never sees that the screen was gone.
     */
    @Test
    fun `an answer to a frame of before the screen was lost confirms nothing once it is back`() {
        for (answerLast in listOf(false, true)) for (drainedAfter in 0..3) for (fromPhone in listOf(false, true)) runTest {
            val case = "answerLast=$answerLast, drainedAfter=$drainedAfter, fromPhone=$fromPhone"
            val path = RealPath(this).apply { start() }
            path.notify(SAB_MODE)
            runCurrent()
            val before = path.lastFrame

            val steps = listOf<suspend () -> Unit>(
                { path.notify(HU_MODE) }, { path.accept(before) }, { path.notify(SAB_MODE) }
            ).let { (lost, answered, back) -> if (answerLast) listOf(lost, back, answered) else listOf(lost, answered, back) }
            steps.forEachIndexed { index, step ->
                step()
                if (index + 1 == drainedAfter) runCurrent()
            }
            runCurrent()
            path.select(fromPhone)
            assertEquals(case, emptyList<String>(), path.dialer.placedNumbers)

            assertNotSame("$case: the page is written again", before, path.lastFrame)
            path.accept(path.lastFrame)
            runCurrent()
            path.select(fromPhone)
            assertEquals(case, 1, path.dialer.placeCalls)
        }
    }

    /** Nothing is in flight, so only the return itself can have the page written again. */
    @Test
    fun `a page accepted before the screen was lost is not one the rider has read once it is back`() = runTest {
        val path = RealPath(this).apply { start() }
        path.notify(SAB_MODE)
        runCurrent()
        path.accept(path.lastFrame)
        runCurrent()
        val before = path.lastFrame

        path.notify(HU_MODE)
        path.notify(SAB_MODE)
        runCurrent()
        path.select(fromPhone = false)

        assertEquals(emptyList<String>(), path.dialer.placedNumbers)
        assertNotSame("the page is written again", before, path.lastFrame)
    }

    /** The key before it has the engine busy, so it gets to the second one before the loss. */
    @Test
    fun `a press the engine hears before the loss of the screen does not count either`() = runTest {
        val path = RealPath(this).apply { start() }
        path.notify(SAB_MODE)
        runCurrent()
        path.accept(path.lastFrame)
        runCurrent()

        path.notify(FunctionId.VOLUME_UP.value)
        path.notify(HU_MODE)
        path.notify(SAB_MODE)
        path.select(fromPhone = false)

        assertEquals(emptyList<String>(), path.dialer.placedNumbers)
    }

    // --- Something covering the page --------------------------------------------------------

    private val notice = QueuedPopUp(
        id = "notice",
        message = "Notice",
        icon = IconId.INCOMING_MESSAGE,
        duration = 5.seconds
    )

    @Test
    fun `two presses queued on a popup close it and nothing else`() = runTest {
        val dialer = MockCallDialer()
        val rig = started(dialPage(dialer))
        rig.engine.popupManager.post(notice)

        rig.pressAtOnce(FunctionId.SELECT, FunctionId.SELECT)

        assertEquals(null, rig.shown.popUp)
        assertEquals(emptyList<String>(), dialer.placedNumbers)
        rig.press(FunctionId.SELECT)
        assertEquals("the page works again once it is back", 1, dialer.placeCalls)
    }

    @Test
    fun `a page back from under a popup commits nothing until the cluster accepts it again`() =
        whileTheNextFrameIsNotShown { notShown ->
            val dialer = MockCallDialer()
            val rig = started(dialPage(dialer))
            rig.engine.popupManager.post(notice)

            rig.cluster.answer = notShown
            rig.press(FunctionId.SELECT, FunctionId.SELECT)

            assertEquals(emptyList<String>(), dialer.placedNumbers)
        }

    /** The page redraws underneath, and the cluster takes the frame, but nobody can read it. */
    @Test
    fun `a page redrawn under a popup is not one the rider has read`() = runTest {
        val dialer = MockCallDialer()
        val rig = started(dialPage(dialer))
        rig.engine.popupManager.post(notice)
        rig.engine.invalidate()
        rig.cluster.dismissal = CompletableDeferred()

        testScheduler.advanceTimeBy(notice.duration)
        runCurrent()
        rig.press(FunctionId.SELECT)

        assertEquals(emptyList<String>(), dialer.placedNumbers)
    }

    /** The frame is older than the popup and its answer newer. */
    @Test
    fun `a frame in flight when a popup came up is not one the rider has read`() = runTest {
        val dialer = MockCallDialer()
        val rig = started(dialPage(dialer))
        rig.cluster.answer = Answer.NONE_YET
        backgroundScope.launch { rig.engine.invalidate() }
        runCurrent()
        rig.engine.popupManager.post(notice)
        rig.cluster.dismissal = CompletableDeferred()
        testScheduler.advanceTimeBy(notice.duration)
        runCurrent()
        val overPopUp = HandlebarEvent.ButtonPressed(FunctionId.SELECT)
        rig.cluster.acceptWaiting()
        runCurrent()

        rig.input.deliver(overPopUp)
        runCurrent()
        rig.cluster.dismissal?.complete(Result.success(Unit))
        runCurrent()
        rig.input.deliver(overPopUp)
        runCurrent()

        assertEquals(emptyList<String>(), dialer.placedNumbers)
    }

    @Test
    fun `an expired popup still on the cluster covers the page`() = runTest {
        val dialer = MockCallDialer()
        val rig = started(dialPage(dialer))
        val dismissal = CompletableDeferred<Result<Unit>>()
        rig.cluster.dismissal = dismissal
        rig.engine.popupManager.post(notice)
        val overPopUp = rig.shown.renderToken

        testScheduler.advanceTimeBy(notice.duration)
        runCurrent()
        assertEquals(1, rig.cluster.dismissals)
        rig.press(FunctionId.SELECT)
        rig.input.injectMirrorPress(FunctionId.SELECT, overPopUp)
        runCurrent()
        rig.input.injectMirrorPress(FunctionId.SELECT, rig.shown.renderToken)
        runCurrent()
        assertEquals(emptyList<String>(), dialer.placedNumbers)

        dismissal.complete(Result.success(Unit))
        runCurrent()
        assertEquals(emptyList<String>(), dialer.placedNumbers)
        rig.press(FunctionId.SELECT)
        assertEquals(1, dialer.placeCalls)
    }

    @Test
    fun `a page back from under a call or an SOS needs a press made after it is back`() = runTest {
        val telecom = RecordingTelecomAdapter().apply { setIncomingCall(CallInfo("Alice", "600000003")) }
        val covers = listOf(
            CallPageProvider(telecom.currentCall, englishClusterText, telecom, null),
            CrashCountdownPageProvider(crashAlert(MockSmsSender()), englishReadyText)
        )
        for (cover in covers) {
            val dialer = MockCallDialer()
            val rig = started(dialPage(dialer))
            val beforeCover = HandlebarEvent.ButtonPressed(FunctionId.SELECT)
            rig.claims.value = cover
            runCurrent()
            val overCover = HandlebarEvent.ButtonPressed(FunctionId.SELECT)
            rig.claims.value = null
            runCurrent()

            rig.input.deliver(beforeCover)
            rig.input.deliver(overCover)
            runCurrent()
            assertEquals(cover.name, emptyList<String>(), dialer.placedNumbers)
            rig.press(FunctionId.SELECT)

            assertEquals(cover.name, 1, dialer.placeCalls)
            rig.engine.stop()
        }
    }

    /** The answer lands with the native tachometer on, and says nothing about the page once back. */
    @Test
    fun `a frame accepted after the cluster took the screen back does not count on return`() = runTest {
        val dialer = MockCallDialer()
        val rig = started(dialPage(dialer))
        rig.cluster.answer = Answer.NONE_YET
        backgroundScope.launch { rig.engine.invalidate() }
        runCurrent()
        rig.input.enterMode(DashboardMode.HU_MODE)
        runCurrent()
        rig.cluster.acceptWaiting()
        runCurrent()

        rig.cluster.answer = Answer.NONE_YET
        rig.input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        val press = HandlebarEvent.ButtonPressed(FunctionId.SELECT)
        rig.cluster.acceptWaiting()
        runCurrent()
        rig.input.deliver(press)
        runCurrent()

        assertEquals(emptyList<String>(), dialer.placedNumbers)
    }

    /** Until the 0x09, a Receipt says nothing about what is on the screen. */
    @Test
    fun `a frame accepted on an assumed grant does not count once it is confirmed`() = runTest {
        val dialer = MockCallDialer()
        val rig = Rig(this, dialPage(dialer))
        rig.engine.start(rig.input, backgroundScope)
        rig.input.assumeSabMode()
        runCurrent()
        val press = HandlebarEvent.ButtonPressed(FunctionId.SELECT)

        rig.input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        rig.input.deliver(press)
        runCurrent()

        assertEquals(emptyList<String>(), dialer.placedNumbers)
    }

    @Test
    fun `a new session starts with nothing read`() = runTest {
        val dialer = MockCallDialer()
        val rig = started(dialPage(dialer))
        val overOldSession = rig.shown.renderToken
        val press = HandlebarEvent.ButtonPressed(FunctionId.SELECT)
        rig.engine.stop()
        rig.engine.start(rig.input, backgroundScope)
        runCurrent()

        rig.input.deliver(press)
        rig.input.injectMirrorPress(FunctionId.SELECT, overOldSession)
        runCurrent()

        assertEquals(emptyList<String>(), dialer.placedNumbers)
    }

    // --- What is never held back ------------------------------------------------------------

    /** Everything that holds a commit back, popups included. */
    private enum class Trouble {
        FRAME_REJECTED, FRAME_UNANSWERED, KEY_FRAME_UNANSWERED,
        POPUP_NOT_GONE_YET, POPUP_CLOSED_BUT_UNANSWERED, POPUP_DISMISSAL_LOST
    }

    /** A session in the middle of [trouble]. */
    private suspend fun TestScope.inTheMiddleOf(trouble: Trouble): Rig {
        val rig = started(CallMenuPageProvider(MockCallMenuAccess(), { error("not opened") }, englishClusterText))
        when (trouble) {
            Trouble.FRAME_REJECTED -> rig.cluster.answer = Answer.REJECT
            Trouble.FRAME_UNANSWERED -> rig.cluster.answer = Answer.NONE_YET
            Trouble.KEY_FRAME_UNANSWERED -> {
                rig.cluster.answer = Answer.NONE_YET
                rig.press(FunctionId.NEXT)
            }
            Trouble.POPUP_NOT_GONE_YET -> {
                rig.cluster.dismissal = CompletableDeferred()
                rig.engine.popupManager.post(notice)
                testScheduler.advanceTimeBy(notice.duration)
            }
            Trouble.POPUP_CLOSED_BUT_UNANSWERED -> {
                rig.cluster.dismissal = CompletableDeferred()
                rig.engine.popupManager.post(notice)
                rig.press(FunctionId.SELECT)
            }
            Trouble.POPUP_DISMISSAL_LOST -> {
                rig.cluster.dismissal = CompletableDeferred(Result.failure(ProjectionTimeoutException("no answer")))
                rig.engine.popupManager.post(notice)
                rig.press(FunctionId.SELECT)
            }
        }
        return rig
    }

    /** On the phone the Cancel goes to the alert that was drawn and presses nothing. */
    @Test
    fun `cancelling the SOS works at the first press`() {
        for (trouble in Trouble.entries) {
            for (key in listOf(FunctionId.SELECT, FunctionId.BACK, FunctionId.NEXT, FunctionId.MENU)) runTest {
                val rig = inTheMiddleOf(trouble)
                rig.crash.startCountdown()
                runCurrent()
                rig.press(key)
                assertEquals("$key, $trouble", CrashAlertState.Idle, rig.crash.state.value)
            }
            runTest {
                val rig = inTheMiddleOf(trouble)
                rig.crash.startCountdown()
                runCurrent()
                assertTrue("phone, $trouble", rig.crash.cancelIfCurrent(rig.shown.page.alertRun!!))
            }
        }
    }

    /** One press of [key] on a call, from the handlebar and from the phone, whatever the trouble. */
    private fun callWorksAtTheFirstPress(
        key: FunctionId,
        ringing: Boolean,
        count: (RecordingTelecomAdapter) -> Int
    ) {
        for (trouble in Trouble.entries) for (fromPhone in listOf(false, true)) runTest {
            val case = "$key, $trouble, fromPhone=$fromPhone"
            val rig = inTheMiddleOf(trouble)
            val telecom = RecordingTelecomAdapter().apply {
                setIncomingCall(CallInfo("Alice", "600000003"))
                if (!ringing) acceptCall()
                resetCounts()
            }
            rig.claims.value = CallPageProvider(telecom.currentCall, englishClusterText, telecom, null)
            runCurrent()
            if (fromPhone) {
                rig.input.injectMirrorPress(key, rig.shown.renderToken)
                runCurrent()
            } else {
                rig.press(key)
            }
            assertEquals(case, 1, count(telecom))
            assertEquals(case, 1, telecom.totalCalls)
        }
    }

    /** Nobody waits for the answer, so what changes meanwhile must not pile up on the wire. */
    @Test
    fun `whatever changes while a frame is unanswered is written once, as it is by then`() = runTest {
        val rig = started(CallMenuPageProvider(MockCallMenuAccess(), { error("not opened") }, englishClusterText))
        rig.cluster.answer = Answer.NONE_YET
        rig.press(FunctionId.NEXT)
        val writtenBefore = rig.cluster.written
        rig.press(FunctionId.NEXT, FunctionId.PREVIOUS, FunctionId.NEXT)
        rig.crash.startCountdown()
        runCurrent()
        assertEquals("one at a time", writtenBefore, rig.cluster.written)

        rig.cluster.acceptWaiting()
        runCurrent()

        assertEquals("the alert comes next", "Crash detected", rig.cluster.reads)
        assertEquals(writtenBefore + 1, rig.cluster.written)
    }

    @Test
    fun `answering a call works at the first press`() =
        callWorksAtTheFirstPress(FunctionId.SELECT, ringing = true) { it.acceptCalls }

    @Test
    fun `rejecting a call works at the first press`() =
        callWorksAtTheFirstPress(FunctionId.BACK, ringing = true) { it.rejectCalls }

    @Test
    fun `hanging up works at the first press`() =
        callWorksAtTheFirstPress(FunctionId.BACK, ringing = false) { it.endCalls }

    @Test
    fun `the cursor, the volume and going back never wait for the cluster`() = whileTheNextFrameIsNotShown { notShown ->
        val volume = RecordingVolumeSource()
        val page = MessageReplyPageProvider(
            recognizer = listening(),
            messageSource = aliceWrote(),
            sentLinger = MutableStateFlow(2.seconds),
            copy = englishClusterText,
            quickReplies = MutableStateFlow(listOf("One", "Two", "Three")),
            volumeSource = volume
        )
        val rig = started(page)

        rig.cluster.answer = notShown
        rig.press(FunctionId.VOLUME_UP, FunctionId.SELECT, FunctionId.NEXT, FunctionId.NEXT)
        assertEquals(1, volume.raiseCalls)
        assertEquals("Three", (page.render(0) as ProjectionFrame.MenuScreen).contentTextLine1)
        rig.press(FunctionId.BACK)

        assertTrue(page.render(0) is ProjectionFrame.LiveScreen)
    }

    private companion object {
        /** FunctionNotification codes. */
        const val SAB_MODE = 0x09
        const val HU_MODE = 0x0A

        fun TestScope.crashAlert(sms: MockSmsSender) = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = sms,
            cuePlayer = NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = {
                CrashAlertSettings(enabled = true, emergencyContactPhone = "600000009", countdownSeconds = 15)
            }
        )
    }
}
