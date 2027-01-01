package com.opensab.app.e2e

import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.rootmenu.RootMenuItem
import com.opensab.cluster.rootmenu.RootMenuPageProvider
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.call.CallCommands
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.callBusWithShade
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.BodyType
import com.opensab.sab.session.LinkRecoveryPolicy
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration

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

    private class Ride(private val test: TestScope, private val capability: Int) {
        private fun motorcycle() = BtuSimulator(profile = BtuProfile(displayCapability = byteArrayOf(capability.toByte())))

        val harness = SessionHarness(
            test.backgroundScope,
            btu = motorcycle(),
            callBus = callBusWithShade(),
            crashClockMillis = { test.testScheduler.currentTime },
            recovery = LinkRecoveryPolicy.ANDROID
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

        /** By the last thing the status bar was told. */
        val isPhoneLit get() = btu.indicatorMasks.last() and ActiveIndicator.PHONE.bit != 0

        suspend fun granted() = apply {
            harness.connect().getOrThrow()
            test.runCurrent()
            btu.grantSabMode()
            test.runCurrent()
            assertEquals(ROOT, top)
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

    private companion object {
        const val ROOT = "RootMenu"
        const val CALL = "CallPage"
    }
}
