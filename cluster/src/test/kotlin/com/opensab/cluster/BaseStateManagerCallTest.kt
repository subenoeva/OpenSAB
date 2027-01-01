package com.opensab.cluster

import com.opensab.cluster.call.BackgroundedCalls
import com.opensab.cluster.call.CallPageProvider
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.rootmenu.RootMenuItem
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.TelecomAdapter
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.ProjectionRejectedException
import com.opensab.sab.session.projection.ProjectionSupersededException
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A live call on the real engine, with its page, its claim and the root menu underneath.
 *
 * `runTest` and not an unconfined dispatcher: what these sequences are about is what the engine gets to first.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseStateManagerCallTest {

    private enum class Answer { ACCEPT, REJECT, HOLD }

    /** Answers each page as it is told. A held one waits for [release], or is given up when another takes its place. */
    private class Cluster(private val recording: RecordingScreenProjector = RecordingScreenProjector()) :
        ScreenProjector by recording {
        var answer = Answer.ACCEPT

        /** False for a Receipt that was already on its way when the next page came. */
        var givesUpSuperseded = true
        val written = mutableListOf<ProjectionFrame>()
        private var held: CompletableDeferred<Result<Unit>>? = null

        override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> {
            written += frame
            val verdict = when (answer) {
                Answer.ACCEPT -> Result.success(Unit)
                Answer.REJECT -> Result.failure(ProjectionRejectedException(0x0C))
                Answer.HOLD -> CompletableDeferred<Result<Unit>>().also { held = it }.await()
            }
            return verdict.fold({ recording.updateBaseScreen(frame) }, { Result.failure(it) })
        }

        override fun supersedeBaseScreen() {
            if (givesUpSuperseded) held?.complete(Result.failure(ProjectionSupersededException("another page")))
        }

        fun release(accepted: Boolean = true) {
            held?.complete(if (accepted) Result.success(Unit) else Result.failure(ProjectionRejectedException(0x0C)))
        }
    }

    /**
     * The engine dates what the cluster takes by itself, somewhere between these two. [to] is read once nothing is
     * left to run: a Receipt let go is only dealt with, and dated, when the writer resumes.
     */
    private class Moment(private val from: Long, private val to: Long) {
        fun tooSoon() = from + 1_499_000_000L
        fun inTime() = to + 1_500_000_000L
        fun after(millis: Long) = to + millis * 1_000_000L
    }

    private class Rig(
        private val test: TestScope,
        capability: ByteArray = byteArrayOf(0x07),
        claims: Flow<PageProvider?>? = null
    ) {
        val call = MutableStateFlow<CallInfo?>(null)
        val backgrounded = BackgroundedCalls()

        /** What was asked of the phone. It never does it: [call] only moves when the test says. */
        val orders = mutableListOf<String>()
        private val phone = object : TelecomAdapter {
            override val currentCall = call
            override fun acceptCall(shown: CallInfo) { orders += "answer ${shown.id}" }
            override fun rejectCall(shown: CallInfo) { orders += "reject ${shown.id}" }
            override fun endCall(shown: CallInfo) { orders += "end ${shown.id}" }
        }
        val page = CallPageProvider(call, englishClusterText, phone, volumeSource = null, backgrounded = backgrounded)
        val cluster = Cluster()
        val input = FakeInputDispatcher()
        private val mirror = ProjectionMirror()
        val engine = BaseStateManager(
            screenProjector = cluster,
            requestIdGenerator = RequestIdGenerator(),
            rootPageFactory = ::rootMenu,
            capabilities = VehicleCapabilitiesHolder().apply { adopt(vehicle(capability)) },
            activeIndicators = ActiveIndicatorsPublisher(cluster),
            projectionMirror = mirror,
            interruptSource = claims?.let { given -> object : InterruptSource { override val interrupting = given } }
                ?: CallInterruptSource(call, MutableStateFlow(InboundCallMode.ALERT), backgrounded) { page },
            pageVoice = null,
            cuePlayer = NoCuePlayer
        )

        /** Phone is the one selected, and it opens [page]. */
        private fun rootMenu() = RootMenuPageProvider(
            entries = MutableStateFlow(listOf(RootMenuEntry.CALL, RootMenuEntry.MUSIC)),
            musicState = null,
            navInstruction = null,
            activeCall = call,
            currentWeather = null,
            currentMessage = null,
            navigationStop = null,
            pageFactory = { item ->
                if (item == RootMenuItem.CALL) page
                else StubPageProvider("Music", LiveScreenPresets.idle(0), { key ->
                    if (key == FunctionId.MENU) NavigationAction.Reset else NavigationAction.None
                })
            },
            copy = englishClusterText,
            musicLoadingPageFactory = null,
            messageMenuPageFactory = null
        )

        val top: String? get() = engine.stack.peek()?.name

        /** The first line of the last page written, which is who it is about if it is a call. */
        val lastWritten: String? get() = (cluster.written.last() as? ProjectionFrame.LiveScreen)?.contentTextLine1

        /** With [assumed], the cluster has not said that the screen is ours. */
        suspend fun start(assumed: Boolean = false) = apply {
            engine.start(input, test.backgroundScope)
            test.runCurrent()
            if (assumed) input.assumeSabMode() else input.enterMode(DashboardMode.SAB_MODE)
            test.runCurrent()
            assertEquals(ROOT, top)
        }

        /** Handed over and not dealt with yet. */
        suspend fun deliver(key: FunctionId, at: Long = System.nanoTime()) =
            input.deliver(HandlebarEvent.ButtonPressed(key, pressedAt = at))

        suspend fun press(key: FunctionId, at: Long = System.nanoTime()) {
            deliver(key, at)
            test.runCurrent()
        }

        suspend fun touch(key: FunctionId) {
            input.injectMirrorPress(key, (mirror.state.value as MirrorState.Projecting).renderToken)
            test.runCurrent()
        }

        /** How many pages were written while [what] was done. */
        suspend fun writtenBy(what: suspend () -> Unit): Int {
            val before = cluster.written.size
            what()
            test.runCurrent()
            return cluster.written.size - before
        }

        /** SELECT does nothing just short of [shownSince], and hangs up just past it. */
        suspend fun assertHangsUpOnceIn(shownSince: Moment, why: String = "") {
            press(FunctionId.SELECT, shownSince.tooSoon())
            assertEquals(why, emptyList<String>(), orders)
            press(FunctionId.SELECT, shownSince.inTime())
            assertEquals(why, listOf("end 1"), orders)
        }

        fun set(next: CallInfo?) {
            call.value = next
            test.runCurrent()
        }

        suspend fun dated(what: suspend () -> Unit): Moment {
            val from = System.nanoTime()
            what()
            test.runCurrent()
            return Moment(from, to = System.nanoTime())
        }
    }

    /** With `null` in place of a key, it is the page itself that leaves once its call is over. */
    @Test
    fun theNextCallIsShownAfterLeavingOneThatWasOver() {
        for (status in listOf(CallStatus.RINGING, CallStatus.ACTIVE)) {
            for (key in listOf(FunctionId.BACK, FunctionId.MENU, null)) runTest {
                val why = "$status, $key"
                val claims = MutableSharedFlow<PageProvider?>()
                val rig = Rig(this, claims = claims).start()
                rig.set(ANA.copy(status = status))
                claims.emit(rig.page)
                runCurrent()
                assertEquals(why, CALL, rig.top)

                if (key != null) rig.deliver(key)
                rig.set(null)
                assertEquals(why, ROOT, rig.top)
                rig.set(LUIS)
                claims.emit(rig.page)
                runCurrent()

                assertEquals(why, CALL, rig.top)
                assertEquals(why, "Luis", rig.lastWritten)
                rig.press(FunctionId.SELECT)
                assertEquals(why, listOf("answer 2"), rig.orders.filter { it.endsWith(" 2") })
                assertEquals(why, "answer 2", rig.orders.last())
            }
        }
    }

    /** Worked out before the press that sent it away, and handed over after. */
    @Test
    fun aLateClaimOfABackgroundedCallMountsNothing() = runTest {
        val claims = MutableSharedFlow<PageProvider?>()
        val rig = Rig(this, claims = claims).start()
        rig.set(ANA)
        rig.backgrounded.send(ANA)
        val written = rig.cluster.written.size

        claims.emit(rig.page)
        runCurrent()

        assertEquals(ROOT, rig.top)
        assertEquals(written, rig.cluster.written.size)
        assertTrue(rig.engine.isReadyForLab())
    }

    @Test
    fun aCallThatRingsGoesOnClaimingAfterTheMenuKey() = runTest {
        val rig = Rig(this).start()
        rig.set(ANA.copy(status = CallStatus.RINGING))

        rig.press(FunctionId.MENU)

        assertEquals(CALL, rig.top)
        assertEquals(emptyList<String>(), rig.orders)
    }

    @Test
    fun backToTheRootNotToThePageBelow() = runTest {
        val rig = Rig(this).start()
        rig.press(FunctionId.NEXT)
        rig.press(FunctionId.SELECT)
        assertEquals("Music", rig.top)
        rig.set(ANA)
        assertEquals(CALL, rig.top)

        rig.press(FunctionId.BACK)

        assertEquals(listOf(ROOT), rig.engine.stack.snapshot().map { it.name })
        assertEquals(emptyList<String>(), rig.orders)
    }

    @Test
    fun theNextCallIsShownEvenIfTheWithdrawalWasNeverSeen() = runTest {
        val rig = Rig(this).start()
        rig.set(ANA)

        rig.deliver(FunctionId.BACK)
        rig.set(LUIS)

        assertEquals(CALL, rig.top)
        assertEquals("Luis", rig.lastWritten)
        assertEquals(listOf(ANA.id), rig.backgrounded.ids.value)
        rig.press(FunctionId.SELECT)
        assertEquals(listOf("answer 2"), rig.orders)
    }

    @Test
    fun aCallSentAwayIsOpenedAgainFromPhone() = runTest {
        val rig = Rig(this).start()
        rig.set(ANA)
        rig.press(FunctionId.BACK)
        assertEquals(ROOT, rig.top)
        rig.press(FunctionId.SELECT)
        assertEquals(CALL, rig.top)

        rig.press(FunctionId.BACK)
        rig.set(ANA.copy(callerName = "Ana, Leo"))
        assertEquals("the same call, whatever it is called", ROOT, rig.top)

        rig.press(FunctionId.SELECT)
        assertEquals(CALL, rig.top)
        rig.set(null)
        assertEquals(ROOT, rig.top)
        assertEquals(emptyList<String>(), rig.orders)
    }

    /** Some switches send BACK on the way to the MENU of a key that is held. */
    @Test
    fun backAndThenMenuLeaveTheCallGoingOn() {
        for (second in listOf(FunctionId.MENU, FunctionId.BACK)) runTest {
            val rig = Rig(this).start()
            rig.set(ANA)

            rig.deliver(FunctionId.BACK)
            rig.deliver(second)
            runCurrent()

            assertEquals("$second", ROOT, rig.top)
            assertEquals("$second", emptyList<String>(), rig.orders)
            assertEquals("$second", listOf(ANA.id), rig.backgrounded.ids.value)
        }
    }

    @Test
    fun selectHangsUpOnlyAfterTheGuard() = runTest {
        val rig = Rig(this).start()

        rig.assertHangsUpOnceIn(rig.dated { rig.set(ANA) })
    }

    @Test
    fun theSecondOfTwoQuickPressesDoesNotHangUpTheCallJustAnswered() = runTest {
        val rig = Rig(this).start()
        rig.set(ANA.copy(status = CallStatus.RINGING))
        rig.press(FunctionId.SELECT)
        val up = rig.dated { rig.set(ANA) }

        rig.press(FunctionId.SELECT, up.tooSoon())

        assertEquals(listOf("answer 1"), rig.orders)
    }

    @Test
    fun theSecondOfTwoQuickPressesDoesNotHangUpTheCallJustOpened() = runTest {
        val rig = Rig(this).start()
        rig.set(ANA)
        rig.press(FunctionId.BACK)

        repeat(2) { rig.press(FunctionId.SELECT) }

        assertEquals(CALL, rig.top)
        assertEquals(emptyList<String>(), rig.orders)
    }

    @Test
    fun aNameThatChangesDoesNotStartTheWaitAgainAndAnotherCallDoes() = runTest {
        val rig = Rig(this).start()
        val ana = rig.dated { rig.set(ANA) }
        for (change in 1..10) rig.set(ANA.copy(callerName = "Ana $change"))
        rig.press(FunctionId.SELECT, ana.inTime())
        assertEquals(listOf("end 1"), rig.orders)

        val other = rig.dated { rig.set(ANA.copy(id = 2L)) }
        rig.press(FunctionId.SELECT, other.tooSoon())

        assertEquals(listOf("end 1"), rig.orders)
    }

    @Test
    fun theWaitStartsAgainOnceTheScreenIsBack() = runTest {
        val rig = Rig(this).start()
        rig.set(ANA)
        rig.input.enterMode(DashboardMode.HU_MODE)
        runCurrent()

        rig.assertHangsUpOnceIn(rig.dated { rig.input.enterMode(DashboardMode.SAB_MODE) })
    }

    /** It has to be held there already. */
    @Test
    fun aTouchHangsUpWithoutWaiting() = runTest {
        val rig = Rig(this).start()
        rig.set(ANA)

        rig.touch(FunctionId.SELECT)

        assertEquals(listOf("end 1"), rig.orders)
    }

    @Test
    fun aRefusedCallPageNeverHangsUp() = runTest {
        val rig = Rig(this).start()
        rig.cluster.answer = Answer.REJECT
        val claimed = rig.dated { rig.set(ANA) }
        for (millis in listOf(1_600L, 10_000L)) {
            assertEquals("$millis ms", 1, rig.writtenBy { rig.press(FunctionId.SELECT, claimed.after(millis)) })
        }
        rig.cluster.answer = Answer.HOLD
        assertEquals(1, rig.writtenBy { rig.press(FunctionId.SELECT, claimed.after(10_000)) })
        assertEquals("on its way", 0, rig.writtenBy { rig.press(FunctionId.SELECT, claimed.after(10_000)) })
        assertEquals(emptyList<String>(), rig.orders)

        rig.assertHangsUpOnceIn(rig.dated { rig.cluster.release() })
    }

    @Test
    fun aRefusedCallPageIsLeftAllTheSame() = runTest {
        val rig = Rig(this).start()
        rig.cluster.answer = Answer.REJECT
        rig.set(ANA)

        rig.press(FunctionId.BACK)

        assertEquals(ROOT, rig.top)
        assertEquals(emptyList<String>(), rig.orders)
    }

    @Test
    fun aCallStillShownAsRingingIsNotHungUp() = runTest {
        val rig = Rig(this).start()
        rig.set(ANA.copy(status = CallStatus.RINGING))
        rig.cluster.answer = Answer.REJECT
        val up = rig.dated { rig.set(ANA) }

        val written = rig.writtenBy { rig.press(FunctionId.SELECT, up.after(10_000)) }

        assertEquals(listOf("answer 1"), rig.orders)
        assertEquals(1, written)
    }

    /** The cluster goes on showing the Ana of before, because it never took the root in between. */
    @Test
    fun anAcceptanceFromAnEarlierMountNeverHangsUp() {
        for (rootIsRefused in listOf(true, false)) for (isTakenInTheEnd in listOf(true, false)) runTest {
            val why = "rootIsRefused=$rootIsRefused, isTakenInTheEnd=$isTakenInTheEnd"
            val rig = Rig(this).start()
            val old = rig.dated { rig.set(ANA) }
            rig.cluster.answer = if (rootIsRefused) Answer.REJECT else Answer.HOLD
            rig.press(FunctionId.BACK, old.after(2_000))
            assertEquals(why, ROOT, rig.top)
            rig.cluster.answer = Answer.HOLD
            rig.press(FunctionId.SELECT)
            assertEquals(why, CALL, rig.top)

            val written = rig.writtenBy {
                for (millis in listOf(1_600L, 2_000L, 10_000L)) rig.press(FunctionId.SELECT, old.after(millis))
            }
            assertEquals(why, 0, written)
            assertEquals(why, emptyList<String>(), rig.orders)

            val answered = rig.dated { rig.cluster.release(accepted = isTakenInTheEnd) }
            if (isTakenInTheEnd) {
                rig.assertHangsUpOnceIn(answered, why)
            } else {
                assertEquals(why, 1, rig.writtenBy { rig.press(FunctionId.SELECT, answered.after(10_000)) })
                assertEquals(why, emptyList<String>(), rig.orders)
            }
        }
    }

    @Test
    fun anAssumedAcceptanceDoesNotOutliveTheHandover() = runTest {
        val rig = Rig(this).start(assumed = true)
        val old = rig.dated { rig.set(ANA) }
        rig.cluster.answer = Answer.HOLD
        assertEquals(1, rig.writtenBy { rig.input.enterMode(DashboardMode.SAB_MODE) })
        assertEquals("on its way", 0, rig.writtenBy { rig.press(FunctionId.SELECT, old.after(2_000)) })

        rig.cluster.release(accepted = false)
        runCurrent()
        assertEquals("refused", 1, rig.writtenBy { rig.press(FunctionId.SELECT, old.after(2_000)) })
        assertEquals(emptyList<String>(), rig.orders)

        rig.assertHangsUpOnceIn(rig.dated { rig.cluster.release() })
    }

    @Test
    fun aLateReceiptCountsForItsOwnMount() = runTest {
        val rig = Rig(this).start()
        rig.cluster.givesUpSuperseded = false
        rig.cluster.answer = Answer.HOLD
        rig.set(ANA)
        rig.press(FunctionId.BACK)
        rig.press(FunctionId.SELECT)
        assertEquals(CALL, rig.top)

        val old = rig.dated { assertEquals("the one of now", 1, rig.writtenBy { rig.cluster.release() }) }
        rig.press(FunctionId.SELECT, old.after(1_600))
        assertEquals(emptyList<String>(), rig.orders)

        rig.assertHangsUpOnceIn(rig.dated { rig.cluster.release() })
    }

    @Test
    fun tryingAgainAfterItCouldNotBeEndedNeedsNoNewWait() = runTest {
        val rig = Rig(this).start()
        val up = rig.dated { rig.set(ANA) }
        val first = up.inTime()
        rig.press(FunctionId.SELECT, first)
        rig.set(ANA.copy(endFailed = true))

        rig.press(FunctionId.SELECT, first + 1_000_000L)

        assertEquals(listOf("end 1", "end 1"), rig.orders)
    }

    @Test
    fun drawingTheSameCallAgainDoesNotStartTheWaitAgain() = runTest {
        val rig = Rig(this).start()
        val up = rig.dated { rig.set(ANA) }
        repeat(3) { assertEquals(1, rig.writtenBy { rig.engine.invalidate() }) }

        rig.press(FunctionId.SELECT, up.inTime())

        assertEquals(listOf("end 1"), rig.orders)
    }

    /** There is no menu in front of them to go back to, and the next SELECT would open one of its entries. */
    @Test
    fun withoutPagesTheHandlebarNeverSendsTheCallAway() {
        for (capability in listOf<Byte>(0x01, 0x02, 0x03)) runTest {
            val why = "$capability"
            val rig = Rig(this, byteArrayOf(capability)).start()
            rig.set(ANA)
            for (key in listOf(FunctionId.BACK, FunctionId.MENU)) {
                rig.press(key)
                assertEquals("$why, $key", CALL, rig.top)
                assertEquals("$why, $key", emptyList<Long>(), rig.backgrounded.ids.value)
            }
            assertEquals(why, emptyList<String>(), rig.orders)

            rig.touch(FunctionId.BACK)
            assertEquals("$why, the phone does have a menu", ROOT, rig.top)
            assertEquals(why, emptyList<String>(), rig.orders)

            rig.set(ANA.copy(id = 3L, status = CallStatus.RINGING))
            rig.press(FunctionId.BACK)
            assertEquals(why, listOf("reject 3"), rig.orders)
        }
    }

    @Test
    fun withoutPagesSelectIsForTheMountedPage() {
        for (capability in listOf<Byte>(0x01, 0x03)) runTest {
            val why = "$capability"
            val rig = Rig(this, byteArrayOf(capability)).start()
            rig.set(ANA)
            rig.touch(FunctionId.BACK)
            assertEquals(why, ROOT, rig.top)

            val opened = rig.dated { rig.press(FunctionId.SELECT) }
            assertEquals(why, CALL, rig.top)
            assertEquals(why, emptyList<String>(), rig.orders)

            rig.assertHangsUpOnceIn(opened, why)
            assertEquals(why, emptyList<ProjectionFrame>(), rig.cluster.written)
        }
    }

    private companion object {
        const val ROOT = "RootMenu"
        const val CALL = "CallPage"
        val ANA = CallInfo("Ana", "+34600000001", CallStatus.ACTIVE, id = 1L)
        val LUIS = CallInfo("Luis", "+34600000002", CallStatus.RINGING, id = 2L)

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
