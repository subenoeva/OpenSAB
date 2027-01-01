package com.opensab.cluster

import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.RecordingTelecomAdapter
import com.opensab.domain.music.RecordingVolumeSource
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.projection.PopUpFunction.CALL
import com.opensab.sab.session.projection.PopUpFunction.NAVIGATION
import com.opensab.sab.session.projection.PopUpFunction.VOICE_INPUT
import com.opensab.sab.session.projection.ProjectionRejectedException
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.ClusterQuirks
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Who hears a press while the band has something to say: the crash alert, the popup, the page or nobody. */
@OptIn(ExperimentalCoroutinesApi::class)
class PopUpPressTest {

    /** Takes SELECT and BACK, like a popup with two buttons. */
    private class Heard : PopUpPress {
        val keys = mutableListOf<FunctionId>()
        override fun take(press: HandlebarEvent.ButtonPressed): Boolean {
            keys += press.functionId
            return press.functionId == FunctionId.SELECT || press.functionId == FunctionId.BACK
        }
    }

    private class Page(name: String, private val hidesStrip: Boolean = false) :
        PageProvider by StubPageProvider(name, LiveScreenPresets.idle(0)) {
        val pressed = mutableListOf<FunctionId>()
        override val hidesNavigationStrip get() = hidesStrip

        override fun mirror(): MirrorPage = mirrorPageOf(
            name,
            render(0),
            listOf(MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT))
        )

