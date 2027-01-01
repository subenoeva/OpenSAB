package com.opensab.cluster

import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoAudioFocus
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.RecordingTelecomAdapter
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.domain.speech.MockSpeechSynthesizer
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A cluster that takes indicators and no pages. The engine runs whole, for the phone and for the
 * voice, and writes none of it: the projector here has no policy that would stop a page.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class IndicatorsOnlyClusterTest {

    /** Two lines and a cursor that NEXT moves. */
    private class Menu : PageProvider by StubPageProvider("Menu", LiveScreenPresets.idle(0)) {
        private var cursor = 0

        override fun render(requestId: Int): ProjectionFrame =
            LiveScreenPresets.callStandby(requestId, "Menu", "$cursor")

        override fun mirror(): MirrorPage = mirrorPageOf(name, render(0), actions = emptyList())

        override fun onInput(functionId: FunctionId): NavigationAction {
            if (functionId != FunctionId.NEXT) return NavigationAction.None
            cursor++
            return NavigationAction.Invalidate
        }
    }

    /** Says one thing and, when told to, leaves for [next]. */
    private class Working(private val next: PageProvider) :
        PageProvider by StubPageProvider("Working", LiveScreenPresets.idle(0)), SpeakingPage, WorkingPage {

        val done = CompletableDeferred<Unit>()
        override val speech = flowOf(listOf(SpeechRequest(SpeechToken.CALL_RINGING_UNKNOWN)))

        override suspend fun work(): NavigationAction {
            done.await()
            return NavigationAction.Replace(next)
        }
    }

    /** SELECT sends, or acts on [figure], depending on what [action] says of the key; NEXT does neither. */
    private class Acting(private val action: (figure: String) -> MirrorAction) :
        PageProvider by StubPageProvider("Acting", LiveScreenPresets.idle(0)) {
        val pressed = mutableListOf<FunctionId>()

        override fun mirror(): MirrorPage = mirrorPageOf(name, render(0), actions = listOf(action("7")))

        override fun onInput(functionId: FunctionId): NavigationAction {
            pressed += functionId
            return NavigationAction.None
        }
    }

    private class Rig(
        private val test: TestScope,
        root: PageProvider,
        displayCapability: ByteArray = byteArrayOf(0x01)
    ) {
        val projector = RecordingScreenProjector()
        val input = FakeInputDispatcher()
        val mirror = ProjectionMirror()
        val voice = MockSpeechSynthesizer()
        val claims = MutableStateFlow<PageProvider?>(null)
        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { root },
            capabilities = VehicleCapabilitiesHolder().apply { adopt(vehicle(displayCapability)) },
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = mirror,
            interruptSource = object : InterruptSource {
                override val interrupting = claims
            },
            pageVoice = PageVoice(
                { request -> "said:${request.token}" },
                voice,
                sessionScope = test.backgroundScope,
                audioFocus = NoAudioFocus,
                verbosity = { VoiceVerbosity.STANDARD },
                inCall = flowOf(false)
            ),
            cuePlayer = NoCuePlayer,
            routeWriter = englishRouteWriter
        )

        val shown: MirrorState.Projecting get() = mirror.state.value as MirrorState.Projecting

        suspend fun press(key: FunctionId) {
            input.press(key)
            test.runCurrent()
        }

        suspend fun touch(key: FunctionId) {
            input.injectMirrorPress(key, shown.renderToken)
            test.runCurrent()
        }
    }

    private suspend fun TestScope.started(
        root: PageProvider,
        displayCapability: ByteArray = byteArrayOf(0x01)
    ): Rig {
        val rig = Rig(this, root, displayCapability)
        rig.engine.start(rig.input, backgroundScope)
        runCurrent()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        runCurrent()
        return rig
    }

    @Test
    fun aPageIsMountedAndDrawnButNotWritten() = runTest {
        val rig = started(Menu())

        assertEquals(emptyList<ProjectionFrame>(), rig.projector.frames)
        assertEquals("Menu", rig.shown.page.pageName)
        assertEquals("Menu", rig.engine.stack.peek()?.name)
        assertEquals(MirrorDelivery.IndicatorsOnly, rig.shown.delivery)
    }

    @Test
    fun theMirrorNeverWaitsForAReceipt() = runTest {
        val second = Menu()
        val rig = started(StubPageProvider("Root", LiveScreenPresets.idle(0), { NavigationAction.Next(second) }))
        val deliveries = mutableListOf<MirrorDelivery>()
        backgroundScope.launch {
            rig.mirror.state.collect { if (it is MirrorState.Projecting) deliveries += it.delivery }
        }
        runCurrent()

        rig.press(FunctionId.SELECT)

        assertEquals("Menu", rig.shown.page.pageName)
        assertEquals(MirrorDelivery.IndicatorsOnly, deliveries.last())
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun theVoiceAndTheWorkOfThePageStillRun() = runTest {
        val working = Working(next = Menu())
        val rig = started(working)
        assertEquals(listOf("said:CALL_RINGING_UNKNOWN"), rig.voice.utterances.map { it.text })

        working.done.complete(Unit)
        runCurrent()

        assertEquals("Menu", rig.shown.page.pageName)
    }

    @Test
    fun theMenuStillMoves() = runTest {
        val rig = started(Menu())
        assertEquals(listOf("0"), rig.shown.page.lines)

        rig.press(FunctionId.NEXT)

        assertEquals(listOf("1"), rig.shown.page.lines)
        assertEquals(emptyList<ProjectionFrame>(), rig.projector.frames)
    }

    @Test
    fun aClusterThatDeclaresNothingIsWrittenPages() = runTest {
        val rig = started(Menu(), displayCapability = byteArrayOf())

        assertEquals(1, rig.projector.frames.size)
        assertEquals(MirrorDelivery.Confirmed, rig.shown.delivery)
    }

    private suspend fun TestScope.ringing(phone: RecordingTelecomAdapter): Rig {
        val rig = started(Menu())
        phone.setIncomingCall(CallInfo("Ana", "+34600000000", CallStatus.RINGING, id = 1))
        rig.claims.value = CallPageProvider(phone.currentCall, englishClusterText, phone, null)
        runCurrent()
        assertEquals("CallPage", rig.shown.page.pageName)
        return rig
    }

    @Test
    fun selectAnswersARingingCall() = runTest {
        val phone = RecordingTelecomAdapter()
        ringing(phone).press(FunctionId.SELECT)

        assertEquals(1, phone.acceptCalls)
        assertEquals(1, phone.totalCalls)
    }

    @Test
    fun backTurnsItDown() = runTest {
        val phone = RecordingTelecomAdapter()
        ringing(phone).press(FunctionId.BACK)

        assertEquals(1, phone.rejectCalls)
        assertEquals(1, phone.totalCalls)
    }

    @Test
    fun backHangsUpALiveCall() = runTest {
        val phone = RecordingTelecomAdapter()
        val rig = ringing(phone)
        phone.acceptCall()
        phone.resetCounts()
        runCurrent()

        rig.press(FunctionId.BACK)

        assertEquals(1, phone.endCalls)
        assertEquals(1, phone.totalCalls)
    }

    /** The rider would be sending something no screen in front of them has shown. */
    @Test
    fun aHandlebarPressThatWouldSendAMessageIsDropped() = runTest {
        val page = Acting { SENDS }
        val rig = started(page)
        val drawn = rig.shown.renderToken

        rig.press(FunctionId.SELECT)

        assertEquals(emptyList<FunctionId>(), page.pressed)
        assertEquals("nothing to repair by drawing it again", drawn, rig.shown.renderToken)
    }

    @Test
    fun aHandlebarPressOnAFigureNobodySawIsDropped() = runTest {
        val page = Acting { figure -> OPENS.copy(seenAs = figure) }
        val rig = started(page)
        val drawn = rig.shown.renderToken

        rig.press(FunctionId.SELECT)

        assertEquals(emptyList<FunctionId>(), page.pressed)
        assertEquals(drawn, rig.shown.renderToken)
    }

    @Test
    fun aTouchOnTheMirrorSendsIt() = runTest {
        val page = Acting { SENDS }
        val rig = started(page)

        rig.touch(FunctionId.SELECT)

        assertEquals(listOf(FunctionId.SELECT), page.pressed)
    }

    @Test
    fun aPressWithoutCommitsWorks() = runTest {
        val page = Acting { SENDS }
        val rig = started(page)

        rig.press(FunctionId.NEXT)

        assertEquals(listOf(FunctionId.NEXT), page.pressed)
    }

    @Test
    fun aLiveCallIsNotDrawnAgainWithEachPress() = runTest {
        val phone = RecordingTelecomAdapter()
        val rig = ringing(phone)
        phone.acceptCall()
        runCurrent()
        val drawn = rig.shown.renderToken

        rig.press(FunctionId.VOLUME_UP)

        assertEquals(drawn, rig.shown.renderToken)
    }

    private companion object {
        val SENDS = MirrorAction(MirrorActionToken.SEND_MESSAGE, FunctionId.SELECT, MirrorSlot.PRIMARY)
        val OPENS = MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY)

        fun vehicle(displayCapability: ByteArray) = KnownVehicle(
            macAddress = "02:00:00:12:34:56",
            displayName = "test",
            vehicleInfo = VehicleInformation(
                vehicleType = 0x01,
                displayCapability = displayCapability,
                switchType = SwitchType.TYPE_B,
                categoryId = 0x01,
                seriesCode = "044F",
                destinationId = DestinationId.EU
            )
        )
    }
}
