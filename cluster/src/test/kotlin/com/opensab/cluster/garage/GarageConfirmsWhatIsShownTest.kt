package com.opensab.cluster.garage

import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.ReadyClusterText
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.InMemoryGarageSecretStore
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
import org.junit.Test
import java.io.IOException

/**
 * Two garages close together: the prompt for one can replace the prompt for the other between two
 * frames. A press may only fire the action whose frame the cluster has accepted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GarageConfirmsWhatIsShownTest {

    private val gateA = GarageAction(id = "a", name = "Gate A", url = "https://ha.local/a")
    private val gateB = GarageAction(id = "b", name = "Gate B", url = "https://ha.local/b")

    @Test
    fun pressMadeBeforeTheNextPromptIsDrawnFiresNothing() = runTest {
        val rig = rigShowingA()

        rig.replaceAWithB()
        rig.input.press(FunctionId.SELECT)
        runCurrent()

        assertEquals("the cluster was still showing A", emptyList<String>(), rig.sent)
    }

    @Test
    fun pressWhileTheNextPromptAwaitsItsReceiptFiresNothing() = runTest {
        val rig = rigShowingA()
        val receipt = CompletableDeferred<Unit>()
        rig.projector.holdUntil = receipt
        rig.replaceAWithB()
        runCurrent()

        rig.input.press(FunctionId.SELECT)
        runCurrent()
        receipt.complete(Unit)
        runCurrent()

        assertEquals("B had not been accepted yet", emptyList<String>(), rig.sent)
    }

    @Test
    fun pressAfterTheNextPromptWasRejectedFiresNothing() = runTest {
        val rig = rigShowingA()
        rig.recording.failWith = IOException("rejected")
        rig.replaceAWithB()
        runCurrent()

        rig.input.press(FunctionId.SELECT)
        runCurrent()

        assertEquals("the cluster never accepted B", emptyList<String>(), rig.sent)
    }

    @Test
    fun pressQueuedOnOnePromptNeverFiresTheOneThatReplacedIt() = runTest {
        val rig = rigShowingA()

        // The press reaches the engine first, but the geofence swaps the prompt before it is read.
        rig.input.press(FunctionId.SELECT)
        rig.replaceAWithB()
        runCurrent()

        assertEquals("the press was made on A", emptyList<String>(), rig.sent)
    }

    @Test
    fun pressOnOneDoorNeverOpensAnotherWithTheSameName() = runTest {
        val twin = gateA.copy(id = "twin", url = "https://ha.local/twin")
        val rig = rigShowingA()
        val receipt = CompletableDeferred<Unit>()
        rig.projector.holdUntil = receipt

        rig.input.press(FunctionId.SELECT)
        rig.controller.withdraw(gateA)
        rig.controller.present(twin)
        runCurrent()
        receipt.complete(Unit)
        runCurrent()
        assertEquals("the press was made on the other door", emptyList<String>(), rig.sent)

        rig.input.press(FunctionId.SELECT)
        runCurrent()
        assertEquals(listOf("twin"), rig.sent)
    }

    @Test
    fun pressOnAWithdrawnPromptNeverConfirmsANewOneForTheSameDoor() = runTest {
        val rig = rigShowingA()

        rig.input.press(FunctionId.SELECT)
        rig.controller.withdraw(gateA)
        rig.controller.present(gateA)
        runCurrent()
        assertEquals(emptyList<String>(), rig.sent)

        rig.input.press(FunctionId.SELECT)
        runCurrent()
        assertEquals(listOf("a"), rig.sent)
    }

    @Test
    fun pressAfterTheNextPromptIsAcceptedFiresItOnce() = runTest {
        val rig = rigShowingA()
        rig.replaceAWithB()
        runCurrent()

        rig.input.press(FunctionId.SELECT)
        runCurrent()

        assertEquals(listOf("b"), rig.sent)
    }

    @Test
    fun aChangeOfLanguageDoesNotEatTheFirstPress() = runTest {
        val rig = rigShowingA()
        rig.openInRiderLanguage = "¿Abrir?"
        rig.words.refresh()
        runCurrent()
        assertEquals("¿Abrir?", (rig.recording.frames.last() as ProjectionFrame.LiveScreen).contentTextLine2)

        rig.input.press(FunctionId.SELECT)
        runCurrent()

        assertEquals(listOf("a"), rig.sent)
    }

    @Test
    fun aLanguageNotDrawnYetDoesNotEatThePressEither() = runTest {
        val rig = rigShowingA()

        rig.openInRiderLanguage = "¿Abrir?"
        rig.input.press(FunctionId.SELECT)
        runCurrent()

        assertEquals("the rider was reading A, in the words it was drawn with", listOf("a"), rig.sent)
    }

    @Test
    fun aPressWhileTheOtherLanguageAwaitsItsReceiptFiresNothing() = runTest {
        val rig = rigShowingA()
        val receipt = CompletableDeferred<Unit>()
        rig.projector.holdUntil = receipt
        rig.openInRiderLanguage = "¿Abrir?"
        rig.words.refresh()
        runCurrent()

        rig.input.press(FunctionId.SELECT)
        runCurrent()
        receipt.complete(Unit)
        runCurrent()

        assertEquals("the new page had not been accepted yet", emptyList<String>(), rig.sent)
    }

    private inner class Rig(scope: TestScope) {
        val sent = mutableListOf<String>()
        val recording = RecordingScreenProjector()
        val projector = HoldingProjector(recording)
        val input = FakeInputDispatcher()
        var openInRiderLanguage = "Open?"
        val words = ReadyClusterText(
            { if (it == ClusterToken.GARAGE_OPEN) openInRiderLanguage else englishClusterText.resolve(it) },
            scope.backgroundScope,
        )
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { action, _ ->
                    sent += action.id
                    GarageTriggerResult.Success(200)
                },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = NoCuePlayer,
                scope = scope.backgroundScope,
            )
        )

        init {
            BaseStateManager(
                screenProjector = projector,
                requestIdGenerator = RequestIdGenerator(),
                rootPageFactory = {
                    StubPageProvider("Root", LiveScreenPresets.callStandby(requestId = 1, header = "Home", empty = "Ready"))
                },
                capabilities = VehicleCapabilitiesHolder(),
                activeIndicators = ActiveIndicatorsPublisher(projector),
                projectionMirror = ProjectionMirror(),
                interruptSource = GarageInterruptSource(controller, words),
                pageVoice = null,
                cuePlayer = NoCuePlayer,
                routeWriter = englishRouteWriter,
            ).start(input, scope.backgroundScope)
        }

        /** What the geofence does when one fix leaves A's zone and enters B's. */
        fun replaceAWithB() {
            controller.withdraw(gateA)
            controller.present(gateB)
        }
    }

    private suspend fun TestScope.rigShowingA(): Rig {
        val rig = Rig(this)
        runCurrent()
        rig.input.enterMode(DashboardMode.SAB_MODE)
        rig.controller.present(gateA)
        runCurrent()
        assertEquals("Gate A", (rig.recording.frames.last() as ProjectionFrame.LiveScreen).contentTextLine1)
        return rig
    }

    /** Keeps a frame waiting for its receipt until the test releases it. */
    private class HoldingProjector(private val delegate: ScreenProjector) : ScreenProjector by delegate {
        var holdUntil: CompletableDeferred<Unit>? = null

        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
            holdUntil?.await()
            return delegate.updateBaseScreen(frame)
        }
    }
}
