package com.opensab.app.e2e

import com.opensab.domain.message.MessageNotification
import com.opensab.domain.message.MessageNotificationEvent
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.CommandId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the whole mask sequence a session writes to the cluster. Written with the standard `runTest`
 * dispatcher — not `UnconfinedTestDispatcher`, which the harness's other e2e tests use — because
 * what matters here is what the standard dispatcher does and does not run before a session closes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class IndicatorSequenceE2eTest {

    private fun whatsApp() = MessageNotificationEvent.Posted(
        MessageNotification(
            packageName = "com.whatsapp",
            key = "0|com.whatsapp|1|null|10123",
            title = "Elena",
            text = "Are you far",
            conversationTitle = null,
            isGroupConversation = false,
            isGroupSummary = false,
            isOngoing = false,
            postTimeMillis = 1_700_000_000_000L
        )
    )

    private fun instruction() = NavInstruction(
        title = "In 200 m",
        streetName = "Gran Via",
        distanceFormatted = "200 m",
        maneuver = ManeuverType.TURN_RIGHT
    )

    @Test
    fun `a session lights and clears every source bit in the order it does today`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()

        harness.media.setStatus(PlaybackStatus.PLAYING)
        runCurrent()
        harness.callDriver.post(callerName = "Ana", callerNumber = "+34600000000")
        runCurrent()
        harness.messageBus.post(whatsApp())
        runCurrent()
        harness.navigationBus.post(instruction())
        runCurrent()

        harness.callDriver.remove()
        runCurrent()
        harness.messageBus.post(MessageNotificationEvent.Removed("0|com.whatsapp|1|null|10123"))
        runCurrent()
        harness.navigationBus.post(null)
        runCurrent()
        harness.media.setStatus(PlaybackStatus.PAUSED)
        runCurrent()

        assertEquals(
            "the whole mask sequence a live session writes to the cluster today",
            listOf(
                ActiveIndicator.MUSIC.bit,
                ActiveIndicator.MUSIC.bit or ActiveIndicator.PHONE.bit,
                ActiveIndicator.MUSIC.bit or ActiveIndicator.PHONE.bit or ActiveIndicator.MESSAGE.bit,
                ActiveIndicator.MUSIC.bit or ActiveIndicator.PHONE.bit or ActiveIndicator.MESSAGE.bit or ActiveIndicator.NAVIGATION.bit,
                ActiveIndicator.MUSIC.bit or ActiveIndicator.MESSAGE.bit or ActiveIndicator.NAVIGATION.bit,
                ActiveIndicator.MUSIC.bit or ActiveIndicator.NAVIGATION.bit,
                ActiveIndicator.MUSIC.bit,
                0x00
            ),
            harness.btu.indicatorMasks
        )
    }

    @Test
    fun `closing a session turns the indicators off once`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()

        harness.media.setStatus(PlaybackStatus.PLAYING)
        runCurrent()
        harness.callDriver.post(callerName = "Ana", callerNumber = "+34600000000")
        runCurrent()
        harness.messageBus.post(whatsApp())
        runCurrent()
        harness.navigationBus.post(instruction())
        runCurrent()
        val masksWhileAlive = harness.btu.indicatorMasks.size

        harness.disconnect()
        runCurrent()

        assertEquals(
            "only the farewell writes, and not each indicator as its source stops",
            listOf(0x00),
            harness.btu.indicatorMasks.drop(masksWhileAlive)
        )
    }

    @Test
    fun `ignoring calls still lights PHONE and leaves the screen alone`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.settings.set { it.copy(inboundCallMode = InboundCallMode.IGNORE) }
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()

        harness.callDriver.post(callerName = "Ana", callerNumber = "+34600000000")
        runCurrent()

        assertTrue(
            "ignoring the call must not stop it lighting the bit",
            ActiveIndicator.PHONE in harness.indicators.state.value
        )
        assertEquals(
            "and what the cluster was last told has to be what the publisher believes it left",
            harness.indicators.mask,
            harness.btu.indicatorMasks.last()
        )
        assertEquals(
            "ignoring a call must not take the screen",
            "RootMenu",
            harness.engine.stack.peek()?.name
        )
    }

    @Test
    fun `ignoring messages still lights MESSAGE and leaves the screen alone`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.settings.set { it.copy(inboundMessageMode = InboundMessageMode.IGNORE) }
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()

        harness.messageBus.post(whatsApp())
        runCurrent()

        assertTrue(
            "ignoring the message must not stop it lighting the bit",
            ActiveIndicator.MESSAGE in harness.indicators.state.value
        )
        assertEquals(
            "and what the cluster was last told has to be what the publisher believes it left",
            harness.indicators.mask,
            harness.btu.indicatorMasks.last()
        )
        assertEquals(
            "ignoring a message must not take the screen",
            "RootMenu",
            harness.engine.stack.peek()?.name
        )
    }

    @Test
    fun `three seconds without a network light the bit and its return puts it out`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()

        harness.online.value = false
        runCurrent()
        advanceTimeBy(2_999.milliseconds)
        runCurrent()
        assertTrue("a short cut is not worth telling", harness.btu.indicatorMasks.none { it != 0 })
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(ActiveIndicator.NO_NETWORK.bit, harness.btu.indicatorMasks.last())

        harness.online.value = true
        runCurrent()
        assertEquals(0, harness.btu.indicatorMasks.last())
    }

    /**
     * The opening of the reference motorcycle, `0536` with every capability: whatever the network, the
     * cluster gets the request and, once it hands the screen over, the first page.
     */
    @Test
    fun `a phone without a network opens the session as before`() {
        listOf(800.milliseconds, 4_900.milliseconds).forEach { grantAfter ->
            val openings = listOf(true, false).map { online -> openingWith(online, grantAfter) }

            assertEquals(
                "granted after $grantAfter",
                listOf(CommandId.REQUEST_SAB_MODE.value, CommandId.MYSTERY_BOX.value),
                openings.first().map { it.commandId }
            )
            assertEquals(
                "granted after $grantAfter",
                openings.first().map { it.payload.toList() },
                openings.last().map { it.payload.toList() }
            )
        }
    }

    /** Every frame up to the first page, after checking when the bit follows it. */
    private fun openingWith(online: Boolean, grantAfter: Duration): List<WireFrame> {
        lateinit var opening: List<WireFrame>
        runTest {
            val harness = SessionHarness(backgroundScope)
            harness.online.value = online
            harness.connect().getOrThrow()
            runCurrent()
            advanceTimeBy(grantAfter)
            runCurrent()
            harness.handOverScreen()
            runCurrent()
            opening = harness.btu.frames

            advanceTimeBy(2_999.milliseconds)
            runCurrent()
            assertTrue("nothing yet", harness.btu.indicatorMasks.none { it != 0 })
            advanceTimeBy(1.milliseconds)
            runCurrent()
            assertEquals(!online, ActiveIndicator.NO_NETWORK.bit in harness.btu.indicatorMasks)
        }
        return opening
    }
}