        override fun onInput(functionId: FunctionId): NavigationAction {
            pressed += functionId
            return NavigationAction.None
        }
    }

    private class Rig(private val scope: TestScope) {
        val recorder = RecordingScreenProjector()

        /** Set to hold the removals: each is written and gets no answer until this is completed. */
        var removal: CompletableDeferred<Unit>? = null

        /** Set to hold the popups the same way. */
        var showing: CompletableDeferred<Unit>? = null

        private val projector = object : ScreenProjector by recorder {
            override suspend fun showPopUp(function: PopUpFunction, content: PopUpContent): Result<Receipt> =
                recorder.showPopUp(function, content).also { showing?.await() }

            override suspend fun clearPopUp(): Result<Receipt> = recorder.clearPopUp().also { removal?.await() }
        }

        val input = FakeInputDispatcher()
        val mirror = ProjectionMirror()
        val root = Page("root")
        val claims = MutableStateFlow<PageProvider?>(null)
        val instruction = MutableStateFlow<NavInstruction?>(null)
        var alertTakesPresses = false
        val telecom = RecordingTelecomAdapter()
        val volume = RecordingVolumeSource()
        val callPage = CallPageProvider(telecom.currentCall, englishClusterText, telecom, volume)
        val onPress = Heard()
        private val capabilities = VehicleCapabilitiesHolder()

        val engine = BaseStateManager(
            screenProjector = projector,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { root },
            capabilities = capabilities,
            activeIndicators = ActiveIndicatorsPublisher(projector),
            projectionMirror = mirror,
            interruptSource = object : InterruptSource {
                override val interrupting: Flow<PageProvider?> = claims
                override fun takePress(press: HandlebarEvent.ButtonPressed) = alertTakesPresses
            },
            pageVoice = null,
            cuePlayer = NoCuePlayer,
            navInstruction = instruction,
            routeWriter = englishRouteWriter
        )
        val band get() = engine.popUpBand

        fun dropsTheBandOnAPress() = capabilities.pretend(ClusterQuirks(repaintPopUpAfterPress = true))
        val shown get() = mirror.state.value as MirrorState.Projecting
        val functions get() = recorder.shownPopUps.map { it?.first }

        suspend fun start(mode: DashboardMode = DashboardMode.SAB_MODE, capability: Int = 0x07) {
            capabilities.adopt(vehicle(capability))
            engine.start(input, scope.backgroundScope)
            scope.runCurrent()
            input.enterMode(mode)
            scope.runCurrent()
        }

        fun show(function: PopUpFunction, text: String = "Ana") {
            band.show(function, PopUpContent(text, ColorId.GREY_LIGHT), onPress.takeIf { function == CALL })
            scope.runCurrent()
        }

        fun withdraw(function: PopUpFunction) {
            band.withdraw(function)
            scope.runCurrent()
        }

        fun guide(turn: NavInstruction?) {
            instruction.value = turn
            scope.runCurrent()
        }

        suspend fun press(vararg keys: FunctionId) {
            for (key in keys) {
                input.press(key)
                scope.runCurrent()
            }
        }

        suspend fun touch(key: FunctionId) {
            input.injectMirrorPress(key, shown.renderToken)
            scope.runCurrent()
        }

        fun claimWhile(isActive: () -> Boolean) =
            band.claimKeys(CALL, KeyClaim(setOf(FunctionId.SELECT, FunctionId.BACK), isActive))

        val isRinging get() = telecom.currentCall.value?.status == CallStatus.RINGING

        fun ring(name: String, id: Long) = telecom.setIncomingCall(CallInfo(name, "0$id", CallStatus.RINGING, id = id))

        /** [name] is in progress by the time this returns, and no order counted so far. */
        fun talkTo(name: String, id: Long) {
            ring(name, id)
            telecom.acceptCall()
            telecom.resetCounts()
        }

        /** The call page is up on a cluster that takes popups and no pages. */
        suspend fun startOnCallPage() {
            start(capability = 0x03)
            claims.value = callPage
            scope.runCurrent()
        }
    }

    private val turn = NavInstruction("Turn right", "Gran Via", "200 m", ManeuverType.TURN_RIGHT)

    @Test
    fun aCallPopUpHearsThePressInHuMode() = runTest {
        val rig = Rig(this)
        rig.start(DashboardMode.HU_MODE)
        rig.show(CALL)
        rig.press(FunctionId.SELECT)

        assertEquals(listOf(FunctionId.SELECT), rig.onPress.keys)
        assertEquals(emptyList<FunctionId>(), rig.root.pressed)
    }

    @Test
    fun whatThePopUpLeavesReachesThePage() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.show(CALL)
        rig.press(FunctionId.NEXT, FunctionId.BACK)

        assertEquals(listOf(FunctionId.NEXT, FunctionId.BACK), rig.onPress.keys)
        assertEquals(listOf(FunctionId.NEXT), rig.root.pressed)
    }

    /** Whoever the press is for, the cluster has dropped the band. */
    @Test
    fun theBandHearsOfEveryPress() {
        for (alert in listOf(false, true)) runTest {
            val rig = Rig(this)
            rig.start()
            rig.dropsTheBandOnAPress()
            rig.show(CALL)
            rig.alertTakesPresses = alert
            rig.press(FunctionId.NEXT)
            advanceTimeBy(3.seconds)
            runCurrent()

            assertEquals("alert=$alert", listOf("Ana", "Ana "), rig.recorder.shownPopUps.map { it?.second?.text })
        }
    }

    @Test
    fun theCrashAlertHearsItFirst() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.show(CALL)
        rig.alertTakesPresses = true
        rig.press(FunctionId.SELECT)

        assertEquals(emptyList<FunctionId>(), rig.onPress.keys)
        assertEquals(emptyList<FunctionId>(), rig.root.pressed)
    }

    @Test
    fun aKeyThePopUpClaimsNeverReachesTheCallPage() {
        for (rejected in listOf(false, true)) runTest {
            val rig = Rig(this)
            rig.ring("Ana", 1)
            rig.startOnCallPage()
            rig.claimWhile { rig.isRinging }
            if (rejected) rig.recorder.failPopUpWith = ProjectionRejectedException(0x0C) else rig.showing = CompletableDeferred()
            rig.show(CALL)
            rig.press(FunctionId.SELECT, FunctionId.BACK)

            assertEquals("rejected=$rejected", 0, rig.telecom.totalCalls)
            assertEquals("rejected=$rejected", emptyList<FunctionId>(), rig.onPress.keys)
            rig.press(FunctionId.NEXT)
            assertEquals("a key nobody claimed is of the page", 1, rig.volume.lowerCalls)
        }
    }

    @Test
    fun aClaimThatAppearsWhileThePressWaitsStillHolds() = runTest {
        val rig = Rig(this)
        rig.talkTo("Leo", 2)
        rig.startOnCallPage()
        var ringing = false
        rig.claimWhile { ringing }
        rig.input.press(FunctionId.BACK)
        ringing = true
        runCurrent()

        assertEquals(0, rig.telecom.totalCalls)
    }

    /** Ana's popup is on its way out and Leo's call is already up: the BACK was made on Ana. */
    @Test
    fun aPressMadeUnderAClaimIsStillKeptOnceTheClaimIsOver() = runTest {
        val rig = Rig(this)
        rig.ring("Ana", 1)
        rig.startOnCallPage()
        rig.claimWhile { rig.isRinging }
        rig.show(CALL)
        val removal = CompletableDeferred<Unit>().also { rig.removal = it }
        rig.talkTo("Leo", 2)
        rig.withdraw(CALL)
        assertEquals(CALL, rig.band.covering?.function)

        // The band is resumed before the engine, which finds a claim that is over.
        removal.complete(Unit)
        rig.input.press(FunctionId.BACK)
        runCurrent()
        assertNull(rig.band.covering)
        assertEquals(0, rig.telecom.totalCalls)

        rig.press(FunctionId.BACK)
        assertEquals(1, rig.telecom.endCalls)
    }

    @Test
    fun aPressMadeUnderAClaimIsKeptHoweverTheClaimEnds() {
        for (givesBack in listOf(false, true)) runTest {
            val rig = Rig(this)
            rig.talkTo("Leo", 2)
            rig.startOnCallPage()
            var ringing = true
            rig.claimWhile { ringing }
            rig.recorder.failPopUpWith = ProjectionRejectedException(0x0C)
            rig.show(CALL)
            rig.withdraw(CALL)
            assertNull(rig.band.covering)

            rig.input.press(FunctionId.BACK)
            if (givesBack) rig.band.claimKeys(CALL, null) else ringing = false
            runCurrent()
            assertEquals("givesBack=$givesBack", 0, rig.telecom.totalCalls)

            rig.press(FunctionId.BACK)
            assertEquals("givesBack=$givesBack", 1, rig.telecom.endCalls)
        }
    }

    @Test
    fun theCrashAlertKeepsItsKeysUnderAClaim() {
        for (stillRinging in listOf(true, false)) runTest {
            val rig = Rig(this)
            val alert = Page("alert")
            rig.start()
            rig.claims.value = alert
            runCurrent()
            var ringing = true
            rig.claimWhile { ringing }
            rig.input.press(FunctionId.SELECT)
            ringing = stillRinging
            runCurrent()

            assertEquals("stillRinging=$stillRinging", listOf(FunctionId.SELECT), alert.pressed)
        }
    }

    @Test
    fun aTouchOnTheCallPageIgnoresTheClaim() = runTest {
        val rig = Rig(this)
        rig.ring("Ana", 1)
        rig.startOnCallPage()
        rig.claimWhile { rig.isRinging }
        rig.show(CALL)
        rig.touch(FunctionId.SELECT)

        assertEquals(1, rig.telecom.acceptCalls)
        assertEquals(1, rig.telecom.totalCalls)
    }

    @Test
    fun aTouchOnTheMirrorIsNotOffered() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.show(CALL)
        rig.touch(FunctionId.BACK)

        assertEquals(emptyList<FunctionId>(), rig.onPress.keys)
        assertEquals(listOf(FunctionId.BACK), rig.root.pressed)
    }

    @Test
    fun goingToHuTakesDownOnlyNavigationAndVoice() {
        runTest {
            val rig = Rig(this)
            rig.start()
            rig.guide(turn)
            rig.show(VOICE_INPUT)
            rig.input.enterMode(DashboardMode.HU_MODE)
            runCurrent()
            assertEquals(listOf(NAVIGATION, VOICE_INPUT, null), rig.functions)
        }
        for (before in listOf(true, false)) runTest {
            val rig = Rig(this)
            rig.start()
            rig.guide(turn)
            rig.show(VOICE_INPUT)
            if (before) rig.show(CALL)
            rig.input.enterMode(DashboardMode.HU_MODE)
            if (!before) rig.show(CALL)
            runCurrent()

            assertEquals("before=$before", CALL, rig.functions.last())
            assertEquals("before=$before", CALL, rig.band.covering?.function)
            rig.press(FunctionId.SELECT)
            assertEquals("before=$before", listOf(FunctionId.SELECT), rig.onPress.keys)
        }
    }

    @Test
    fun noPageIsWrittenWhenAPopUpGoesInHuMode() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.input.enterMode(DashboardMode.HU_MODE)
        runCurrent()
        val pages = rig.recorder.frames.size
        rig.show(CALL)
        rig.withdraw(CALL)

        assertEquals(listOf(CALL, null), rig.functions)
        assertEquals(pages, rig.recorder.frames.size)
    }

    @Test
    fun takingDownTheStripLeavesTheCallAnswerable() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.guide(turn)
        rig.show(CALL)
        rig.guide(null)
        rig.claims.value = Page("hiding", hidesStrip = true)
        runCurrent()

        assertEquals(listOf(NAVIGATION, CALL), rig.functions)
        rig.press(FunctionId.SELECT)
        assertEquals(listOf(FunctionId.SELECT), rig.onPress.keys)
    }

    @Test
    fun aCallPopUpLeavesTheMirrorAsItWas() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.show(CALL)
        assertNull(rig.shown.popUp)
        rig.touch(FunctionId.BACK)
        assertEquals(listOf(FunctionId.BACK), rig.root.pressed)

        rig.withdraw(CALL)
        rig.show(VOICE_INPUT, "Listening")
        rig.show(CALL)
        assertNull(rig.shown.popUp)
        rig.touch(FunctionId.BACK)
        assertEquals(2, rig.root.pressed.size)
        rig.withdraw(CALL)
        assertEquals("Listening", rig.shown.popUp?.message)
    }

    @Test
    fun listeningCanBeCancelledFromTheMirror() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.show(VOICE_INPUT, "Listening")

        val popUp = rig.shown.popUp!!
        assertEquals(VOICE_INPUT, popUp.function)
        assertEquals(listOf(FunctionId.BACK), popUp.actions.map { it.functionId })
        rig.touch(FunctionId.BACK)
        assertEquals(listOf(FunctionId.BACK), rig.root.pressed)
    }

    private companion object {
        fun vehicle(capability: Int) = KnownVehicle(
            macAddress = "02:00:00:12:34:56",
            displayName = "test",
            vehicleInfo = VehicleInformation(
                vehicleType = 0x01,
                displayCapability = byteArrayOf(capability.toByte()),
                switchType = SwitchType.TYPE_B,
                categoryId = 0x01,
                seriesCode = "0583",
                destinationId = DestinationId.EU
            ),
            firmwareVersion = null,
            clusterDisplay = ClusterDisplay.COLOR
        )
    }
}
