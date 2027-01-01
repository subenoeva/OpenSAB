package com.opensab.cluster.ride

import com.opensab.cluster.AnsweringCluster
import com.opensab.cluster.AnsweringCluster.Answer
import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.InterruptSource
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.PageProvider
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.text.englishClusterText
import com.opensab.cluster.text.englishRideFigures
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.ride.BatteryState
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.settings.RideSettings
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** The same key pauses, resumes and starts, over a real engine and a real recorder. */
@OptIn(ExperimentalCoroutinesApi::class)
class RidePressesTest {

    private class Rig(private val scope: TestScope) {
        private val settings = MutableStateFlow(RideSettings())

        /** While set, a ride that starts waits here to read the settings, and so does not open. */
        var settingsHeld: CompletableDeferred<Unit>? = null
        val rides = RideRecorderRig(scope, flow {
            settingsHeld?.await()
            emitAll(settings)
        })
        val cluster = AnsweringCluster()
        val input = FakeInputDispatcher()
        val mirror = ProjectionMirror()
        private val page = RidePageProvider(
            rides.controller, settings, englishClusterText, englishRideFigures, volumeSource = null,
            actionsPageFactory = { _, _ -> StubPageProvider("actions", LiveScreenPresets.idle(1)) },
            nowMillis = rides::nowMillis
        )
        private val engine = BaseStateManager(
            screenProjector = cluster,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { page },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(cluster),
            projectionMirror = mirror,
            interruptSource = object : InterruptSource {
                override val interrupting = MutableStateFlow<PageProvider?>(null)
            },
            pageVoice = null,
            cuePlayer = NoCuePlayer,
            routeWriter = englishRouteWriter
        )

        /** A ride with a fix, on the page and accepted by the cluster. */
        suspend fun recording() {
            rides.connect()
            scope.runCurrent()
            rides.fix(1)
            engine.start(input, scope.backgroundScope)
            scope.runCurrent()
            input.enterMode(DashboardMode.SAB_MODE)
            scope.runCurrent()
            assertEquals(LiveRideStatus.RECORDING, rides.controller.live.value?.status)
        }

        suspend fun back() {
            input.press(FunctionId.BACK)
            scope.runCurrent()
        }

        fun acceptOne() {
            cluster.acceptOne()
            scope.runCurrent()
        }
    }

    @Test
    fun anImmediateFixDoesNotLetASecondPressPause() = runTest {
        val rig = Rig(this)
        rig.recording()
        rig.rides.controller.endAndSave()
        runCurrent()
        rig.rides.calls.clear()

        // The cluster shows the stopped ride, and from here on it answers when told.
        rig.cluster.answer = Answer.NONE_YET
        val settingsRead = CompletableDeferred<Unit>().also { rig.settingsHeld = it }
        val written = rig.cluster.written
        rig.back()
        assertEquals(listOf("startNew"), rig.rides.calls)
        assertEquals("the frame of a ride about to start is on its way", written + 1, rig.cluster.written)
        assertNull(rig.rides.controller.live.value)

        settingsRead.complete(Unit)
        runCurrent()
        rig.rides.fix(10)
        runCurrent()
        assertEquals(LiveRideStatus.RECORDING, rig.rides.controller.live.value?.status)
        rig.back()
        assertEquals("nothing accepted yet", listOf("startNew"), rig.rides.calls)

        rig.acceptOne()
        assertEquals("the first frame of the new ride follows", written + 2, rig.cluster.written)
        rig.back()
        assertEquals("what was accepted is the frame before the ride", listOf("startNew"), rig.rides.calls)

        rig.acceptOne()
        rig.back()
        assertEquals(listOf("startNew", "pause"), rig.rides.calls)
    }

    @Test
    fun aPressMeantToPauseNeverStartsARide() = runTest {
        val rig = Rig(this)
        rig.recording()
        val drawn = (rig.mirror.state.value as MirrorState.Projecting).renderToken
        val early = HandlebarEvent.ButtonPressed(FunctionId.BACK)

        rig.cluster.answer = Answer.NONE_YET
        rig.rides.battery.value = BatteryState(percent = 1, charging = false)
        runCurrent()
        // Plugged in again: from here on only the press itself keeps a ride from starting.
        rig.rides.battery.value = BatteryState(percent = 50, charging = true)
        runCurrent()
        assertNotNull(rig.rides.controller.halted.value)

        rig.back()
        assertEquals("the cluster still shows it recording", emptyList<String>(), rig.rides.calls)
        rig.input.injectMirrorPress(FunctionId.BACK, drawn)
        runCurrent()
        assertEquals("a touch on the drawing of before", emptyList<String>(), rig.rides.calls)

        rig.cluster.acceptWaiting()
        runCurrent()
        rig.input.deliver(early)
        runCurrent()
        assertEquals("made before the ride was seen stopped", emptyList<String>(), rig.rides.calls)

        rig.back()
        assertEquals(listOf("startNew"), rig.rides.calls)
    }
}
