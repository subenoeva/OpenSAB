package com.opensab.app.e2e

import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.call.CallCommands
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.callBusWithShade
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.ReceiptStatus
import com.opensab.sab.session.LinkRecoveryPolicy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** A call that comes in where its page cannot be seen, from the phone to the wire and back, on the real graph. */
@OptIn(ExperimentalCoroutinesApi::class)
class CallInHuE2eTest {

    /** What the phone was told to do with one call. It goes on ringing whatever it is told. */
    private class Orders : CallCommands {
        val given = mutableListOf<String>()
        override fun answer(): Boolean = given.add("answer")
        override fun reject(): Boolean = given.add("reject")
        override fun disconnect(): Boolean = given.add("disconnect")
    }

    private class Ride(private val test: TestScope, private val capability: Int) {
        private fun motorcycle() = BtuSimulator(profile = BtuProfile(displayCapability = byteArrayOf(capability.toByte())))

        val harness = SessionHarness(
            test.backgroundScope,
            btu = motorcycle(),
            callBus = callBusWithShade(),
            crashClockMillis = { test.testScheduler.currentTime },
            recovery = LinkRecoveryPolicy.ANDROID
        ).also { it.nextBtu = ::motorcycle }

        val btu get() = harness.linked
        val popUps get() = btu.frames.filter { it.commandId == CommandId.POP_UP.value }
        val requests get() = btu.frames.count { it.commandId == CommandId.REQUEST_SAB_MODE.value }
        val pages get() = btu.baseFrames().size

        suspend fun connect() = apply {
            harness.connect().getOrThrow()
            test.runCurrent()
        }

        suspend fun granted() = apply {
            connect()
            harness.handOverScreen()
            test.runCurrent()
        }

        /** With the native screen back up. */
        suspend fun inHuMode() = apply {
            granted()
            btu.returnToHuMode()
            test.runCurrent()
        }

        fun ring(name: String, number: String = "+34600000000", key: String = name): Orders =
            post(name, number, key, callType = 1)

        fun talk(name: String, key: String = name): Orders = post(name, "+34600000000", key, callType = 2)

        private fun post(name: String, number: String, key: String, callType: Int): Orders {
            val orders = Orders()
            harness.callDriver.post(name, number, callType, key, orders)
            test.runCurrent()
            return orders
        }

        /** Without a moment for anyone to notice. */
        fun end(key: String) = harness.callDriver.remove(key)

        suspend fun press(vararg keys: FunctionId) {
            for (key in keys) {
                btu.press(key)
                test.runCurrent()
            }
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

        val shown get() = harness.mirror.state.value as MirrorState.Projecting

        suspend fun touch(key: FunctionId) {
            harness.inputDispatcher.injectMirrorPress(key, shown.renderToken, System.nanoTime()).getOrThrow()
            test.runCurrent()
        }

        suspend fun cut(length: Duration) {
            harness.dropLink()
            after(length)
            harness.comeBack()
            test.runCurrent()
        }
    }

    private fun WireFrame.isClear() = payload.contentEquals(ProjectionFrame.DismissModal(requestId).encode())
    private fun WireFrame.isCall(name: String) = !isClear() && payload.containsAscii(name)

    private val twoButtons = listOf(
        IconId.POPUP_ARROW_LEFT.id, ColorId.PURE_BLACK.id, IconId.POPUP_HANGUP.id, ColorId.PURE_WHITE.id, ColorId.NEGATIVE.id,
        IconId.POPUP_ARROW_RIGHT.id, ColorId.PURE_BLACK.id, IconId.POPUP_CALL.id, ColorId.PURE_WHITE.id, ColorId.POSITIVE.id
    )

    private fun WireFrame.actions() = payload.takeLast(10).map { it.toInt() and 0xFF }

