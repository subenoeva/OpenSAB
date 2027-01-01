package com.opensab.cluster.safety

import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.cancelShown
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.text.englishReadyText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * A press belongs to the alert there was when it was made, however long the engine takes to get to
 * it: it never cancels a later alert, and it is never lost for the one it was made on.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashPressOwnershipTest {

    /** Holds every base frame while [stalled], like a cluster that does not answer. */
    private class Cluster(
        private val recording: RecordingScreenProjector = RecordingScreenProjector()
    ) : ScreenProjector by recording {
        var stalled: CompletableDeferred<Unit>? = null
        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
            stalled?.await()
            return recording.updateBaseScreen(frame)
        }
    }

    private class Rig(private val test: TestScope) {
        val sms = MockSmsSender()
        val cluster = Cluster()
        val input = FakeInputDispatcher()
        val mirror = ProjectionMirror()
        val pressesOnRoot = mutableListOf<FunctionId>()
        val root = StubPageProvider(
            "Root",
            LiveScreenPresets.callStandby(1, "Home", "Ready"),
            inputResult = { pressesOnRoot += it; NavigationAction.Invalidate },
        )
        val controller = CrashAlertController(
            alertScope = test.backgroundScope,
            smsSender = object : SmsSender by sms {
                override suspend fun send(
                    recipientNumber: String,
                    text: String,
                    tryCommit: () -> Boolean,
                    onDispatchRejected: () -> Unit,
                ): SmsSendResult = when {
                    !tryCommit() -> SmsSendResult.FAILED
                    sms.send(recipientNumber, text) -> SmsSendResult.SENT
                    else -> SmsSendResult.FAILED
                }
            },
            cuePlayer = NoCuePlayer,
            clockMillis = { test.testScheduler.currentTime },
            currentSettings = {
                CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15)
            },
        )
        val engine = BaseStateManager(
            screenProjector = cluster,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { root },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(cluster),
            projectionMirror = mirror,
            interruptSource = CrashInterruptSource(controller, englishReadyText),
            pageVoice = null,
            cuePlayer = NoCuePlayer,
            routeWriter = englishRouteWriter,
        )

        suspend fun start(mode: DashboardMode) {
            engine.start(input, test.backgroundScope)
            test.runCurrent()
            input.enterMode(mode)
            test.runCurrent()
        }

        /** The render on the phone right now: what a finger going down would be on. */
        val drawn: Long get() = (mirror.state.value as MirrorState.Projecting).renderToken

        /** The alert on the phone right now, which is what its Cancel names. */
        val drawnAlert: AlertRunId get() = (mirror.state.value as MirrorState.Projecting).page.alertRun!!

        fun smsSentAtTheEnd(): Int {
            test.advanceTimeBy(30_000)
            test.runCurrent()
            return sms.sentMessages.size
        }
    }

    /** The cluster showing pages and the tachometer owning the screen take presses the same way. */
    private fun inBothModes(scenario: suspend TestScope.(Rig) -> Unit) {
        for (mode in DashboardMode.entries) runTest {
            val rig = Rig(this)
            rig.start(mode)
            scenario(rig)
        }
    }

    @Test
    fun aPressMadeDuringATestDoesNotCancelTheRealAlertThatReplacesIt() = inBothModes { rig ->
        rig.controller.startCountdown(isSimulation = true)
        runCurrent()
        rig.input.press(FunctionId.SELECT)
        rig.controller.startCountdown()

        assertEquals(1, rig.smsSentAtTheEnd())
    }

    @Test
    fun aPressMadeBeforeAnyAlertDoesNotCancelIt() = inBothModes { rig ->
        rig.input.press(FunctionId.SELECT)
        rig.controller.startCountdown()

        assertEquals(1, rig.smsSentAtTheEnd())
    }

    @Test
    fun aPressMadeRightAfterTheAlertStartsCancelsIt() = inBothModes { rig ->
        rig.controller.startCountdown()
        rig.input.press(FunctionId.SELECT)

        assertEquals(0, rig.smsSentAtTheEnd())
    }

    @Test
    fun aPressMadeRightAfterARealAlertReplacesATestCancelsIt() = inBothModes { rig ->
        rig.controller.startCountdown(isSimulation = true)
        runCurrent()
        rig.controller.startCountdown()
        rig.input.press(FunctionId.SELECT)

        assertEquals(0, rig.smsSentAtTheEnd())
    }

    @Test
    fun aPressMadeBetweenTwoAlertsDoesNotCancelTheSecond() = inBothModes { rig ->
        rig.controller.startCountdown()
        runCurrent()
        rig.controller.cancelShown()
        rig.input.press(FunctionId.SELECT)
        rig.controller.startCountdown()

        assertEquals(1, rig.smsSentAtTheEnd())
    }

    @Test
    fun thePressThatEndsARealAlertDoesNotReachTheTestStartedRightAfter() = inBothModes { rig ->
        rig.controller.startCountdown()
        runCurrent()
        rig.input.press(FunctionId.SELECT)
        rig.controller.startCountdown(isSimulation = true)
        runCurrent()

        assertEquals(CrashAlertState.Countdown(15, isSimulation = true), rig.controller.state.value)
        assertEquals(0, rig.smsSentAtTheEnd())
    }

    @Test
    fun aPressIsNotHeldUpByAClusterThatDoesNotAnswer() = runTest {
        val rig = Rig(this)
        rig.start(DashboardMode.SAB_MODE)
        rig.cluster.stalled = CompletableDeferred()
        rig.input.press(FunctionId.NEXT)
        runCurrent()
        rig.controller.startCountdown()
        runCurrent()
        rig.input.press(FunctionId.SELECT)

        assertEquals(0, rig.smsSentAtTheEnd())
    }

    @Test
    fun aPressReceivedBeforeTheSessionClosesStillCancels() = inBothModes { rig ->
        rig.controller.startCountdown()
        runCurrent()
        rig.input.press(FunctionId.SELECT)
        rig.engine.stop()

        assertEquals(0, rig.smsSentAtTheEnd())
    }

    @Test
    fun aPressReceivedAsSoonAsTheSessionOpensCancels() = runTest {
        val rig = Rig(this)
        rig.controller.startCountdown()
        runCurrent()
        rig.engine.start(rig.input, backgroundScope)
        rig.input.press(FunctionId.SELECT)

        assertEquals(0, rig.smsSentAtTheEnd())
    }

    /** Cancel on the mirror goes to the controller, so a press on it is no second way in. */
    @Test
    fun aMirrorPressIsNotAHandlebarPress() = runTest {
        val rig = Rig(this)
        rig.start(DashboardMode.SAB_MODE)
        rig.controller.startCountdown()
        runCurrent()
        rig.input.injectMirrorPress(FunctionId.SELECT, rig.drawn)

        assertEquals(1, rig.smsSentAtTheEnd())
        assertEquals(emptyList<FunctionId>(), rig.pressesOnRoot)
    }

    @Test
    fun aPressThatCancelsDoesNothingElse() = runTest {
        val rig = Rig(this)
        rig.start(DashboardMode.SAB_MODE)
        rig.controller.startCountdown()
        rig.input.press(FunctionId.SELECT)
        runCurrent()

        assertEquals(emptyList<FunctionId>(), rig.pressesOnRoot)
    }

    @Test
    fun aPressWhileItWaitsToRetryCancelsTheRest() = inBothModes { rig ->
        rig.sms.nextResult = false
        rig.controller.startCountdown()
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(CrashAlertState.SosRetryPending, rig.controller.state.value)
        rig.input.press(FunctionId.SELECT)

        assertEquals(1, rig.smsSentAtTheEnd())
    }

    @Test
    fun aPressMadeDuringATestDoesNotStopTheRetriesOfTheRealAlertThatReplacesIt() = inBothModes { rig ->
        rig.sms.nextResult = false
        rig.controller.startCountdown(isSimulation = true)
        runCurrent()
        rig.input.press(FunctionId.SELECT)
        rig.controller.startCountdown()

        assertEquals("The first attempt and one retry", 2, rig.smsSentAtTheEnd())
    }

    @Test
    fun aTapDrawnForATestDoesNotCancelTheRealAlertThatReplacesIt() = runTest {
        val rig = Rig(this)
        rig.start(DashboardMode.SAB_MODE)
        rig.controller.startCountdown(isSimulation = true)
        runCurrent()
        rig.controller.startCountdown()
        rig.controller.cancelIfCurrent(rig.drawnAlert)

        assertEquals(1, rig.smsSentAtTheEnd())
    }

    @Test
    fun aTapDrawnForAnAlertDoesNotCancelTheNextWhileTheClusterDoesNotAnswer() = runTest {
        val rig = Rig(this)
        rig.start(DashboardMode.SAB_MODE)
        rig.controller.startCountdown()
        runCurrent()
        rig.cluster.stalled = CompletableDeferred()
        advanceTimeBy(1_001)
        val drawn = rig.drawnAlert
        rig.controller.cancelShown()
        rig.controller.startCountdown()
        advanceTimeBy(2_100)
        assertNotEquals("The phone does not wait for the cluster to draw the next", drawn, rig.drawnAlert)
        rig.controller.cancelIfCurrent(drawn)
        rig.cluster.stalled?.complete(Unit)
        rig.cluster.stalled = null

        assertEquals(1, rig.smsSentAtTheEnd())
    }

    @Test
    fun aTapDrawnForAnotherPageDoesNotCancelTheAlertThatCoversIt() = runTest {
        val rig = Rig(this)
        rig.start(DashboardMode.SAB_MODE)
        val drawn = rig.drawn
        rig.controller.startCountdown()
        rig.input.injectMirrorPress(FunctionId.SELECT, drawn)

        assertEquals(1, rig.smsSentAtTheEnd())
    }

    /** Both read "15 s", so only the identity tells the phone that it has to draw the second. */
    @Test
    fun anAlertThatReplacesAnEqualOneCanBeCancelledFromTheMirror() = runTest {
        val rig = Rig(this)
        rig.start(DashboardMode.SAB_MODE)
        rig.controller.startCountdown()
        runCurrent()
        rig.controller.cancelShown()
        rig.controller.startCountdown()
        runCurrent()
        rig.controller.cancelIfCurrent(rig.drawnAlert)

        assertEquals(0, rig.smsSentAtTheEnd())
    }

    @Test
    fun dismissingAPopUpOnTheMirrorLeavesTheAlertBehindIt() = runTest {
        val rig = Rig(this)
        rig.start(DashboardMode.SAB_MODE)
        rig.controller.startCountdown()
        runCurrent()
        rig.mirror.publishPopUp(MirrorPopUp("low-battery", "Low battery", PopUpFunction.VOICE_INPUT, emptyList()))
        rig.input.injectMirrorPress(FunctionId.SELECT, rig.drawn)

        assertEquals(1, rig.smsSentAtTheEnd())
    }
}
