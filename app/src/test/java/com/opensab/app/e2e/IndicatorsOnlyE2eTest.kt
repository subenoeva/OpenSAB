package com.opensab.app.e2e

import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorState
import com.opensab.domain.call.CallCommands
import com.opensab.domain.call.callBusWithShade
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.CommandId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
}