    @Test
    fun aCallIsAnsweredWithoutLeavingTheNativeScreen() = runTest {
        val ride = Ride(this, 0x07).inHuMode()
        val requests = ride.requests
        val pages = ride.pages
        val ana = ride.ring("Ana")

        val popUp = ride.popUps.single()
        assertTrue(popUp.isCall("Ana"))
        assertEquals(twoButtons, popUp.actions())
        assertEquals("nobody asked for the screen yet", requests, ride.requests)

        ride.press(FunctionId.SELECT)
        assertEquals(listOf("answer"), ana.given)
        assertEquals(2, ride.popUps.size)
        assertTrue(ride.popUps.last().isClear())
        assertEquals(requests + 1, ride.requests)
        assertEquals(pages, ride.pages)

        ride.harness.handOverScreen()
        runCurrent()
        assertTrue("the call page", ride.btu.baseFrames().last().payload.containsAscii("Ana"))
    }

    @Test
    fun withoutTheGrantTheCallGoesOn() = runTest {
        val ride = Ride(this, 0x07).inHuMode()
        val requests = ride.requests
        val pages = ride.pages
        ride.ring("Ana")
        ride.press(FunctionId.SELECT)
        ride.talk("Ana")
        ride.after(30.seconds)

        assertEquals(CallStatus.ACTIVE, ride.harness.calls.activeCall.value?.status)
        assertEquals(pages, ride.pages)
        assertEquals(requests + 1, ride.requests)
    }

    @Test
    fun goingToHuModeWithACallRinging() = runTest {
        val ride = Ride(this, 0x07).granted()
        ride.harness.navigationBus.post(NavInstruction("Turn right", "Gran Via", "200 m", ManeuverType.TURN_RIGHT))
        runCurrent()
        assertTrue(ride.popUps.last().payload.containsAscii("Gran Via"))
        val ana = ride.ring("Ana")

        ride.btu.returnToHuMode()
        runCurrent()

        assertTrue(ride.popUps.last().isCall("Ana"))
        ride.press(FunctionId.SELECT)
        assertEquals(listOf("answer"), ana.given)
    }

    @Test
    fun aCallDuringTheOpeningChangesNothing() = runTest {
        val ride = Ride(this, 0x07)
        ride.ring("Ana")
        ride.connect()
        ride.after(800.milliseconds)
        assertEquals(0, ride.popUps.size)
        assertEquals(1, ride.requests)

        ride.harness.handOverScreen()
        runCurrent()
        assertEquals(0, ride.popUps.size)
        assertEquals(1, ride.requests)
        assertTrue(ride.btu.baseFrames().last().payload.containsAscii("Ana"))
    }

    @Test
    fun aCallOnAGrantedClusterWithoutPagesIsAnsweredFromItsPopUp() = runTest {
        val ride = Ride(this, 0x03).granted()
        val requests = ride.requests
        val ana = ride.ring("Ana")

        assertEquals(twoButtons, ride.popUps.single().actions())
        assertEquals("CallPage", ride.shown.page.pageName)
        assertTrue(ride.shown.page.actions.any { it.token == MirrorActionToken.ACCEPT_CALL && it.enabled })

        ride.press(FunctionId.SELECT)
        assertEquals("once, so the page did not hear it too", listOf("answer"), ana.given)
        assertEquals(requests, ride.requests)
        assertEquals(0, ride.pages)
    }

    /** Ana's popup is on the cluster, she hangs up and the next call comes in: its popup is still on the way. */
    @Test
    fun aPressNeverAnswersTheCallBehindThePopUp() {
        for (next in listOf("Leo", "Ana")) runTest {
            val ride = Ride(this, 0x03).granted()
            val first = ride.ring("Ana", key = "first")
            ride.holdPopUpReceipts()
            ride.end("first")
            val second = ride.ring(next, key = "second")
            assertTrue(ride.popUps.last().isCall(next))
            assertEquals(2, ride.popUps.size)

            ride.press(FunctionId.SELECT, FunctionId.BACK)
            assertEquals(next, emptyList<String>(), first.given + second.given)

            ride.answerHeldPopUp()
            runCurrent()
            ride.press(FunctionId.SELECT)
            assertEquals(next, emptyList<String>(), first.given)
            assertEquals(next, listOf("answer"), second.given)
        }
    }

