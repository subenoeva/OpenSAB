package com.opensab.cluster

import com.opensab.cluster.call.CallDialPageProvider
import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.call.DialSeed
import com.opensab.cluster.garage.GaragePromptController
import com.opensab.cluster.garage.GaragePromptPageProvider
import com.opensab.cluster.message.MessageComposePageProvider
import com.opensab.cluster.message.MessageContactSelectPageProvider
import com.opensab.cluster.message.MessagePageProvider
import com.opensab.cluster.message.MessageReplyPageProvider
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.nav.NavVoiceSearchPageProvider
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.cluster.safety.CrashCountdownPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.MockCallDialer
import com.opensab.domain.call.RecordingTelecomAdapter
import com.opensab.domain.contacts.CallTarget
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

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

        /** First content line of the last frame accepted: what the rider is reading. */
        var reads: String? = null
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

        override suspend fun dismissActivePopUp(): Result<Unit> {
            dismissals++
            return dismissal?.await() ?: recording.dismissActivePopUp()
        }

        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
            if (answer == Answer.NONE_YET) waiting.await()
            if (answer == Answer.REJECT) return Result.failure(ProjectionRejectedException(0x0C))
            reads = when (frame) {
                is ProjectionFrame.LiveScreen -> frame.contentTextLine1
                is ProjectionFrame.MenuScreen -> frame.contentTextLine1
                else -> null
            }
            return recording.updateBaseScreen(frame)
        }
    }

    private class Rig(private val scope: TestScope, root: PageProvider) {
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
            interruptSource = object : InterruptSource {
                override val interrupting: Flow<PageProvider?> = claims
            },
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

    @Test
    fun `a call the cluster is not showing is not answered`() = whileTheNextFrameIsNotShown { notShown ->
        val telecom = RecordingTelecomAdapter()
        val rig = started(StubPageProvider("Music", LiveScreenPresets.idle(0)))

        rig.cluster.answer = notShown
        telecom.setIncomingCall(CallInfo("Alice", "600000003"))
        rig.claims.value = CallPageProvider(telecom.currentCall, englishClusterText, telecom, null)
        runCurrent()
        rig.press(FunctionId.SELECT)

        assertEquals(0, telecom.acceptCalls)
    }

    // --- Garage and navigation --------------------------------------------------------------

    @Test
    fun `a garage the cluster is not showing is not opened`() = whileTheNextFrameIsNotShown { notShown ->
        val opened = mutableListOf<String>()
        val controller = garage(opened)
        controller.present(home)
        val rig = started(GaragePromptPageProvider(controller))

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
        webhookClient = { action, _ ->
            opened += action.name
            GarageTriggerResult.Success(200)
        },
        secretStore = InMemoryGarageSecretStore(),
        cuePlayer = NoCuePlayer
    ).apply { attach(backgroundScope) }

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

    /** The finger was already down when the alert came up, and lifts on its Cancel. */
    @Test
    fun `a tap that cancels the SOS counts however long ago the finger went down`() = runTest {
        val crash = crashAlert()
        val rig = started(StubPageProvider("Music", LiveScreenPresets.idle(0)))
        val pressedAt = System.nanoTime()
        crash.startCountdown(isSimulation = true)
        rig.claims.value = CrashCountdownPageProvider(crash)
        runCurrent()

        rig.input.injectMirrorPress(FunctionId.SELECT, rig.shown.renderToken, pressedAt)
        runCurrent()

        assertEquals(CrashAlertState.Idle, crash.state.value)
    }

    /**
     * Same order on the wire, through the real input and write paths: the press arrives, then the
     * Receipt, and only then does the session get to run.
     */
    @Test
    fun `a handlebar press that arrived before the Receipt does not count after it`() = runTest {
        val dialer = MockCallDialer()
        var lastFrame = ByteArray(0)
        val transport = MockGattTransport(onCharacteristicWrite = { _, frame -> lastFrame = frame }).apply { connect() }
        val gateway = DefaultControlPointGateway()
        val input = DefaultInputDispatcher(gateway)
        val projector = DefaultScreenProjector(RequestIdGenerator(), gateway)
        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { dialPage(dialer) },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = ProjectionMirror(),
            interruptSource = object : InterruptSource {
                override val interrupting: Flow<PageProvider?> = MutableStateFlow(null)
            },
            pageVoice = null,
            cuePlayer = NoCuePlayer
        )
        suspend fun notify(vararg bytes: Int) = transport.emitNotification(
            SabGattUuids.SERVICE_DATA_COMM,
            SabGattUuids.CHAR_FUNCTION_NOTIFICATION,
            ByteArray(bytes.size) { bytes[it].toByte() }
        )
        suspend fun acceptLastFrame() = transport.emitNotification(
            SabGattUuids.SERVICE_DATA_COMM,
            SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT,
            byteArrayOf(lastFrame[0], lastFrame[1], ReceiptStatus.SUCCESS.code.toByte())
        )
        input.startListening(transport, backgroundScope)
        projector.start(transport, input.currentMode, backgroundScope)
        engine.start(input, backgroundScope)
        runCurrent()
        notify(0x09)
        runCurrent()

        notify(FunctionId.SELECT.value)
        acceptLastFrame()
        runCurrent()
        assertEquals(emptyList<String>(), dialer.placedNumbers)
        notify(FunctionId.SELECT.value)
        runCurrent()

        assertEquals(1, dialer.placeCalls)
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

    /** Dismiss on the phone is BACK, which would otherwise leave or hang up what is underneath. */
    @Test
    fun `a tap on a popup never reaches the page under it`() = runTest {
        val telecom = RecordingTelecomAdapter()
        val rig = started(StubPageProvider("Music", LiveScreenPresets.idle(0)))
        telecom.setIncomingCall(CallInfo("Alice", "600000003"))
        rig.claims.value = CallPageProvider(telecom.currentCall, englishClusterText, telecom, null)
        runCurrent()
        rig.cluster.dismissal = CompletableDeferred()
        rig.engine.popupManager.post(notice)
        val overPopUp = rig.shown.renderToken

        testScheduler.advanceTimeBy(notice.duration)
        runCurrent()
        rig.input.injectMirrorPress(FunctionId.BACK, overPopUp)
        runCurrent()

        assertEquals(0, telecom.rejectCalls)
    }

    @Test
    fun `a tap on the page does not close a popup that came up meanwhile`() = runTest {
        val rig = started(dialPage(MockCallDialer()))
        val overPage = rig.shown.renderToken
        rig.engine.popupManager.post(notice)

        rig.input.injectMirrorPress(FunctionId.SELECT, overPage)
        runCurrent()

        assertEquals("Notice", rig.shown.popUp?.message)
    }

    /** The modal may still be there. One press asks again, whatever the answer, and the next counts. */
    @Test
    fun `a popup whose dismissal got no answer still covers the page`() {
        val answers = listOf(Result.success(Unit), Result.failure(ProjectionRejectedException(0x0C)))
        for (secondAnswer in answers) runTest {
            val dialer = MockCallDialer()
            val rig = started(dialPage(dialer))
            rig.cluster.dismissal = CompletableDeferred(Result.failure(ProjectionTimeoutException("no answer")))
            rig.engine.popupManager.post(notice)
            rig.press(FunctionId.SELECT)

            rig.cluster.dismissal = CompletableDeferred(secondAnswer)
            rig.press(FunctionId.SELECT)
            assertEquals(emptyList<String>(), dialer.placedNumbers)
            assertEquals(2, rig.cluster.dismissals)
            rig.press(FunctionId.SELECT)

            assertEquals(1, dialer.placeCalls)
            assertEquals(2, rig.cluster.dismissals)
        }
    }

    @Test
    fun `a page back from under a call or an SOS needs a press made after it is back`() = runTest {
        val telecom = RecordingTelecomAdapter().apply { setIncomingCall(CallInfo("Alice", "600000003")) }
        val covers = listOf(
            CallPageProvider(telecom.currentCall, englishClusterText, telecom, null),
            CrashCountdownPageProvider(crashAlert())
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

    private fun TestScope.crashAlert() = CrashAlertController(
        smsSender = MockSmsSender(),
        cuePlayer = NoCuePlayer,
        clockMillis = { testScheduler.currentTime },
        currentSettings = {
            CrashAlertSettings(enabled = true, emergencyContactPhone = "600000009", countdownSeconds = 15)
        }
    ).apply { attach(backgroundScope) }

    /** Between a popup expiring and the cluster saying it is gone. */
    @Test
    fun `cancelling the SOS and rejecting a call do not wait for a popup to be gone`() = runTest {
        val crash = crashAlert()
        val telecom = RecordingTelecomAdapter().apply { setIncomingCall(CallInfo("Alice", "600000003")) }
        val pages = listOf(
            CrashCountdownPageProvider(crash),
            CallPageProvider(telecom.currentCall, englishClusterText, telecom, null)
        )
        crash.startCountdown(isSimulation = true)
        for (page in pages) {
            val rig = started(StubPageProvider("Music", LiveScreenPresets.idle(0)))
            rig.claims.value = page
            runCurrent()
            rig.cluster.dismissal = CompletableDeferred()
            rig.engine.popupManager.post(notice)
            testScheduler.advanceTimeBy(notice.duration)
            runCurrent()

            rig.press(FunctionId.BACK)
            rig.engine.stop()
        }

        assertEquals(CrashAlertState.Idle, crash.state.value)
        assertEquals(1, telecom.rejectCalls)
    }

    @Test
    fun `cancelling the SOS never waits for the cluster`() = whileTheNextFrameIsNotShown { notShown ->
        for (key in listOf(FunctionId.SELECT, FunctionId.BACK, FunctionId.NEXT, FunctionId.MENU)) {
            val crash = crashAlert()
            val rig = started(StubPageProvider("Music", LiveScreenPresets.idle(0)))

            rig.cluster.answer = notShown
            crash.startCountdown(isSimulation = true)
            rig.claims.value = CrashCountdownPageProvider(crash)
            runCurrent()
            rig.press(key)

            assertEquals("$key", CrashAlertState.Idle, crash.state.value)
            rig.engine.stop()
        }
    }

    @Test
    fun `rejecting a call never waits for the cluster`() = whileTheNextFrameIsNotShown { notShown ->
        val telecom = RecordingTelecomAdapter()
        val rig = started(StubPageProvider("Music", LiveScreenPresets.idle(0)))

        rig.cluster.answer = notShown
        telecom.setIncomingCall(CallInfo("Alice", "600000003"))
        rig.claims.value = CallPageProvider(telecom.currentCall, englishClusterText, telecom, null)
        runCurrent()
        rig.press(FunctionId.BACK)

        assertEquals(1, telecom.rejectCalls)
    }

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
}
