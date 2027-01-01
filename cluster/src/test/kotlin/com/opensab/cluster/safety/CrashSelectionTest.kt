package com.opensab.cluster.safety

import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.allRootMenuEntries
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishReadyText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.MockSmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A list touched on the phone while a crash alert comes and goes: neither one may act on the other. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrashSelectionTest {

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
        val cluster = Cluster()
        val input = FakeInputDispatcher()
        val mirror = ProjectionMirror()
        var root = newRoot()
        val controller = CrashAlertController(
            alertScope = test.backgroundScope,
            smsSender = MockSmsSender(),
            cuePlayer = NoCuePlayer,
            clockMillis = { test.testScheduler.currentTime },
            currentSettings = {
                CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222", countdownSeconds = 15)
            },
        )
        val engine = BaseStateManager(
            screenProjector = cluster,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { newRoot().also { root = it } },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(cluster),
            projectionMirror = mirror,
            interruptSource = CrashInterruptSource(controller, englishReadyText),
            pageVoice = null,
            cuePlayer = NoCuePlayer,
            routeWriter = englishRouteWriter,
        )

        private fun newRoot() = RootMenuPageProvider(
            navigationStop = null,
            entries = allRootMenuEntries(),
            pageFactory = {
                StubPageProvider(name = "opened", frame = LiveScreenPresets.music(0, "Music", "a", "b", true))
            },
            copy = englishClusterText,
            musicState = null,
            navInstruction = null,
            activeCall = null,
            currentWeather = null,
            currentMessage = null,
            musicLoadingPageFactory = null,
            messageMenuPageFactory = null,
            routeWriter = englishRouteWriter,
        )

        suspend fun open() {
            engine.start(input, test.backgroundScope)
            input.enterMode(DashboardMode.SAB_MODE)
            test.runCurrent()
        }

        fun crash() {
            controller.startCountdown()
            test.runCurrent()
        }

        suspend fun select(index: Int, token: Long) {
            input.injectMirrorSelection(index, token)
            test.runCurrent()
        }

        val drawn: Long get() = (mirror.state.value as MirrorState.Projecting).renderToken
        val alerting: Boolean get() = controller.state.value is CrashAlertState.Countdown
    }

    @Test
    fun aSelectionUnderAnAlertNeitherCancelsItNorMovesTheListBehind() = runTest {
        val rig = Rig(this).apply { open() }
        val list = rig.drawn
        rig.crash()

        rig.select(4, list)
        rig.select(4, rig.drawn)

        assertTrue(rig.alerting)
        assertEquals(0, rig.root.selectionIndex)
    }

    /** The list answers at once, and so does the alert, on a cluster that answers nothing. */
    @Test
    fun aClusterThatDoesNotAnswerHoldsUpNeitherTheListNorTheAlert() = runTest {
        val rig = Rig(this).apply { open() }
        rig.cluster.stalled = CompletableDeferred()
        rig.input.press(FunctionId.NEXT)
        runCurrent()
        val list = rig.drawn
        rig.select(4, list)
        assertEquals(4, rig.root.selectionIndex)

        rig.crash()
        rig.select(2, list)

        assertTrue(rig.alerting)
        assertEquals("CrashCountdownPage", (rig.mirror.state.value as MirrorState.Projecting).page.pageName)
        assertEquals(4, rig.root.selectionIndex)
    }

    @Test
    fun thePressThatCancelsLeavesTheListWhereItWasAndItCanBeTouchedAgain() = runTest {
        val rig = Rig(this).apply { open() }
        val before = rig.drawn
        rig.select(2, before)
        val list = rig.drawn
        rig.crash()

        rig.input.press(FunctionId.NEXT)
        runCurrent()
        assertEquals(CrashAlertState.Idle, rig.controller.state.value)
        assertEquals(2, rig.root.selectionIndex)

        rig.select(5, list)
        assertEquals("Read off the list as it was before the alert", 2, rig.root.selectionIndex)
        rig.select(5, rig.drawn)
        assertEquals(5, rig.root.selectionIndex)
    }

    @Test
    fun aSelectionDoesNotCancelAnAlertWhileTheTachometerOwnsTheScreen() = runTest {
        val rig = Rig(this).apply { open() }
        val list = rig.drawn
        rig.input.enterMode(DashboardMode.HU_MODE)
        rig.crash()

        rig.select(4, list)

        assertTrue(rig.alerting)
        assertEquals(0, rig.root.selectionIndex)
    }

    @Test
    fun aSelectionFromTheSessionBeforeReachesNothingInTheNext() = runTest {
        val rig = Rig(this).apply { open() }
        val list = rig.drawn
        rig.crash()
        rig.engine.stop()
        rig.input.enterMode(DashboardMode.HU_MODE)
        rig.open()

        rig.select(4, list)
        assertTrue("The alert goes on through the reconnection", rig.alerting)
        rig.input.press(FunctionId.SELECT)
        runCurrent()
        rig.select(4, list)

        assertEquals(CrashAlertState.Idle, rig.controller.state.value)
        assertEquals(0, rig.root.selectionIndex)
    }
}