    @Test
    fun aRefusedPopUpLeavesTheAnswerToThePhone() = runTest {
        val ride = Ride(this, 0x03).granted()
        val ana = ride.ring("Ana")
        ride.btu.receiptStatusFor = { if (it.payload.containsAscii("Leo")) REFUSED else ReceiptStatus.SUCCESS.code }
        ride.end("Ana")
        val leo = ride.ring("Leo")
        assertTrue(ride.popUps.last().isCall("Leo"))

        ride.press(FunctionId.SELECT, FunctionId.BACK)
        assertEquals(emptyList<String>(), ana.given + leo.given)

        ride.touch(FunctionId.SELECT)
        assertEquals(listOf("answer"), leo.given)
    }

    @Test
    fun aCallTakenElsewhereIsNotHungUpBehindThePopUp() = runTest {
        val ride = Ride(this, 0x03).granted()
        ride.ring("Ana")
        ride.holdPopUpReceipts()
        ride.end("Ana")
        val leo = ride.talk("Leo")
        assertTrue(ride.popUps.last().isClear())
        assertEquals("CallPage", ride.shown.page.pageName)

        ride.press(FunctionId.SELECT)
        assertEquals(emptyList<String>(), leo.given)

        // The band hears the answer first, and the engine gets to the press once the popup is gone.
        ride.answerHeldPopUp()
        ride.btu.press(FunctionId.SELECT)
        runCurrent()
        assertEquals(emptyList<String>(), leo.given)

        ride.press(FunctionId.SELECT)
        assertEquals(listOf("disconnect"), leo.given)
    }

    @Test
    fun aClusterOfIndicatorsAnswersAsBefore() = runTest {
        val ride = Ride(this, 0x01).granted()
        val ana = ride.ring("Ana")
        ride.end("Ana")
        val leo = ride.ring("Leo")
        ride.press(FunctionId.SELECT)

        assertEquals(emptyList<String>(), ana.given)
        assertEquals(listOf("answer"), leo.given)
        assertEquals(0, ride.popUps.size)
    }

    @Test
    fun aCallAskedForBeforeTheCutIsNotAskedForAgain() = runTest {
        val ride = Ride(this, 0x05).inHuMode()
        val requests = ride.requests
        ride.ring("Ana")
        assertEquals(requests + 1, ride.requests)
        assertEquals(0, ride.popUps.size)

        ride.after(5.seconds)
        ride.cut(4.seconds)
        assertTrue("another link", ride.btu !== ride.harness.btu)
        ride.after(11.seconds)
        assertEquals("the two of its own opening", 2, ride.requests)
        ride.after(30.seconds)
        assertEquals(2, ride.requests)
        assertEquals(CallStatus.RINGING, ride.harness.calls.activeCall.value?.status)
    }

    @Test
    fun aCallTurnedDownBeforeTheCutIsNotShownAgain() = runTest {
        val ride = Ride(this, 0x07).inHuMode()
        val ana = ride.ring("Ana")
        ride.press(FunctionId.BACK)
        assertEquals(listOf("reject"), ana.given)

        ride.after(5.seconds)
        ride.cut(4.seconds)
        ride.after(30.seconds)
        assertTrue("another link", ride.btu !== ride.harness.btu)
        assertEquals(CallStatus.RINGING, ride.harness.calls.activeCall.value?.status)
        assertFalse(ride.popUps.any { it.isCall("Ana") })
    }

    @Test
    fun theCrashAlertComesFirst() = runTest {
        val ride = Ride(this, 0x07).inHuMode()
        val ana = ride.ring("Ana")
        ride.harness.crashAlertController.startCountdown(isSimulation = true)
        runCurrent()
        ride.press(FunctionId.SELECT)

        assertEquals(CrashAlertState.Idle, ride.harness.crashAlertController.state.value)
        assertEquals(emptyList<String>(), ana.given)
    }

    private companion object {
        const val REFUSED = 0x0C
    }
}
