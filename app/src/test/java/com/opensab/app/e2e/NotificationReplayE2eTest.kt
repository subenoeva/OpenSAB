package com.opensab.app.e2e

import com.opensab.domain.call.PendingIntentCallCommands
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.domain.message.MessageNotification
import com.opensab.domain.message.MessageNotificationEvent
import com.opensab.sab.protocol.projection.ActiveIndicator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins what each notification bus replays across a session start.
 *
 * `CallNotificationBus` keeps the call notifications that are live, and only those, so a call
 * already ringing when the rider connects still lights PHONE and mounts the call page — the source
 * only starts when the session does — while one that ended before he connected is not rebuilt.
 * `NavigationNotificationBus` keeps the last instruction for the same reason.
 * `MessageNotificationBus` replays nothing: a message is an event,
 * and reading it after the fact would tell the rider about something that already happened on the
 * phone before he ever connected.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationReplayE2eTest {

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

    @Test
    fun answeringStopsTheInFlightCallerAnnouncement() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()
        harness.spoken.speaksUntilStopped = true
        harness.callDriver.post("Ana")
        runCurrent()
        val before = harness.spoken.stopCalls
        harness.callDriver.post("Ana", callType = 2)
        runCurrent()
        assertEquals(before + 1, harness.spoken.stopCalls)
    }

    @Test
    fun failedDeclineKeepsButtonsAliveAndRemovingBRestoresA() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.connect().getOrThrow()
        harness.handOverScreen()
        var attempts = 0
        val commands = PendingIntentCallCommands(null, "decline", null, null) {
            attempts++
            throw SecurityException()
        }
        harness.callDriver.post("A", callType = 2, key = "a")
        runCurrent()
        harness.callDriver.post("B", key = "b", commands = commands)
        runCurrent()
        for (button in listOf(FunctionId.BACK, FunctionId.MENU, FunctionId.BACK)) {
            harness.btu.press(button)
            runCurrent()
            assertEquals("CallPage", harness.engine.stack.peek()?.name)
        }
        assertEquals(2, attempts)
        harness.callDriver.remove("b")
        runCurrent()
        assertEquals("A", harness.calls.activeCall.value?.callerName)
        assertEquals("CallPage", harness.engine.stack.peek()?.name)
        harness.callDriver.remove("a")
        runCurrent()
        assertEquals("RootMenu", harness.engine.stack.peek()?.name)
    }

    @Test
    fun `a call ringing before the session opens lights PHONE and takes the screen once connected`() = runTest {
        val harness = SessionHarness(backgroundScope)

        harness.callDriver.post(callerName = "Ana", callerNumber = "+34600000000")
        runCurrent()
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()

        assertTrue(
            "a call already ringing when the session opens has to be found by the collector that starts with it",
            ActiveIndicator.PHONE in harness.indicators.state.value
        )
        assertEquals(
            "and what the cluster was last told has to be what the publisher believes it left",
            harness.indicators.mask,
            harness.btu.indicatorMasks.last()
        )
        assertEquals(
            listOf("RootMenu", "CallPage"),
            harness.engine.stack.snapshot().map { it.name }
        )
    }

    @Test
    fun `a call that ended before the session opens neither lights PHONE nor takes the screen`() = runTest {
        val harness = SessionHarness(backgroundScope)

        harness.callDriver.post(callerName = "Ana", callType = 1)
        harness.callDriver.remove()
        harness.callDriver.post(callerName = "Ana", callType = 2)
        harness.callDriver.remove()
        runCurrent()
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()

        assertNull("a call that is over is not state", harness.calls.activeCall.value)
        assertFalse(
            "and no mask that ever reached the cluster carried PHONE",
            harness.btu.indicatorMasks.any { ActiveIndicator.PHONE.bit and it != 0 }
        )
        assertEquals("RootMenu", harness.engine.stack.peek()?.name)
    }

    @Test
    fun `a message posted before the session opens is not read once connected`() = runTest {
        val harness = SessionHarness(backgroundScope)

        harness.messageBus.post(whatsApp())
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()

        assertNull(
            "the message bus replays nothing: a message posted before anybody was collecting is gone",
            harness.message.currentMessage.value
        )
        assertFalse(
            "with no message read back, nothing lights MESSAGE",
            ActiveIndicator.MESSAGE in harness.indicators.state.value
        )
        assertEquals(
            "the carousel, not the message page, is what the rider finds",
            "RootMenu",
            harness.engine.stack.peek()?.name
        )
    }

    @Test
    fun `ignore mode carousel call pops cleanly on BACK then Removed and on remote end while preserving A when B ends`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.settings.updateSettings {
            it.copy(inboundCallMode = com.opensab.domain.settings.InboundCallMode.IGNORE)
        }
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()

        // Call A is active, IGNORE mode keeps RootMenu visible.
        harness.callDriver.post(key = "call-a", callerName = "Alice", callType = 2)
        runCurrent()
        assertEquals(listOf("RootMenu"), harness.engine.stack.snapshot().map { it.name })

        // Rider opens Phone from the carousel -> CallPage mounts on the base stack.
        repeat(2) {
            harness.btu.press(com.opensab.sab.protocol.assignment.FunctionId.NEXT)
            runCurrent()
        }
        harness.btu.press(com.opensab.sab.protocol.assignment.FunctionId.SELECT)
        runCurrent()
        assertEquals(listOf("RootMenu", "CallPage"), harness.engine.stack.snapshot().map { it.name })

        // Call B arrives while CallPage is open, then B ends -> CallPage stays mounted for Call A.
        harness.callDriver.post(key = "call-b", callerName = "Bob", callType = 1)
        runCurrent()
        harness.callDriver.remove(key = "call-b")
        runCurrent()
        assertEquals(listOf("RootMenu", "CallPage"), harness.engine.stack.snapshot().map { it.name })
        assertEquals("Alice", harness.calls.activeCall.value?.callerName)

        // Rider presses BACK (hangUp), then Call A is removed -> CallPage auto-pops cleanly to RootMenu.
        harness.btu.press(com.opensab.sab.protocol.assignment.FunctionId.BACK)
        runCurrent()
        harness.callDriver.remove(key = "call-a")
        runCurrent()
        assertEquals(listOf("RootMenu"), harness.engine.stack.snapshot().map { it.name })

        // Remote end without BACK also auto-pops CallPage from the base stack cleanly.
        harness.callDriver.post(key = "call-c", callerName = "Carol", callType = 2)
        runCurrent()
        harness.btu.press(com.opensab.sab.protocol.assignment.FunctionId.SELECT)
        runCurrent()
        assertEquals(listOf("RootMenu", "CallPage"), harness.engine.stack.snapshot().map { it.name })
        harness.callDriver.remove(key = "call-c")
        runCurrent()
        assertEquals(listOf("RootMenu"), harness.engine.stack.snapshot().map { it.name })
        // Remote end while in HU_MODE also pops base CallPage before rendering when SAB_MODE returns.
        harness.callDriver.post(key = "call-d", callerName = "Diana", callType = 2)
        runCurrent()
        harness.btu.press(com.opensab.sab.protocol.assignment.FunctionId.SELECT)
        runCurrent()
        assertEquals(listOf("RootMenu", "CallPage"), harness.engine.stack.snapshot().map { it.name })
        harness.btu.returnToHuMode()
        runCurrent()
        harness.callDriver.remove(key = "call-d")
        runCurrent()
        harness.handOverScreen()
        runCurrent()
        assertEquals(listOf("RootMenu"), harness.engine.stack.snapshot().map { it.name })

        assertTrue(
            "no standby 'No Call' frame should reach the wire when CallPage auto-pops",
            harness.btu.baseFrames().none { String(it.payload, Charsets.ISO_8859_1).contains("No Call") }
        )
    }
}
