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
import com.opensab.domain.call.callBusWithShade
import com.opensab.domain.call.CallNotificationDriver
import com.opensab.domain.call.DefaultCallManager
import com.opensab.domain.call.PendingIntentCallCommands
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
import kotlin.time.Duration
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

        /** And what it said of that call. */
        var status: String? = null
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
            status = frame.contentTextLine2
            return recording.updateBaseScreen(frame)
        }
    }

    private class Rig(private val test: TestScope) {
        private val bus = callBusWithShade()
        private val phone = CallNotificationDriver(bus)
        private val manager = DefaultCallManager(bus, NoAudioFocus) { test.testScheduler.currentTime }
        val cluster = Cluster()
        private val input = FakeInputDispatcher()
        private val mirror = ProjectionMirror()
        private val backgrounded = BackgroundedCalls()
        val done = mutableListOf<String>()
        private val engine = BaseStateManager(
            screenProjector = cluster,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = { StubPageProvider("Home", LiveScreenPresets.idle(0)) },
            capabilities = VehicleCapabilitiesHolder(),
            activeIndicators = ActiveIndicatorsPublisher(cluster),
            projectionMirror = mirror,
            interruptSource = CallInterruptSource(manager.activeCall, MutableStateFlow(InboundCallMode.ALERT), backgrounded) {
                CallPageProvider(manager.activeCall, englishClusterText, manager, null, backgrounded)
            },
            pageVoice = null,
            cuePlayer = NoCuePlayer,
            hangUpGuard = Duration.ZERO
        )

        val shown: MirrorState.Projecting get() = mirror.state.value as MirrorState.Projecting

        suspend fun start() {
            manager.start(test.backgroundScope)
            engine.start(input, test.backgroundScope)
            test.runCurrent()
            hasTheScreen()
        }

        suspend fun hasTheScreen() {
            input.enterMode(DashboardMode.SAB_MODE)
            test.runCurrent()
        }

        suspend fun losesTheScreen() {
            input.enterMode(DashboardMode.HU_MODE)
            test.runCurrent()
        }

        fun rings(name: String, key: String = name) = post(name, key, callType = 1)
        fun talking(name: String, key: String = name) = post(name, key, callType = 2)
        fun ends(key: String) = phone.remove(key)

        /** Through one notification for every call, that says no more of [who] than [label] and nothing if it is empty. */
        fun ringsInOne(who: String, label: String) = post(who, key = "one", callType = 1, label = label)
        fun talkingInOne(who: String, label: String) = post(who, key = "one", callType = 2, label = label)

        /** The same, from a dialler that answers and rejects whoever is ringing with the same handles. */
        fun ringsAlike(who: String, label: String) = phone.post(
            callerName = label,
            key = "one",
            commands = PendingIntentCallCommands("answer", "reject", null) { done.add("$it $who") }
        )

        private fun post(name: String, key: String, callType: Int, label: String = name) = phone.post(
            callerName = label,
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
                    Case("on Ana, Luis $why", FunctionId.BACK, null, "reject $LUIS") { anaIsOnTheLine(); andLuisIsNotShown(how) },
                    Case("on Ana, Luis $why", FunctionId.SELECT, "hang up $ANA", "answer $LUIS") { anaIsOnTheLine(); andLuisIsNotShown(how) },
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
            Case("Ana ends after it, on the line", FunctionId.SELECT, null, null, luisTakesOver) { anaIsOnTheLine() },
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
    fun `4 a press over a ringing call answered meanwhile does what that frame offered`() {
        val answeredElsewhere: suspend Rig.() -> Unit = { talking(ANA) }
        check(
            Case("answered after it", FunctionId.BACK, "hang up $ANA", "hang up $ANA", answeredElsewhere) { anaIsRinging() },
            Case("answered after it, unanswered", FunctionId.BACK, "hang up $ANA", "hang up $ANA", answeredElsewhere) { anaIsRinging(); cluster.goSilent() },
            Case("answered before it, unanswered", FunctionId.BACK, "hang up $ANA", null) { anaIsRinging(); cluster.goSilent(); talking(ANA); pass(100) },
            Case("answered before it, refused", FunctionId.BACK, "hang up $ANA", null) { anaIsRinging(); cluster.refuse(); talking(ANA); pass(100) },
            Case("answered before it", FunctionId.BACK, null, null) { anaIsRinging(); talking(ANA); pass(100) },
            Case("answered before it", FunctionId.SELECT, "hang up $ANA", "hang up $ANA") { anaIsRinging(); talking(ANA); pass(100) },
            Case("answered after it", FunctionId.SELECT, null, null, answeredElsewhere) { anaIsRinging() },
            Case("answered before it, unanswered", FunctionId.SELECT, null, "hang up $ANA") { anaIsRinging(); cluster.goSilent(); talking(ANA); pass(100) }
        )
    }

    /** On the phone the drawing has been replaced by the time the tap is delivered. */
    @Test
    fun `5 a press made before another call comes in is for the one that was there`() {
        val luisRings: suspend Rig.() -> Unit = { rings(LUIS) }
        check(
            Case("on Ana", FunctionId.BACK, null, null, luisRings) { anaIsOnTheLine() },
            Case("on Ana", FunctionId.SELECT, "hang up $ANA", "hang up $ANA", luisRings) { anaIsOnTheLine() },
            Case("on Ana, unanswered", FunctionId.BACK, null, null, luisRings) { anaIsOnTheLine(); cluster.goSilent() },
            Case("on Ana, unanswered", FunctionId.SELECT, "hang up $ANA", "hang up $ANA", luisRings) { anaIsOnTheLine(); cluster.goSilent() },
            Case("Ana ringing", FunctionId.BACK, "reject $ANA", "reject $ANA", luisRings) { anaIsRinging() },
            Case("Ana ringing", FunctionId.SELECT, "answer $ANA", "answer $ANA", luisRings) { anaIsRinging() },
            Case("two come in", FunctionId.BACK, null, null, { rings(LUIS); pass(50); rings(MARTA); pass(50) }) { anaIsOnTheLine() },
            Case("two come in", FunctionId.SELECT, "hang up $ANA", "hang up $ANA", { rings(LUIS); pass(50); rings(MARTA); pass(50) }) { anaIsOnTheLine() },
            Case("Ana ends too", FunctionId.BACK, null, null, { rings(LUIS); pass(50); ends(ANA); pass(50) }) { anaIsOnTheLine() },
            Case("nobody was there", FunctionId.BACK, null, null, { rings(LUIS); pass(50) }) {}
        )
    }

    /** The cluster takes Luis, and then his name [times] over, faster than the press is dealt with. */
    private fun Rig.theClusterCatchesUpWithLuis(times: Int) {
        cluster.answer()
        pass(30)
        for (change in 1..times) {
            val label = if (change == times) LUIS else "$LUIS $change"
            rings(label, key = LUIS)
            pass(30)
            assertEquals(label, cluster.reads)
        }
    }

    /** What the cluster showed is forgotten by then, which is not the same as having shown no call. */
    @Test
    fun `a press older than what is remembered of the cluster is for nobody`() {
        val onAnaWithLuisUnseen: suspend Rig.() -> Unit = { anaIsOnTheLine(); andLuisIsNotShown { goSilent() } }
        check(
            Case("remembered", FunctionId.BACK, null, "reject $LUIS", { theClusterCatchesUpWithLuis(6) }, onAnaWithLuisUnseen),
            Case("remembered", FunctionId.SELECT, "hang up $ANA", "answer $LUIS", { theClusterCatchesUpWithLuis(6) }, onAnaWithLuisUnseen),
            Case("forgotten", FunctionId.BACK, null, "reject $LUIS", { theClusterCatchesUpWithLuis(7) }, onAnaWithLuisUnseen),
            Case("forgotten", FunctionId.SELECT, null, "answer $LUIS", { theClusterCatchesUpWithLuis(7) }, onAnaWithLuisUnseen)
        )
    }

    @Test
    fun `the one ringing answers to the first press after the screen was lost, whatever was forgotten before`() {
        val backWithLuisUnseen: suspend Rig.() -> Unit = {
            anaIsOnTheLine()
            andLuisIsNotShown { goSilent() }
            theClusterCatchesUpWithLuis(9)
            losesTheScreen()
            cluster.goSilent()
            hasTheScreen()
        }
        check(
            Case("back", FunctionId.BACK, "reject $LUIS", "reject $LUIS", before = backWithLuisUnseen),
            Case("back", FunctionId.SELECT, "answer $LUIS", "answer $LUIS", before = backWithLuisUnseen)
        )
    }

    /** Refused once and never drawn again, Luis could only be answered from the phone. */
    @Test
    fun `a press over the call before paints a refused one again`() = runTest {
        val rig = Rig(this).apply { start() }
        rig.anaIsOnTheLine()
        rig.andLuisIsNotShown { refuse() }
        rig.cluster.answer()

        rig.press(FunctionId.BACK, fromPhone = false)()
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
        rig.press(FunctionId.SELECT, fromPhone = false)()

        assertEquals(listOf("hang up $ANA"), rig.done)
    }

    /** The phone does show the other one by then, and says Hang up. */
    @Test
    fun `the phone hangs up the call it shows without waiting for the cluster`() = runTest {
        val rig = luisCallsWhileTalkingToAna()
        rig.cluster.goSilent()
        rig.ends(LUIS)
        rig.pass(300)

        rig.press(FunctionId.SELECT, fromPhone = true)()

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

    /** Luis covers Ana in the only notification there is. Hidden callers look alike; so does one who calls twice. */
    private fun Rig.luisCoversAna(hidden: Boolean) {
        talkingInOne(ANA, if (hidden) "" else ANA)
        pass(5_000)
        ringsInOne(LUIS, if (hidden) "" else LUIS)
        pass(1_500)
        assertEquals("Ringing", cluster.status)
    }

    @Test
    fun `one notification, a press over a call that is over does nothing to the one that is back`() {
        for (hidden in listOf(true, false)) {
            val ana = if (hidden) "" else ANA
            check(
                Case("Luis ends after it", FunctionId.BACK, null, null, { talkingInOne(ANA, ana) }) { luisCoversAna(hidden) },
                Case("Luis ends after it", FunctionId.SELECT, null, null, { talkingInOne(ANA, ana) }) { luisCoversAna(hidden) },
                Case("Luis ends before it, refused", FunctionId.SELECT, null, "hang up $ANA") {
                    luisCoversAna(hidden)
                    cluster.refuse()
                    talkingInOne(ANA, ana)
                    pass(300)
                },
                Case("Ana is back and shown", FunctionId.SELECT, "hang up $ANA", "hang up $ANA") {
                    luisCoversAna(hidden)
                    talkingInOne(ANA, ana)
                    pass(300)
                }
            )
        }
    }

    @Test
    fun `one notification, a press over the first call of Luis does nothing to the second`() {
        val again = "Luis again"
        for (hidden in listOf(true, false)) for (key in listOf(FunctionId.BACK, FunctionId.SELECT)) {
            val ana = if (hidden) "" else ANA
            val luis = if (hidden) "" else LUIS
            val verb = if (key == FunctionId.BACK) "reject" else "answer"
            val callsAgain: suspend Rig.() -> Unit = { talkingInOne(ANA, ana); pass(5_000); ringsInOne(again, luis) }
            check(
                Case("calls again after it", key, null, null, callsAgain) { luisCoversAna(hidden) },
                Case("calls again before it, refused", key, null, "$verb $again") {
                    luisCoversAna(hidden)
                    cluster.refuse()
                    callsAgain()
                    pass(300)
                },
                Case("calls again and is shown", key, "$verb $again", "$verb $again") { luisCoversAna(hidden); callsAgain(); pass(300) }
            )
        }
    }

    @Test
    fun `one notification and the same handles, a press over Luis does nothing to another caller nor to Luis again`() {
        val again = "Luis again"
        val luisIsShown: suspend Rig.() -> Unit = {
            talkingInOne(ANA, "")
            pass(1_500)
            ringsAlike(LUIS, LUIS)
            pass(1_500)
            assertEquals(LUIS, cluster.reads)
        }
        val martaThenLuis: suspend Rig.() -> Unit = { ringsAlike(MARTA, MARTA); pass(5_000); ringsAlike(again, LUIS) }
        for (key in listOf(FunctionId.BACK, FunctionId.SELECT)) {
            val verb = if (key == FunctionId.BACK) "reject" else "answer"
            check(
                Case("Marta after it", key, null, null, { ringsAlike(MARTA, MARTA) }) { luisIsShown() },
                Case("Marta and Luis after it", key, null, null, martaThenLuis) { luisIsShown() },
                Case("Marta and Luis before it, refused", key, null, "$verb $again") {
                    luisIsShown()
                    cluster.refuse()
                    martaThenLuis()
                    pass(1_500)
                },
                Case("Marta and Luis before it, shown", key, "$verb $again", "$verb $again") { luisIsShown(); martaThenLuis(); pass(1_500) },
                Case("the same Luis", key, "$verb $LUIS", "$verb $LUIS", { ringsAlike(LUIS, LUIS) }) { luisIsShown() }
            )
        }
    }

    /** Ana may still be on, but nothing in that notification hangs her up any more. */
    @Test
    fun `one notification, a press over the call that was covered does nothing to the one covering it`() {
        for (hidden in listOf(true, false)) {
            val anaIsOn: suspend Rig.() -> Unit = { talkingInOne(ANA, if (hidden) "" else ANA); pass(5_000) }
            val luisRings: suspend Rig.() -> Unit = { ringsInOne(LUIS, if (hidden) "" else LUIS) }
            check(
                Case("covered after it", FunctionId.BACK, null, null, luisRings) { anaIsOn() },
                Case("covered before it, refused", FunctionId.BACK, null, "reject $LUIS") { anaIsOn(); cluster.refuse(); luisRings(); pass(300) },
                Case("covered before it, unanswered", FunctionId.BACK, null, "reject $LUIS") { anaIsOn(); cluster.goSilent(); luisRings(); pass(300) }
            )
        }
    }

    @Test
    fun `one notification, a press over the call that was covered paints the one covering it`() = runTest {
        val rig = Rig(this).apply { start() }
        rig.talkingInOne(ANA, "")
        rig.pass(5_000)
        rig.cluster.refuse()
        rig.ringsInOne(LUIS, "")
        rig.pass(300)
        rig.cluster.answer()

        rig.press(FunctionId.BACK, fromPhone = false)()
        assertEquals(emptyList<String>(), rig.done)
        assertEquals("Ringing", rig.cluster.status)
        rig.press(FunctionId.BACK, fromPhone = false)()

        assertEquals(listOf("reject $LUIS"), rig.done)
    }

    /** Answered, or Ana back: nothing says which, so only a press over what is shown then counts. */
    @Test
    fun `one notification, a call that covered another and is up needs a press of its own`() {
        val up: suspend Rig.() -> Unit = { talkingInOne(LUIS, "") }
        check(
            Case("up after it", FunctionId.BACK, null, null, up) { luisCoversAna(hidden = true) },
            Case("up and shown", FunctionId.SELECT, "hang up $LUIS", "hang up $LUIS") { luisCoversAna(hidden = true); up(); pass(300) }
        )
    }

    private companion object {
        const val ANA = "Ana"
        const val LUIS = "Luis"
        const val MARTA = "Marta"
    }
}
