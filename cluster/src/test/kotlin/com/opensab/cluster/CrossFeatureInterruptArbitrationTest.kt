package com.opensab.cluster

import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.garage.GarageInterruptSource
import com.opensab.cluster.garage.GaragePromptController
import com.opensab.cluster.garage.GaragePromptPageProvider
import com.opensab.cluster.garage.GarageStatus
import com.opensab.cluster.garage.garageGate
import com.opensab.cluster.message.MessagePageProvider
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.cluster.safety.CrashCountdownPageProvider
import com.opensab.cluster.safety.CrashInterruptSource
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishReadyText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.MockCuePlayer
import com.opensab.domain.audio.RecordingAudioFocus
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.call.CallShade
import com.opensab.domain.call.DefaultCallManager
import com.opensab.domain.call.LineState
import com.opensab.domain.call.PhoneCalls
import com.opensab.domain.call.PhoneLines
import com.opensab.domain.call.RecordingTelecomAdapter
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.message.MockMessageSource
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies the four-tier interrupt arbitration chain (`Crash > Call > Message > Garage`) through
 * both [combineInterruptSources] and [BaseStateManager], ensuring dismissing or cancelling each
 * tier cleanly reveals the next waiting claimant down to the root carousel.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CrossFeatureInterruptArbitrationTest {

    private val testScope = TestScope(UnconfinedTestDispatcher())

    private val garageAction = GarageAction(
        id = "g1",
        name = "Home Garage",
        url = "https://ha.local/api/webhook/garage",
    )

    private class Rig(
        scope: kotlinx.coroutines.CoroutineScope,
        val activeCall: MutableStateFlow<CallInfo?> = MutableStateFlow(null),
        calls: DefaultCallManager? = null
    ) {
        val messageSource = MockMessageSource()
        val cuePlayer = MockCuePlayer()
        val projector = RecordingScreenProjector()
        val input = FakeInputDispatcher()

        val crashController = CrashAlertController(
            alertScope = scope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = cuePlayer,
            clockMillis = { 0L },
            currentSettings = { CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15) },
        )

        val garageController = GaragePromptController(
            garageGate(
                webhookClient = { _, _ -> GarageTriggerResult.Success(200) },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = cuePlayer,
                scope = scope,
            )
        )

        val callPage = CallPageProvider(calls?.activeCall ?: activeCall, englishClusterText, calls ?: RecordingTelecomAdapter(), volumeSource = null)
        val messagePage = MessagePageProvider(
            currentMessage = messageSource.currentMessage,
            copy = englishClusterText,
            messageSource = messageSource,
            canReply = MutableStateFlow(false),
            volumeSource = null,
        )
        val rootPage = StubPageProvider(
            "RootCarousel",
            LiveScreenPresets.callStandby(requestId = 1, header = "Home", empty = "Ready"),
        )

        val interruptSource = combineInterruptSources(
            CrashInterruptSource(crashController, englishReadyText),
            PriorityInterruptSource(
                CallInterruptSource(calls?.activeCall ?: activeCall, MutableStateFlow(InboundCallMode.ALERT)) { callPage },
                MessageInterruptSource(
                    claimingScreen = messageSource.claimingScreen,
                    mode = MutableStateFlow(InboundMessageMode.READ_DIRECTLY),
                    promptPageFactory = { messagePage },
                    readPageFactory = { messagePage },
                ),
            ),
            GarageInterruptSource(garageController, englishReadyText),
        )

        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { rootPage },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = ProjectionMirror(),
            interruptSource = interruptSource,
            pageVoice = null,
            cuePlayer = cuePlayer,
            routeWriter = englishRouteWriter,
        )

        init {
            engine.start(input, scope)
        }

        fun ringCall() {
            activeCall.value = CallInfo("Ana", "+34600000000", CallStatus.RINGING)
        }

        fun endCall() {
            activeCall.value = null
        }

        fun arriveMessage() {
            messageSource.setMessage(MessageInfo(sender = "Elena", body = "Are you home?"))
        }

        fun yieldMessage() {
            messageSource.yieldScreen()
        }
    }

    @Test
    fun crashOutranksCallMessageAndGarageAndDismissingEachRevealsTheNext() = testScope.runTest {
        val rig = Rig(backgroundScope)
        rig.input.enterMode(DashboardMode.SAB_MODE)
        assertEquals("RootCarousel", rig.engine.stack.peek()?.name)

        // Tier 4: Garage prompt takes screen when idle.
        rig.garageController.present(garageAction)
        assertTrue(rig.engine.stack.peek() is GaragePromptPageProvider)

        // Tier 3: Message outranks Garage.
        rig.arriveMessage()
        assertTrue(rig.engine.stack.peek() is MessagePageProvider)

        // Tier 2: Call outranks Message (and Garage).
        rig.ringCall()
        assertTrue(rig.engine.stack.peek() is CallPageProvider)

        // Tier 1: Crash countdown outranks Call, Message, and Garage.
        rig.crashController.startCountdown(isSimulation = false)
        assertTrue(rig.engine.stack.peek() is CrashCountdownPageProvider)

        // Rider cancels Crash via handlebar press -> Call cleanly surfaces, and Cue.LEAVE sounds once.
        rig.cuePlayer.reset()
        rig.input.press(FunctionId.SELECT)
        assertEquals(CrashAlertState.Idle, rig.crashController.state.value)
        assertTrue(
            "Call must resurface after cancelling crash countdown, got ${rig.engine.stack.peek()}",
            rig.engine.stack.peek() is CallPageProvider,
        )
        assertEquals(
            "Handlebar crash cancel must play Cue.LEAVE exactly once",
            1,
            rig.cuePlayer.played.count { it == Cue.LEAVE },
        )

        // Call ends -> Message cleanly surfaces.
        rig.endCall()
        assertTrue(
            "Message must resurface after call ends, got ${rig.engine.stack.peek()}",
            rig.engine.stack.peek() is MessagePageProvider,
        )

        // Message dismissed -> Garage cleanly surfaces.
        rig.yieldMessage()
        assertTrue(
            "Garage prompt must resurface after message is dismissed, got ${rig.engine.stack.peek()}",
            rig.engine.stack.peek() is GaragePromptPageProvider,
        )

        // Garage dismissed via BACK -> returns cleanly to root carousel.
        rig.input.press(FunctionId.BACK)
        assertFalse(rig.engine.stack.hasInterrupt)
        assertEquals("RootCarousel", rig.engine.stack.peek()?.name)
    }

    /** The press that cancels the alert is the alert's: it neither answers nor ends the call under it. */
    @Test
    fun aCrashAlertDuringACallOfThePhoneNeitherTouchesItNorLosesIt() = testScope.runTest {
        val orders = mutableListOf<String>()
        val lines = MutableStateFlow<PhoneLines?>(PhoneLines(LineState.IDLE, mapOf(1 to LineState.IDLE)))
        val phone = object : PhoneCalls {
            override fun mayActOnCallsOf(packageName: String) = true
            override val mayAct = true
            override fun answerRingingCall() = orders.add("answer")
            override fun endCall() = orders.add("end")
            override val lines = lines
            override fun linesNow() = lines.value
        }
        val bus = CallNotificationBus(shadeReads = Dispatchers.Unconfined).apply { shade = CallShade { emptyList() } }
        val focus = RecordingAudioFocus()
        val calls = DefaultCallManager(bus, focus, phone)
        calls.start(backgroundScope)
        val rig = Rig(backgroundScope, calls = calls)
        rig.input.enterMode(DashboardMode.SAB_MODE)
        lines.value = PhoneLines(LineState.RINGING, mapOf(1 to LineState.RINGING))
        advanceTimeBy(1_001)
        assertTrue(rig.engine.stack.peek() is CallPageProvider)

        for (key in listOf(FunctionId.SELECT, FunctionId.BACK)) {
            rig.crashController.startCountdown(isSimulation = false)
            assertTrue(rig.engine.stack.peek() is CrashCountdownPageProvider)
            rig.input.press(key)
            assertEquals(CrashAlertState.Idle, rig.crashController.state.value)
            assertEquals(emptyList<String>(), orders)
            assertTrue(rig.engine.stack.peek() is CallPageProvider)
        }

        // Answered on the phone itself, and over, with the alert on the screen.
        rig.crashController.startCountdown(isSimulation = false)
        lines.value = PhoneLines(LineState.UP, mapOf(1 to LineState.UP))
        assertTrue(rig.engine.stack.peek() is CrashCountdownPageProvider)
        assertEquals("held once, for the whole call", 1 to 0, focus.requests.size to focus.abandoned.size)
        lines.value = PhoneLines(LineState.IDLE, mapOf(1 to LineState.IDLE))
        assertTrue(rig.engine.stack.peek() is CrashCountdownPageProvider)
        rig.input.press(FunctionId.BACK)
        assertEquals("RootCarousel", rig.engine.stack.peek()?.name)
        assertEquals(emptyList<String>(), orders)
        assertEquals(1, focus.abandoned.size)
    }

    @Test
    fun garageYieldsToActiveCallWithoutMountingUntilCallEnds() = testScope.runTest {
        val rig = Rig(backgroundScope)
        rig.input.enterMode(DashboardMode.SAB_MODE)

        rig.ringCall()
        assertTrue(rig.engine.stack.peek() is CallPageProvider)

        // Rider approaches garage while on a call: call stays on screen.
        rig.garageController.present(garageAction)
        assertTrue(
            "Active call must keep the screen over garage prompt, got ${rig.engine.stack.peek()}",
            rig.engine.stack.peek() is CallPageProvider,
        )

        // Call hangs up -> waiting garage prompt immediately takes over.
        rig.endCall()
        assertTrue(
            "Waiting garage prompt must surface once call ends, got ${rig.engine.stack.peek()}",
            rig.engine.stack.peek() is GaragePromptPageProvider,
        )
    }

    @Test
    fun crashAndGaragePagesEncodeValidWireFramesInEveryState() = testScope.runTest {
        val crashController = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = MockCuePlayer(),
            clockMillis = { testScope.testScheduler.currentTime },
            currentSettings = { CrashAlertSettings(countdownSeconds = 15) },
        )
        val crashPage = CrashCountdownPageProvider(crashController, englishReadyText)

        // Idle + Countdown wire encoding check.
        assertTrue(crashPage.render(1).encode().isNotEmpty())
        crashController.startCountdown(isSimulation = true)
        assertTrue(crashPage.render(2).encode().isNotEmpty())
        crashController.cancelShown()

        val garageController = GaragePromptController(
            garageGate(
                webhookClient = { _, _ -> GarageTriggerResult.Success(200) },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = MockCuePlayer(),
                scope = backgroundScope,
            )
        )
        val garagePage = GaragePromptPageProvider(garageController, englishReadyText)

        assertTrue(garagePage.render(3).encode().isNotEmpty())
        garageController.present(garageAction)
        assertEquals(GarageStatus.READY, garageController.activePrompt.value?.status)
        assertTrue(garagePage.render(4).encode().isNotEmpty())
        garageController.confirm()
        assertTrue(garagePage.render(5).encode().isNotEmpty())
        garageController.dismiss()
    }
}
