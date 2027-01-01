package com.opensab.app.e2e

import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.rootmenu.RootMenuItem
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.call.CallCommands
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.LineState
import com.opensab.domain.call.NoPhoneCalls
import com.opensab.domain.call.PhoneCalls
import com.opensab.domain.call.PhoneLines
import com.opensab.domain.call.callBusWithShade
import com.opensab.domain.message.MessageNotification
import com.opensab.domain.message.MessageNotificationEvent
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.BodyType
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.ReceiptStatus
import com.opensab.sab.session.LinkRecoveryPolicy
import com.opensab.sab.session.SabSessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A call the rider sends away to use the rest of the menu, from the phone to the wire and back, on the real graph. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallBackgroundE2eTest {

    /** The buttons of [call], the same ones however many times it is posted, ringing or up. */
    private class Orders(private val call: String, private val given: MutableList<String>) : CallCommands {
        override fun answer(): Boolean = given.add("answer $call")
        override fun reject(): Boolean = given.add("reject $call")
        override fun disconnect(): Boolean = given.add("disconnect $call")
        override fun hasSameHandlesAs(other: CallCommands): Boolean = other is Orders && call == other.call
    }

    /** One SIM, doing what the test says and nothing it is told. */
    private class OneLine : PhoneCalls {
        override val lines = MutableStateFlow(linesOf(LineState.IDLE))
        override val mayAct = true
        override fun mayActOnCallsOf(packageName: String) = true
        override fun answerRingingCall() = true
        override fun endCall() = true
        override fun linesNow() = lines.value

        fun goes(state: LineState) {
            lines.value = linesOf(state)
        }

        private fun linesOf(state: LineState) = PhoneLines(state, mapOf(1 to state))
    }

    private class Ride(private val test: TestScope, private val capability: Int, phone: PhoneCalls = NoPhoneCalls) {
        private fun motorcycle() = BtuSimulator(profile = BtuProfile(displayCapability = byteArrayOf(capability.toByte())))

        val harness = SessionHarness(
            test.backgroundScope,
            btu = motorcycle(),
            callBus = callBusWithShade(),
            crashClockMillis = { test.testScheduler.currentTime },
            recovery = LinkRecoveryPolicy.ANDROID,
            phone = phone
        ).also { it.nextBtu = ::motorcycle }

        /** What the phone was told to do, whichever call it was about. It does none of it. */
        val orders = mutableListOf<String>()

        val btu get() = harness.linked
        val top get() = harness.engine.stack.peek()?.name
        val call: CallInfo? get() = harness.calls.activeCall.value
        val lastPage get() = btu.baseFrames().last().payload

        /** The pages of a call that were written, told by their second line, which no other live screen has. */
        val callPages
            get() = btu.baseFrames().count {
                it.bodyType == BodyType.LIVE_SCREEN.value &&
                    (it.payload.containsAscii("In Call") || it.payload.containsAscii("Ringing"))
            }

        val popUps get() = btu.frames.filter { it.commandId == CommandId.POP_UP.value }

        /** By the last thing the status bar was told. */
        val isPhoneLit get() = btu.indicatorMasks.last() and ActiveIndicator.PHONE.bit != 0

        suspend fun granted() = apply {
            connected()
            assertEquals(ROOT, top)
        }

        suspend fun connected() {
            harness.connect().getOrThrow()
            test.runCurrent()
            hasTheScreen()
        }

        /** [name] is what the notice says, and [call] whose buttons it has. */
        fun ring(name: String, key: String = name, call: String = name) = post(name, key, call, callType = 1)
        fun talk(name: String, key: String = name, call: String = name) = post(name, key, call, callType = 2)

        private fun post(name: String, key: String, call: String, callType: Int) {
            harness.callDriver.post(name, callType = callType, key = key, commands = Orders(call, orders))
            test.runCurrent()
        }

        fun end(key: String) {
            harness.callDriver.remove(key)
            test.runCurrent()
        }

        suspend fun press(vararg keys: FunctionId) {
            for (key in keys) {
                btu.press(key)
                test.runCurrent()
            }
        }

        suspend fun touch(key: FunctionId) {
            val shown = harness.mirror.state.value as MirrorState.Projecting
            harness.inputDispatcher.injectMirrorPress(key, shown.renderToken, System.nanoTime()).getOrThrow()
            test.runCurrent()
        }

        /** Moves the cursor of the root menu to [entry] and opens it. */
        suspend fun open(entry: RootMenuItem) {
            val menu = harness.engine.stack.peek() as RootMenuPageProvider
            for (key in listOf(FunctionId.NEXT, FunctionId.PREVIOUS)) {
                repeat(RootMenuItem.entries.size) { if (menu.selectedItem != entry) press(key) }
            }
            assertEquals(entry, menu.selectedItem)
            press(FunctionId.SELECT)
            assertNotEquals("$entry", ROOT, top)
        }

        suspend fun hasTheScreen() {
            btu.grantSabMode()
            test.runCurrent()
        }

        suspend fun inHuMode() {
            btu.returnToHuMode()
            test.runCurrent()
        }

        fun after(time: Duration) {
            test.advanceTimeBy(time)
            test.runCurrent()
        }

        fun holdPopUpReceipts() {
            btu.silentCommands = setOf(CommandId.POP_UP.value)
        }

        /** Answers the popup that is waiting, and leaves it for the rest to run. */
        suspend fun answerHeldPopUp() {
            btu.silentCommands = emptySet()
            btu.transport.emitNotification(
                SabGattUuids.SERVICE_DATA_COMM,
                SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT,
                byteArrayOf(CommandId.POP_UP.value.toByte(), popUps.last().requestId.toByte(), ReceiptStatus.SUCCESS.code.toByte())
            )
        }

        suspend fun cut(length: Duration) {
            harness.dropLink()
            after(length)
            harness.comeBack()
            test.runCurrent()
        }
    }

    @Test
    fun aCallGoesOnWhileTheRiderUsesTheMenu() {
        for (capability in listOf(0x07, 0x04)) runTest {
            val ride = Ride(this, capability).granted()
            ride.ring("Ana")
            ride.press(FunctionId.SELECT)
            ride.talk("Ana")
            assertEquals(CALL, ride.top)
            ride.press(FunctionId.BACK)
            assertEquals(ROOT, ride.top)

            val shown = ride.callPages
            for (entry in listOf(RootMenuItem.NAVIGATION, RootMenuItem.MUSIC, RootMenuItem.RIDE)) {
                ride.open(entry)
                ride.press(FunctionId.MENU)
                assertEquals("$entry", ROOT, ride.top)
            }
            assertEquals(listOf("answer Ana"), ride.orders)
            assertEquals(shown, ride.callPages)
            assertTrue(ride.isPhoneLit)

            ride.open(RootMenuItem.CALL)
            assertEquals(CALL, ride.top)
            ride.press(FunctionId.SELECT)
            assertEquals(listOf("answer Ana", "disconnect Ana"), ride.orders)
        }
    }

    @Test
    fun aCallSentAwayDoesNotComeBackWithEachRepost() = runTest {
        val ride = Ride(this, 0x07).granted()
        ride.talk("Ana")
        ride.press(FunctionId.BACK)
        val shown = ride.callPages

        for (repost in 1..10) ride.talk("Ana and $repost more", key = "Ana", call = "Ana")
        assertEquals("Ana and 10 more", ride.call?.callerName)
        assertEquals(ROOT, ride.top)

        ride.inHuMode()
        ride.hasTheScreen()
        assertEquals(ROOT, ride.top)
        assertEquals(shown, ride.callPages)
    }

    /** Once a notice has been used for two calls, nothing in it says which of them it is about. */
    @Test
    fun aSharedNoticeBringsItBackOncePerNewCall() = runTest {
        val ride = Ride(this, 0x07).granted()
        ride.talk("Ana", key = "one")
        ride.ring("Luis", key = "one")
        ride.talk("Ana", key = "one")
        assertEquals(CALL, ride.top)
        ride.press(FunctionId.BACK)
        val first = ride.call?.id

        ride.talk("Ana", key = "one")
        assertEquals(first, ride.call?.id)
        assertEquals(ROOT, ride.top)

        ride.talk("Ana 2", key = "one", call = "Ana")
        val second = ride.call?.id
        assertNotEquals(first, second)
        assertEquals(CALL, ride.top)
        ride.press(FunctionId.BACK)
        ride.talk("Ana 2", key = "one", call = "Ana")
        assertEquals(ROOT, ride.top)

        ride.talk("Ana 2", key = "one", call = "another")
        assertNotEquals(second, ride.call?.id)
        assertEquals(CALL, ride.top)
        assertEquals(emptyList<String>(), ride.orders)
    }

    @Test
    fun turningDownTheSecondCallLeavesTheFirstAway() = runTest {
        val ride = Ride(this, 0x07).granted()
        ride.talk("Ana")
        ride.press(FunctionId.BACK)
        val ana = ride.call?.id

        ride.ring("Luis")
        assertEquals(CALL, ride.top)
        ride.press(FunctionId.BACK)
        assertEquals(listOf("reject Luis"), ride.orders)
        ride.end("Luis")
        assertEquals(ROOT, ride.top)
        assertEquals(ana, ride.call?.id)

        // The same with the rider looking at Ana, which is a visit and not a claim.
        ride.open(RootMenuItem.CALL)
        ride.ring("Luis")
        assertTrue(ride.lastPage.containsAscii("Luis"))
        ride.press(FunctionId.BACK)
        ride.end("Luis")
        assertEquals(CALL, ride.top)
        assertTrue(ride.lastPage.containsAscii("Ana"))
        ride.press(FunctionId.BACK)
        assertEquals(ROOT, ride.top)
        assertEquals(listOf("reject Luis", "reject Luis"), ride.orders)
    }

    @Test
    fun theCrashAlertNeitherEndsNorBringsBackTheCall() = runTest {
        val ride = Ride(this, 0x07).granted()
        ride.talk("Ana")
        ride.press(FunctionId.BACK)

        ride.harness.crashAlertController.startCountdown(isSimulation = true)
        runCurrent()
        assertNotEquals(ROOT, ride.top)
        ride.press(FunctionId.SELECT)

        assertEquals(CrashAlertState.Idle, ride.harness.crashAlertController.state.value)
        assertEquals(emptyList<String>(), ride.orders)
        assertEquals(ROOT, ride.top)
    }

    @Test
    fun aCutDoesNotBringTheCallBack() = runTest {
        val ride = Ride(this, 0x07).granted()
        ride.talk("Ana")
        ride.press(FunctionId.BACK)
        val ana = ride.call?.id
        val before = ride.btu

        ride.cut(4.seconds)
        ride.after(5.seconds)
        ride.hasTheScreen()

        assertTrue("another link", before !== ride.btu)
        assertEquals(ROOT, ride.top)
        assertEquals(0, ride.callPages)
        assertTrue(ride.isPhoneLit)
        assertEquals(ana, ride.call?.id)
    }

    /** Another session knows nothing of the calls of the one before, which have another id by then. */
    @Test
    fun aNewSessionShowsTheCallOnce() = runTest {
        val ride = Ride(this, 0x07).granted()
        ride.talk("Ana")
        ride.press(FunctionId.BACK)
        val ana = ride.call?.id

        ride.harness.dropLink()
        ride.after(61.seconds)
        assertEquals(SabSessionState.Disconnected, ride.harness.sessions.state.value)
        ride.harness.comeBack()
        ride.connected()
        assertEquals(CALL, ride.top)
        assertNotEquals(ana, ride.call?.id)

        ride.press(FunctionId.BACK)
        assertEquals(ROOT, ride.top)
        ride.talk("Ana and Leo", key = "Ana", call = "Ana")
        assertEquals(ROOT, ride.top)
    }

    @Test
    fun aSecondCallInHuModeIsAnsweredAndShown() = runTest {
        val ride = Ride(this, 0x07).granted()
        ride.talk("Ana")
        ride.press(FunctionId.BACK)
        ride.inHuMode()

        ride.ring("Luis")
        assertTrue(ride.popUps.last().payload.containsAscii("Luis"))
        ride.press(FunctionId.SELECT)
        assertEquals(listOf("answer Luis"), ride.orders)
        ride.talk("Luis")
        ride.hasTheScreen()

        assertEquals(CALL, ride.top)
        assertTrue(ride.lastPage.containsAscii("Luis"))
    }

    /**
     * The system says how many lines are busy and not who is on them, so whoever is left is another call as
     * far as anyone can tell: it is shown, and sent away again with one more press.
     */
    @Test
    fun onTheSameLineWhoeverIsLeftIsShownOnceMore() = runTest {
        val phone = OneLine()
        val ride = Ride(this, 0x07, phone).granted()
        val seen = mutableListOf<Long?>()
        suspend fun lineGoes(state: LineState) {
            phone.goes(state)
            ride.after(1_001.milliseconds)
            assertEquals("$state", CALL, ride.top)
            seen += ride.call?.id
        }

        lineGoes(LineState.UP)
        ride.press(FunctionId.BACK)
        assertEquals(ROOT, ride.top)
        lineGoes(LineState.RINGING)
        lineGoes(LineState.UP)
        assertEquals("$seen", 3, seen.filterNotNull().distinct().size)

        ride.press(FunctionId.BACK)
        assertEquals(ROOT, ride.top)
        ride.after(5.seconds)
        assertEquals(ROOT, ride.top)
    }

    @Test
    fun aMessageWaitingBehindTheCallComesUpOnceItIsSentAway() = runTest {
        val ride = Ride(this, 0x07).granted()
        ride.talk("Ana")
        ride.harness.messageBus.post(MESSAGE)
        runCurrent()
        assertEquals(CALL, ride.top)

        ride.press(FunctionId.BACK)
        assertEquals("MessagePromptPage", ride.top)

        ride.press(FunctionId.BACK)
        assertEquals(ROOT, ride.top)
        assertEquals("Marta", ride.harness.message.currentMessage.value?.sender)
        assertEquals(emptyList<String>(), ride.orders)
    }

    @Test
    fun withoutPagesOnlySelectEndsTheCall() {
        for (capability in listOf(0x01, 0x03)) runTest {
            val ride = Ride(this, capability).granted()
            ride.talk("Ana")
            ride.press(FunctionId.BACK, FunctionId.MENU)
            assertEquals("$capability", CALL, ride.top)

            ride.touch(FunctionId.BACK)
            assertEquals("$capability", ROOT, ride.top)
            ride.press(FunctionId.NEXT, FunctionId.SELECT)
            assertEquals("$capability", NAVIGATION, ride.top)
            assertEquals("$capability", emptyList<String>(), ride.orders)

            ride.press(FunctionId.MENU)
            ride.open(RootMenuItem.CALL)
            ride.press(FunctionId.SELECT)
            assertEquals("$capability", listOf("disconnect Ana"), ride.orders)
            assertEquals("$capability", 0, ride.btu.baseFrames().size)
        }
    }

    /** Ana's popup is on its way out, and the call that took its place has been sent away from the phone. */
    @Test
    fun aCallSentAwayIsNotHungUpBehindThePopUp() = runTest {
        val ride = Ride(this, 0x03).granted()
        ride.ring("Ana")
        ride.holdPopUpReceipts()
        ride.end("Ana")
        ride.talk("Leo")
        ride.touch(FunctionId.BACK)
        ride.press(FunctionId.NEXT)

        ride.press(FunctionId.SELECT)
        assertEquals("kept for the popup", ROOT, ride.top)
        assertEquals(emptyList<String>(), ride.orders)

        ride.answerHeldPopUp()
        runCurrent()
        ride.press(FunctionId.SELECT)
        assertEquals(NAVIGATION, ride.top)
        assertEquals(emptyList<String>(), ride.orders)
    }

    private companion object {
        const val ROOT = "RootMenu"
        const val CALL = "CallPage"
        const val NAVIGATION = "NavMenu"

        val MESSAGE = MessageNotificationEvent.Posted(
            MessageNotification(
                packageName = "com.whatsapp",
                key = "0|com.whatsapp|1|null|10123",
                title = "Marta",
                text = "Where are you",
                conversationTitle = null,
                isGroupConversation = false,
                isGroupSummary = false,
                isOngoing = false,
                postTimeMillis = 1_700_000_000_000L
            )
        )
    }
}
