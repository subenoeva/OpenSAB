package com.opensab.app.e2e

import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.rootmenu.RootMenuItem
import com.opensab.domain.call.CallCommands
import com.opensab.domain.call.callBusWithShade
import com.opensab.domain.message.MessageMenuGates
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/** A whole session with a motorcycle whose cluster declares indicators and nothing else. */
@OptIn(ExperimentalCoroutinesApi::class)
class IndicatorsOnlyE2eTest {

    private fun indicatorsOnly() = BtuSimulator(profile = BtuProfile(displayCapability = byteArrayOf(0x01)))

    @Test
    fun aWholeSessionWritesNoPageAndNoPopUp() = runTest {
        val harness = SessionHarness(backgroundScope, btu = indicatorsOnly())
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()
        val shown = harness.mirror.state.value as MirrorState.Projecting
        assertEquals("RootMenu", shown.page.pageName)
        assertEquals(MirrorDelivery.IndicatorsOnly, shown.delivery)

        harness.btu.press(FunctionId.NEXT)
        runCurrent()
        harness.navigationBus.post(
            NavInstruction(
                title = "In 200 m",
                streetName = "Gran Via",
                distanceFormatted = "200 m",
                maneuver = ManeuverType.TURN_RIGHT
            )
        )
        harness.media.setStatus(PlaybackStatus.PLAYING)
        advanceTimeBy(6.seconds)
        runCurrent()
        assertEquals(ActiveIndicator.NAVIGATION.bit or ActiveIndicator.MUSIC.bit, harness.btu.indicatorMasks.last())

        harness.disconnect()
        runCurrent()

        val commands = harness.btu.frames.map { it.commandId }
        assertTrue("$commands", CommandId.MYSTERY_BOX.value !in commands)
        assertTrue("$commands", CommandId.POP_UP.value !in commands)
        assertTrue("$commands", CommandId.REQUEST_SAB_MODE.value in commands)
        assertEquals("the farewell puts the bits out", 0, harness.btu.indicatorMasks.last())
    }

    @Test
    fun aCallIsAnsweredFromTheHandlebar() = runTest {
        var answered = 0
        val commands = object : CallCommands {
            override fun answer(): Boolean {
                answered++
                return true
            }
            override fun reject(): Boolean = false
            override fun disconnect(): Boolean = false
        }
        val harness = SessionHarness(backgroundScope, btu = indicatorsOnly(), callBus = callBusWithShade())
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()
        harness.callDriver.post("Ana", "+34600000000", commands = commands)
        runCurrent()
        assertEquals(ActiveIndicator.PHONE.bit, harness.btu.indicatorMasks.last())

        harness.btu.press(FunctionId.SELECT)
        runCurrent()

        assertEquals(1, answered)
    }

    /** On the message menu, one SELECT away from asking for a contact by voice. */
    private suspend fun TestScope.onTheMessageMenu(btu: BtuSimulator = indicatorsOnly()): SessionHarness {
        val harness = SessionHarness(backgroundScope, btu = btu)
        harness.messageMenuAccess.next = MessageMenuGates(voice = true, favorites = emptyList())
        harness.recognizer.listensUntilReleased = true
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()
        repeat(RootMenuItem.entries.indexOf(RootMenuItem.MESSAGE)) {
            harness.btu.press(FunctionId.NEXT)
            runCurrent()
        }
        harness.btu.press(FunctionId.SELECT)
        runCurrent()
        assertEquals("MessageMenu", harness.engine.stack.peek()?.name)
        return harness
    }

    /** Nothing on the cluster says "speak now" but the bit. */
    @Test
    fun dictatingBlinksTheMessageBit() = runTest {
        val harness = onTheMessageMenu()
        val before = harness.btu.indicatorMasks.size

        harness.btu.press(FunctionId.SELECT)
        runCurrent()
        assertEquals(1, harness.recognizer.listenCalls)
        advanceTimeBy(1_600.milliseconds)
        val message = ActiveIndicator.MESSAGE.bit
        assertEquals(listOf(message, 0, message, 0), harness.btu.indicatorMasks.drop(before))

        harness.btu.press(FunctionId.BACK)
        runCurrent()
        val after = harness.btu.indicatorMasks
        advanceTimeBy(3.seconds)
        assertEquals("the bit is given back when the page goes", after, harness.btu.indicatorMasks)
        assertEquals(0, after.last())
    }

    @Test
    fun listeningShowsAPopUpWhereThereAreNoPages() = runTest {
        val harness = onTheMessageMenu(BtuSimulator(profile = BtuProfile(displayCapability = byteArrayOf(0x03))))
        fun popUps() = harness.btu.frames.filter { it.commandId == CommandId.POP_UP.value }
        assertEquals(0, popUps().size)

        harness.btu.press(FunctionId.SELECT)
        runCurrent()
        assertEquals(1, harness.recognizer.listenCalls)
        assertTrue(popUps().single().payload.containsAscii("Listening"))

        harness.btu.press(FunctionId.BACK)
        runCurrent()
        assertEquals(2, popUps().size)
        val last = popUps().last()
        assertArrayEquals(ProjectionFrame.DismissModal(last.requestId).encode(), last.payload)
        assertEquals("the page heard the BACK too", "MessageMenu", harness.engine.stack.peek()?.name)
        assertEquals(0, harness.btu.baseFrames().size)
    }

    @Test
    fun aSessionThatClosesWhileListeningLeavesNothingLit() = runTest {
        val harness = onTheMessageMenu()
        harness.btu.press(FunctionId.SELECT)
        runCurrent()
        assertEquals(ActiveIndicator.MESSAGE.bit, harness.btu.indicatorMasks.last())

        harness.disconnect()
        runCurrent()
        val written = harness.btu.indicatorMasks
        advanceTimeBy(3.seconds)

        assertEquals(0, written.last())
        assertEquals(written, harness.btu.indicatorMasks)
        assertEquals(emptySet<ActiveIndicator>(), harness.indicators.state.value)
        harness.indicators.set(ActiveIndicator.MUSIC, true)
        assertEquals("the next session inherits no override", ActiveIndicator.MUSIC.bit, harness.indicators.mask)
    }
}
