package com.opensab.cluster.call

import com.opensab.cluster.BaseStateManager
import com.opensab.cluster.CallInterruptSource
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.StubPageProvider
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.NoAudioFocus
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallCommands
import com.opensab.domain.call.CallNotificationBus
import com.opensab.domain.call.CallNotificationDriver
import com.opensab.domain.call.DefaultCallManager
import com.opensab.domain.settings.InboundCallMode
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Two calls at once, through the real call manager and the real engine. A key acts on the call, and
 * does the thing, that the rider had in front of them when they pressed it, or it does nothing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallCommandIdentityTest {

    /** Accepts every frame, unless it is told not to answer for a while. */
    private class Cluster(
        private val recording: RecordingScreenProjector = RecordingScreenProjector()
    ) : ScreenProjector by recording {
        private var silence: CompletableDeferred<Unit>? = null

        /** Who the last accepted frame was about. */
        var reads: String? = null
            private set

        fun goSilent() {
            silence = CompletableDeferred()
        }

        fun answer() {
            silence?.complete(Unit)
            silence = null
        }

        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
            silence?.await()
            reads = (frame as ProjectionFrame.LiveScreen).contentTextLine1
            return recording.updateBaseScreen(frame)
        }
    }

    private class Rig(private val test: TestScope) {
        private val bus = CallNotificationBus()
        private val phone = CallNotificationDriver(bus)
        private val manager = DefaultCallManager(bus, NoAudioFocus) { test.testScheduler.currentTime }
        val cluster = Cluster()
        private val input = FakeInputDispatcher()
        private val mirror = ProjectionMirror()
        val done = mutableListOf<String>()
        private val engine = BaseStateManager(
            screenProjector = cluster,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { StubPageProvider("Home", LiveScreenPresets.idle(0)) },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(cluster),
            projectionMirror = mirror,
            interruptSource = CallInterruptSource(manager.activeCall, MutableStateFlow(InboundCallMode.ALERT)) {
                CallPageProvider(manager.activeCall, englishClusterText, manager, null)
            },
            pageVoice = null,
            cuePlayer = NoCuePlayer
        )

        val shown: MirrorState.Projecting get() = mirror.state.value as MirrorState.Projecting

        suspend fun start() {
            manager.start(test.backgroundScope)
            engine.start(input, test.backgroundScope)
            test.runCurrent()
            input.enterMode(DashboardMode.SAB_MODE)
            test.runCurrent()
        }

        fun rings(name: String, key: String = name) = post(name, key, callType = 1)
        fun talking(name: String, key: String = name) = post(name, key, callType = 2)
        fun ends(key: String) = phone.remove(key)

        private fun post(name: String, key: String, callType: Int) = phone.post(
            callerName = name,
            callType = callType,
            key = key,
            commands = object : CallCommands {
                override fun answer() = done.add("answer $name")
                override fun reject() = done.add("reject $name")
                override fun disconnect() = done.add("hang up $name")
            }
        )

        /** A press on what is there now, to be delivered whenever the test says. */
        fun press(key: FunctionId, fromPhone: Boolean): suspend () -> Unit {
            val token = shown.renderToken
            val press = HandlebarEvent.ButtonPressed(key)
            return {
                if (fromPhone) input.injectMirrorPress(key, token, press.pressedAt) else input.deliver(press)
                test.runCurrent()
            }
        }

        fun pass(millis: Long) {
            test.testScheduler.advanceTimeBy(millis)
            test.runCurrent()
        }
    }

    /** Ana is on the line, Luis calls, and the cluster shows Luis ringing. */
    private suspend fun TestScope.luisCallsWhileTalkingToAna(): Rig {
        val rig = Rig(this).apply { start() }
        rig.talking(ANA)
        rig.pass(5_000)
        rig.rings(LUIS)
        rig.pass(1_500)
        assertEquals(LUIS, rig.cluster.reads)
        return rig
    }

    private fun fromBoth(scenario: suspend TestScope.(fromPhone: Boolean) -> Unit) {
        for (fromPhone in listOf(false, true)) runTest { scenario(fromPhone) }
    }

    @Test
    fun `a waiting call is answered or rejected without touching the one before`() = fromBoth { fromPhone ->
        for ((key, expected) in listOf(FunctionId.BACK to "reject $LUIS", FunctionId.SELECT to "answer $LUIS")) {
            val rig = luisCallsWhileTalkingToAna()
            rig.press(key, fromPhone)()
            assertEquals(listOf(expected), rig.done)
        }
    }

    @Test
    fun `a waiting call can be answered or rejected before the cluster accepts it`() = fromBoth { fromPhone ->
        for ((key, expected) in listOf(FunctionId.BACK to "reject $LUIS", FunctionId.SELECT to "answer $LUIS")) {
            val rig = Rig(this).apply { start() }
            rig.talking(ANA)
            rig.pass(5_000)
            rig.cluster.goSilent()
            rig.rings(LUIS)
            rig.pass(0)
            rig.press(key, fromPhone)()
            assertEquals(listOf(expected), rig.done)
        }
    }

    @Test
    fun `rejecting a call that has just gone does not hang up the other`() = fromBoth { fromPhone ->
        val rig = luisCallsWhileTalkingToAna()
        rig.cluster.goSilent()
        val press = rig.press(FunctionId.BACK, fromPhone)

        rig.ends(LUIS)
        press()

        assertEquals("fromPhone=$fromPhone", emptyList<String>(), rig.done)
    }

    @Test
    fun `a press delivered late does not reach the other call either`() = fromBoth { fromPhone ->
        for (clusterAnswers in listOf(false, true)) {
            val rig = luisCallsWhileTalkingToAna()
            if (!clusterAnswers) rig.cluster.goSilent()
            val press = rig.press(FunctionId.BACK, fromPhone)

            rig.ends(LUIS)
            rig.pass(300)
            press()

            assertEquals("fromPhone=$fromPhone, clusterAnswers=$clusterAnswers", emptyList<String>(), rig.done)
        }
    }

    /** Made after the call was gone, but over a cluster that still shows it. */
    @Test
    fun `a handlebar press over a call the cluster still shows does not hang up the other`() = runTest {
        val rig = luisCallsWhileTalkingToAna()
        rig.cluster.goSilent()
        rig.ends(LUIS)
        rig.pass(300)
        assertEquals(LUIS, rig.cluster.reads)

        val overLuis = rig.press(FunctionId.BACK, fromPhone = false)
        overLuis()
        assertEquals(emptyList<String>(), rig.done)

        rig.cluster.answer()
        rig.pass(0)
        assertEquals(ANA, rig.cluster.reads)
        overLuis()
        assertEquals("nor once the cluster catches up", emptyList<String>(), rig.done)
        rig.press(FunctionId.BACK, fromPhone = false)()

        assertEquals(listOf("hang up $ANA"), rig.done)
    }

    /** The phone does show the other one by then, and says Hang up. */
    @Test
    fun `the phone hangs up the call it shows without waiting for the cluster`() = runTest {
        val rig = luisCallsWhileTalkingToAna()
        rig.cluster.goSilent()
        rig.ends(LUIS)
        rig.pass(300)

        rig.press(FunctionId.BACK, fromPhone = true)()

        assertEquals(listOf("hang up $ANA"), rig.done)
    }

    @Test
    fun `hanging up a call that has just ended does not reject the one coming in`() = fromBoth { fromPhone ->
        for (key in listOf(FunctionId.BACK, FunctionId.SELECT)) for (late in listOf(0L, 300L)) {
            val rig = Rig(this).apply { start() }
            rig.talking(ANA)
            rig.pass(5_000)
            rig.cluster.goSilent()
            val press = rig.press(key, fromPhone)

            rig.rings(LUIS)
            rig.ends(ANA)
            if (late > 0) rig.pass(late)
            press()
            assertEquals("$key, late=$late, fromPhone=$fromPhone", emptyList<String>(), rig.done)

            rig.cluster.answer()
            rig.pass(0)
            rig.press(FunctionId.BACK, fromPhone)()
            assertEquals(listOf("reject $LUIS"), rig.done)
        }
    }

    /** It is still on, only under the one coming in, so the press does what the rider asked. */
    @Test
    fun `hanging up as another call comes in hangs up the one that was shown`() = runTest {
        val rig = Rig(this).apply { start() }
        rig.talking(ANA)
        rig.pass(5_000)
        val press = rig.press(FunctionId.BACK, fromPhone = false)

        rig.rings(LUIS)
        rig.pass(300)
        press()

        assertEquals(listOf("hang up $ANA"), rig.done)
    }

    /** Answered on the headset: the rider pressed Reject, and that is no longer what BACK does. */
    @Test
    fun `rejecting a call that has just been answered does not hang it up`() = fromBoth { fromPhone ->
        val rig = Rig(this).apply { start() }
        rig.rings(LUIS)
        rig.pass(1_500)
        val press = rig.press(FunctionId.BACK, fromPhone)

        rig.talking(LUIS)
        press()
        assertEquals(emptyList<String>(), rig.done)
        rig.press(FunctionId.BACK, fromPhone)()

        assertEquals(listOf("hang up $LUIS"), rig.done)
    }

    /** Some diallers keep one notification for whatever call is in front. */
    @Test
    fun `a call that takes over the notification of another is another call`() = fromBoth { fromPhone ->
        for (goneFirst in listOf(false, true)) {
            val rig = Rig(this).apply { start() }
            rig.rings(LUIS, key = "same")
            rig.pass(1_500)
            rig.cluster.goSilent()
            val press = rig.press(FunctionId.BACK, fromPhone)

            if (goneFirst) rig.ends("same")
            rig.rings(ANA, key = "same")
            press()
            assertEquals(emptyList<String>(), rig.done)
            rig.press(FunctionId.BACK, fromPhone = false)()
            assertEquals("the cluster still shows $LUIS", emptyList<String>(), rig.done)
        }
    }

    private companion object {
        const val ANA = "Ana"
        const val LUIS = "Luis"
    }
}
