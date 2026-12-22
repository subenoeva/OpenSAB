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
import com.opensab.sab.session.projection.ProjectionRejectedException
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
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Two calls at once, through the real call manager and the real engine. A key acts on the call the
 * rider had in front of them when they pressed it, or it does nothing: from the handlebar that is the
 * last call the cluster accepted, and on the phone the one drawn under the finger.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CallCommandIdentityTest {

    /** Accepts every frame, unless it is told to refuse them or not to answer for a while. */
    private class Cluster(
        private val recording: RecordingScreenProjector = RecordingScreenProjector()
    ) : ScreenProjector by recording {
        private var silence: CompletableDeferred<Unit>? = null
        private var refusing = false

        /** Who the last accepted frame was about. */
        var reads: String? = null
            private set

        fun goSilent() {
            silence = CompletableDeferred()
        }

        fun refuse() {
            refusing = true
        }

        fun answer() {
            refusing = false
            silence?.complete(Unit)
            silence = null
        }

        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
            silence?.await()
            if (refusing) return Result.failure(ProjectionRejectedException(0x0C))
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

    /** What each surface has to do, at once and 300 ms late, for a press made between [before] and [meanwhile]. */
    private class Case(
        val name: String,
        val key: FunctionId,
        val bar: String?,
        val phone: String?,
        val meanwhile: suspend Rig.() -> Unit = {},
        val before: suspend Rig.() -> Unit
    )

    private fun check(vararg cases: Case) {
        val wrong = mutableListOf<String>()
        for (case in cases) for (fromPhone in listOf(false, true)) for (late in listOf(0L, 300L)) runTest {
            val rig = Rig(this).apply { start() }
            case.before(rig)
            val press = rig.press(case.key, fromPhone)
            case.meanwhile(rig)
            if (late > 0) rig.pass(late)
            press()
            val expected = listOfNotNull(if (fromPhone) case.phone else case.bar)
            if (rig.done != expected) {
                wrong += "${case.name}, ${case.key}, ${if (fromPhone) "phone" else "handlebar"}, $late ms: ${rig.done} and not $expected"
            }
        }
        assertEquals(emptyList<String>(), wrong)
    }

    private fun Rig.anaIsOnTheLine() {
        talking(ANA)
        pass(5_000)
        assertEquals(ANA, cluster.reads)
    }

    private fun Rig.anaIsRinging() {
        rings(ANA)
        pass(1_500)
        assertEquals(ANA, cluster.reads)
    }

    /** Whatever is drawn from now on does not reach the cluster, for the reason [how] gives. */
    private fun Rig.andLuisIsNotShown(how: Cluster.() -> Unit) {
        cluster.how()
        rings(LUIS)
        pass(100)
        assertEquals(ANA, cluster.reads)
        assertEquals(LUIS, shown.page.lines.first())
    }

    @Test
    fun `1 the handlebar acts on the call the cluster shows and does what that frame offers`() {
        val notShown = listOf<Pair<String, Cluster.() -> Unit>>("unanswered" to { goSilent() }, "refused" to { refuse() })
        check(
            *notShown.flatMap { (why, how) ->
                listOf(
                    Case("on Ana, Luis $why", FunctionId.BACK, "hang up $ANA", "reject $LUIS") { anaIsOnTheLine(); andLuisIsNotShown(how) },
                    Case("on Ana, Luis $why", FunctionId.SELECT, null, "answer $LUIS") { anaIsOnTheLine(); andLuisIsNotShown(how) },
                    Case("Ana ringing, Luis $why", FunctionId.BACK, "reject $ANA", "reject $LUIS") { anaIsRinging(); andLuisIsNotShown(how) },
                    Case("Ana ringing, Luis $why", FunctionId.SELECT, "answer $ANA", "answer $LUIS") { anaIsRinging(); andLuisIsNotShown(how) }
                )
            }.toTypedArray(),
            Case("on Ana, Luis shown", FunctionId.BACK, "reject $LUIS", "reject $LUIS") { anaIsOnTheLine(); rings(LUIS); pass(100) },
            Case("on Ana, Luis shown", FunctionId.SELECT, "answer $LUIS", "answer $LUIS") { anaIsOnTheLine(); rings(LUIS); pass(100) }
        )
    }

    @Test
    fun `2 a press over a call that is over does nothing to another`() {
        val luisTakesOver: suspend Rig.() -> Unit = { rings(LUIS); ends(ANA) }
        check(
            Case("Ana ends after it", FunctionId.BACK, null, null, luisTakesOver) { anaIsOnTheLine() },
            Case("Ana ends after it", FunctionId.SELECT, null, null, luisTakesOver) { anaIsRinging() },
            Case("Ana ends after it, unanswered", FunctionId.BACK, null, null, luisTakesOver) { anaIsRinging(); cluster.goSilent() },
            Case("Ana ends before it", FunctionId.BACK, null, "reject $LUIS") { anaIsOnTheLine(); andLuisIsNotShown { goSilent() }; ends(ANA); pass(100) },
            Case("Ana ends before it", FunctionId.SELECT, null, "answer $LUIS") { anaIsRinging(); andLuisIsNotShown { refuse() }; ends(ANA); pass(100) }
        )
    }

    @Test
    fun `3 with no call on the cluster the one ringing answers to the first press`() {
        val ringingUnseen: suspend Rig.() -> Unit = { rings(ANA); pass(0); assertNotEquals(ANA, cluster.reads); assertNotEquals(LUIS, cluster.reads) }
        check(
            Case("first call", FunctionId.BACK, "reject $ANA", "reject $ANA") { cluster.goSilent(); ringingUnseen() },
            Case("first call", FunctionId.SELECT, "answer $ANA", "answer $ANA") { cluster.goSilent(); ringingUnseen() },
            Case("first call, refused", FunctionId.SELECT, "answer $ANA", "answer $ANA") { cluster.refuse(); ringingUnseen() },
            Case("after another", FunctionId.BACK, "reject $ANA", "reject $ANA") {
                rings(LUIS)
                pass(1_500)
                ends(LUIS)
                pass(100)
                cluster.goSilent()
                ringingUnseen()
            }
        )
    }

    @Test
    fun `4 BACK ends a call that goes from ringing to active, whichever of the two is shown`() {
        val answeredElsewhere: suspend Rig.() -> Unit = { talking(ANA) }
        check(
            Case("answered after it", FunctionId.BACK, "hang up $ANA", "hang up $ANA", answeredElsewhere) { anaIsRinging() },
            Case("answered after it, unanswered", FunctionId.BACK, "hang up $ANA", "hang up $ANA", answeredElsewhere) { anaIsRinging(); cluster.goSilent() },
            Case("answered before it, unanswered", FunctionId.BACK, "hang up $ANA", "hang up $ANA") { anaIsRinging(); cluster.goSilent(); talking(ANA); pass(100) },
            Case("answered before it, refused", FunctionId.BACK, "hang up $ANA", "hang up $ANA") { anaIsRinging(); cluster.refuse(); talking(ANA); pass(100) },
            Case("answered before it", FunctionId.BACK, "hang up $ANA", "hang up $ANA") { anaIsRinging(); talking(ANA); pass(100) },
            Case("answered after it", FunctionId.SELECT, null, null, answeredElsewhere) { anaIsRinging() },
            Case("answered before it, unanswered", FunctionId.SELECT, null, null) { anaIsRinging(); cluster.goSilent(); talking(ANA); pass(100) }
        )
    }

    /** On the phone the drawing has been replaced by the time the tap is delivered. */
    @Test
    fun `5 a press made before another call comes in is for the one that was there`() {
        val luisRings: suspend Rig.() -> Unit = { rings(LUIS) }
        check(
            Case("on Ana", FunctionId.BACK, "hang up $ANA", "hang up $ANA", luisRings) { anaIsOnTheLine() },
            Case("on Ana", FunctionId.SELECT, null, null, luisRings) { anaIsOnTheLine() },
            Case("on Ana, unanswered", FunctionId.BACK, "hang up $ANA", "hang up $ANA", luisRings) { anaIsOnTheLine(); cluster.goSilent() },
            Case("Ana ringing", FunctionId.BACK, "reject $ANA", "reject $ANA", luisRings) { anaIsRinging() },
            Case("Ana ringing", FunctionId.SELECT, "answer $ANA", "answer $ANA", luisRings) { anaIsRinging() },
            Case("two come in", FunctionId.BACK, "hang up $ANA", "hang up $ANA", { rings(LUIS); pass(50); rings(MARTA); pass(50) }) { anaIsOnTheLine() },
            Case("Ana ends too", FunctionId.BACK, null, null, { rings(LUIS); pass(50); ends(ANA); pass(50) }) { anaIsOnTheLine() },
            Case("nobody was there", FunctionId.BACK, null, null, { rings(LUIS); pass(50) }) {}
        )
    }

    /** Refused once and never drawn again, Luis could only be answered from the phone. */
    @Test
    fun `a press over the call before paints a refused one again`() = runTest {
        val rig = Rig(this).apply { start() }
        rig.anaIsOnTheLine()
        rig.andLuisIsNotShown { refuse() }
        rig.cluster.answer()

        rig.press(FunctionId.SELECT, fromPhone = false)()
        assertEquals(emptyList<String>(), rig.done)
        assertEquals(LUIS, rig.cluster.reads)
        rig.press(FunctionId.SELECT, fromPhone = false)()

        assertEquals(listOf("answer $LUIS"), rig.done)
    }

    private fun fromBoth(scenario: suspend TestScope.(fromPhone: Boolean) -> Unit) {
        for (fromPhone in listOf(false, true)) runTest { scenario(fromPhone) }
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
        const val MARTA = "Marta"
    }
}
