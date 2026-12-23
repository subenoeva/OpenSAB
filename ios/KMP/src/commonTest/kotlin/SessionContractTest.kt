package com.opensab.sab.session

import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.InputDecoder
import com.opensab.sab.protocol.projection.DisplayEncoder
import com.opensab.sab.protocol.projection.DisplayText
import com.opensab.sab.session.OperationKind.*
import com.opensab.sab.session.SessionPhase.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

private fun link(menu: Boolean = false, limit: Int = 244) = SabSession(false, limit, menu)
private fun SabSession.op(kind: OperationKind) = assertNotNull(pending).also { assertEquals(kind, it.kind) }
private fun SabSession.notify(code: Int) = input(byteArrayOf(code.toByte()))
private fun SabSession.expire(ms: Int) {
    val timer = assertNotNull(deadline)
    assertEquals(ms, timer.delayMillis)
    elapsed(timer)
}

private fun SabSession.subscribe(firmware: String? = "10.01", display: ByteArray = byteArrayOf(7)) {
    authenticated(op(AUTHENTICATE))
    profileRead(op(READ_PROFILE), "0536", firmware, display)
    completed(op(SUBSCRIBE_CONTROL))
    completed(op(SUBSCRIBE_INPUT))
    completed(op(SUBSCRIBE_ASSIGNMENT))
}

private fun SabSession.batch(fault: Int = 0, timeout: Int = 0) {
    for (id in 1..27) {
        val record = op(WRITE_ASSIGNMENT)
        val bytes = record.payload!!
        assertEquals(id, record.id)
        assertEquals(if (id <= 10) 1 else 2, bytes[0].toInt())
        completed(record)
        if (id == timeout) expire(300)
        else reply(ReplyChannel.ASSIGNMENT, bytes.copyOf(3) + when (id) {
            fault -> byteArrayOf(12, 4)
            19 -> byteArrayOf(13)
            else -> byteArrayOf(1)
        })
    }
    val end = op(END_ASSIGNMENT)
    assertContentEquals(byteArrayOf(3), end.payload)
    completed(end)
}

private fun SabSession.ready() {
    subscribe()
    batch()
    assertEquals(27, acceptedAssignments)
}

private fun SabSession.ack(kind: OperationKind, status: Int = 1) {
    val write = op(kind)
    completed(write)
    reply(ReplyChannel.CONTROL, write.payload!!.copyOf(2) + status.toByte())
}

private fun SabSession.running() {
    ready()
    ack(REQUEST_MODE)
    notify(9)
    ack(WRITE_PAGE, 0)
    assertEquals("Test A", confirmedPage)
}

class SessionContractTest {
    @Test fun onlyVolumeUsesHidAndNotificationsCarrySabIds() {
        // Literal CB650R wire values: a change in FunctionId must not also change the oracle.
        // The HID usage in an assignment is not the byte received on FunctionNotification.
        val expected = listOf(
            FunctionId.VOLUME_UP to byteArrayOf(1, 0, 1, 5, 1, 7, 0x80.toByte(), 0),
            FunctionId.VOLUME_DOWN to byteArrayOf(1, 0, 2, 6, 1, 7, 0x81.toByte(), 0),
            FunctionId.PREVIOUS to byteArrayOf(1, 0, 3, 1, 2),
            FunctionId.NEXT to byteArrayOf(1, 0, 4, 2, 2),
            FunctionId.BACK to byteArrayOf(1, 0, 5, 3, 2),
            FunctionId.SELECT to byteArrayOf(1, 0, 6, 4, 2),
            FunctionId.VOLUME_MUTE to byteArrayOf(1, 0, 7, 7, 2),
            FunctionId.MENU to byteArrayOf(1, 0, 8, 8, 2),
            FunctionId.MODE_SAB to byteArrayOf(1, 0, 9, 9, 2),
            FunctionId.MODE_HU to byteArrayOf(1, 0, 10, 10, 2)
        )
        val session = link()
        session.subscribe()
        for ((function, wire) in expected) {
            val write = session.op(WRITE_ASSIGNMENT)
            assertContentEquals(wire, write.payload, function.name)
            assertEquals(function, InputDecoder.decode(byteArrayOf(wire[3])))
            session.completed(write)
            session.reply(ReplyChannel.ASSIGNMENT, wire.copyOf(3) + byteArrayOf(1))
        }
        assertNull(InputDecoder.decode(byteArrayOf(0x80.toByte())))
        assertNull(InputDecoder.decode(byteArrayOf(0x81.toByte())))
    }

    @Test fun strictInput() {
        assertNull(InputDecoder.decode(null))
        assertNull(InputDecoder.decode(byteArrayOf()))
        for (code in 0..255) {
            assertEquals(FunctionId.fromValue(code), InputDecoder.decode(byteArrayOf(code.toByte())))
            assertNull(InputDecoder.decode(byteArrayOf(code.toByte(), 0)))
        }
    }

    @Test fun diagnosticNeverArmsOrReconnects() {
        val s = SabSession(true, 244, true)
        assertNull(s.pending)
        assertEquals(PressResult.IGNORED, s.notify(9))
        assertFalse(s.granted)
        s.linkLost()
        assertEquals(STOPPED, s.phase)
        assertNull(s.reconnected(244))
    }

    @Test fun setupIsOrderedAndFailClosed() {
        val s = link()
        val auth = s.op(AUTHENTICATE)
        s.completed(auth)
        s.notify(9)
        assertSame(auth, s.pending)
        s.authenticated(auth)
        s.operationFailed(auth)
        s.profileRead(s.op(READ_PROFILE), "0536", null, byteArrayOf())
        assertEquals(FAILED, s.phase)
        assertNull(s.pending)
        val other = link()
        other.authenticated(auth)
        assertEquals(AUTHENTICATING, other.phase)
        other.authenticated(other.op(AUTHENTICATE))
        other.profileRead(other.op(READ_PROFILE), "0536", null, byteArrayOf(7))
        other.completed(other.op(SUBSCRIBE_CONTROL))
        other.operationFailed(other.op(SUBSCRIBE_INPUT))
        assertEquals(SUBSCRIBE_INPUT, other.failure?.operation)
        assertNull(other.pending)
    }

    @Test fun assignmentMatchesChannelTypeAndBothIdBytes() {
        val s = link()
        s.subscribe()
        val first = s.op(WRITE_ASSIGNMENT)
        val reply = byteArrayOf(1, 0, 1, 1)
        s.reply(ReplyChannel.ASSIGNMENT, reply)
        assertSame(first, s.pending)
        first.payload!![0] = 123
        s.completed(first)
        val timer = s.deadline
        s.reply(ReplyChannel.CONTROL, reply)
        for (wrong in listOf(byteArrayOf(1, 0, 1), byteArrayOf(2, 0, 1, 1), byteArrayOf(1, 1, 1, 1)))
            s.reply(ReplyChannel.ASSIGNMENT, wrong)
        assertSame(timer, s.deadline)
        s.reply(ReplyChannel.ASSIGNMENT, reply)
        s.reply(ReplyChannel.ASSIGNMENT, reply)
        assertEquals(1, s.acceptedAssignments)
        assertEquals(2, s.op(WRITE_ASSIGNMENT).id)
    }

    @Test fun failedRecordFinishesBatchButBlocksMode() {
        for (rejected in listOf(true, false)) {
            val s = link()
            s.subscribe()
            s.batch(fault = if (rejected) 3 else 0, timeout = 21)
            assertEquals(if (rejected) 25 else 26, s.acceptedAssignments)
            val failure = assertNotNull(s.failure)
            assertEquals(if (rejected) SessionError.REJECTED else SessionError.MISSING_REPLY, failure.reason)
            assertEquals(if (rejected) 3 else 21, failure.requestId)
            if (rejected) assertEquals(4, failure.position)
            assertNull(s.pending)
            assertEquals(FAILED, s.phase)
        }
    }

    @Test fun writeLimitsAndBackpressure() {
        val tiny = link(limit = 7)
        tiny.subscribe()
        assertEquals(SessionError.WRITE_LIMIT, tiny.failure?.reason)
        val small = link(limit = 30)
        small.ready()
        small.ack(REQUEST_MODE)
        small.notify(9)
        assertEquals(WRITE_PAGE, small.failure?.operation)
        val stalled = link()
        stalled.ready()
        stalled.expire(5000)
        assertEquals(SessionError.OPERATION_TIMEOUT, stalled.failure?.reason)
    }

    @Test fun requestReceiptAloneDoesNotGrant() {
        val s = link()
        s.ready()
        s.ack(REQUEST_MODE)
        assertEquals(WAITING, s.phase)
        assertFalse(s.granted)
        assertEquals(PressResult.IGNORED, s.notify(2))
        assertEquals(PressResult.INVALID, s.input(byteArrayOf(9, 1)))
        assertEquals(PressResult.INVALID, s.mirror(FunctionId.MODE_SAB, null))
        assertEquals(PressResult.IGNORED, s.mirror(FunctionId.NEXT, null))
        assertEquals(0, s.inputCount)
        assertNull(s.pending)
        assertEquals(3000, s.prompt?.delayMillis)
        s.elapsed(s.prompt!!)
        assertEquals(GrantHint.AUTOMATIC, s.hint)
        s.expire(5000)
        s.ack(REQUEST_MODE)
        assertEquals(2000, s.prompt?.delayMillis)
        s.elapsed(s.prompt!!)
        assertEquals(GrantHint.STEERING_PAD, s.hint)
        s.expire(10000)
        assertEquals(GrantHint.RETRY_AVAILABLE, s.hint)
        assertNull(s.deadline)
        s.retry()
        val manual = s.op(REQUEST_MODE)
        s.retry()
        assertSame(manual, s.pending)
        s.ack(REQUEST_MODE)
        s.expire(10000)
        assertEquals(GrantHint.RETRY_AVAILABLE, s.hint)
        s.notify(9)
        s.retry()
        s.ack(WRITE_PAGE)
        assertNull(s.hint)
        assertEquals("Test A", s.confirmedPage)
    }

    @Test fun earlyGrantStillNeedsMatchingAck() {
        val s = link()
        s.ready()
        s.notify(9)
        assertFalse(s.granted)
        s.completed(s.op(REQUEST_MODE))
        s.notify(10)
        s.notify(9)
        assertTrue(s.granted)
        assertNull(s.pending)
        s.reply(ReplyChannel.CONTROL, byteArrayOf(10, 2, 1))
        s.reply(ReplyChannel.CONTROL, byteArrayOf(1, 1, 1))
        s.reply(ReplyChannel.CONTROL, byteArrayOf(10, 1))
        assertNull(s.pending)
        s.reply(ReplyChannel.CONTROL, byteArrayOf(10, 1, 0))
        assertEquals(2, s.op(WRITE_PAGE).id)
    }

    @Test fun earlyHondaEchoIsBoundedAndProfileSpecific() {
        for ((firmware, display) in listOf(null to 7, "10.01" to 8, "10.01" to 7)) {
            val s = link()
            s.subscribe(firmware, byteArrayOf(display.toByte()))
            s.batch()
            s.completed(s.op(REQUEST_MODE))
            repeat(3) { s.notify(10) }
            s.reply(ReplyChannel.CONTROL, byteArrayOf(10, 1, 1))
            if (firmware == "10.01" && display == 7) {
                val hint = s.prompt
                s.completed(s.op(REQUEST_MODE))
                s.notify(10)
                s.reply(ReplyChannel.CONTROL, byteArrayOf(10, 2, 1))
                assertSame(hint, s.prompt)
            }
            assertEquals(WAITING, s.phase)
            s.expire(5000)
            s.ack(REQUEST_MODE)
            s.expire(10000)
            s.notify(9)
            assertEquals(if (firmware == "10.01" && display == 7) 12 else 1, s.op(WRITE_PAGE).payload!![2].toInt())
        }
    }

    @Test fun cancellationBeforeSendAndStaleCallbacks() {
        for (manual in listOf(true, false)) {
            val s = link()
            s.ready()
            s.ack(REQUEST_MODE)
            val prompt = s.prompt!!
            s.expire(5000)
            if (manual) {
                s.ack(REQUEST_MODE)
                s.expire(10000)
                s.retry()
            }
            val stale = s.op(REQUEST_MODE)
            val deadline = s.deadline!!
            s.notify(9)
            val page = s.op(WRITE_PAGE)
            s.completed(stale)
            s.operationFailed(stale)
            s.elapsed(deadline)
            s.elapsed(prompt)
            assertSame(page, s.pending)
            assertNull(s.hint)
        }
    }

    @Test fun missingOrRejectedControlNeverProjects() {
        for (reply in listOf(false, true)) {
            val s = link()
            s.ready()
            s.completed(s.op(REQUEST_MODE))
            s.notify(9)
            if (reply) s.reply(ReplyChannel.CONTROL, byteArrayOf(10, 1, -2, 7)) else s.expire(2000)
            assertEquals(FAILED, s.phase)
            assertFalse(s.granted)
            assertNull(s.pending)
            if (reply) {
                assertEquals(254, s.failure?.status)
                assertEquals(7, s.failure?.position)
            } else assertEquals(SessionError.MISSING_REPLY, s.failure?.reason)
        }
    }

    @Test fun manualAndPageFailuresAreTerminal() {
        for (kind in listOf(REQUEST_MODE, WRITE_PAGE)) {
            for (reject in listOf(false, true)) {
                val s = link()
                s.ready()
                s.ack(REQUEST_MODE)
                if (kind == REQUEST_MODE) {
                    s.expire(5000)
                    s.ack(REQUEST_MODE)
                    s.expire(10000)
                    s.retry()
                } else s.notify(9)
                val op = s.op(kind)
                s.completed(op)
                if (reject) s.reply(ReplyChannel.CONTROL, op.payload!!.copyOf(2) + byteArrayOf(13, 4))
                else s.expire(2000)
                s.notify(9)
                s.retry()
                assertEquals(FAILED, s.phase)
                assertEquals(kind, s.failure?.operation)
                assertEquals(if (reject) SessionError.REJECTED else SessionError.MISSING_REPLY, s.failure?.reason)
                assertNull(s.pending)
                assertNull(s.hint)
                assertFalse(s.granted)
            }
        }
    }

    @Test fun grantRevokedBeforeModeReceiptStaysRevoked() {
        val s = link()
        s.ready()
        s.completed(s.op(REQUEST_MODE))
        val old = s.deadline!!
        s.notify(9)
        s.notify(10)
        s.reply(ReplyChannel.CONTROL, byteArrayOf(10, 1, 1))
        s.elapsed(old)
        assertEquals(HONDA_MENU, s.phase)
        assertNull(s.pending)
        assertFalse(s.granted)
        s.notify(9)
        s.ack(WRITE_PAGE)
        assertEquals("Test A", s.confirmedPage)
    }

    @Test fun lossBeforeAckRetiresOldCallbacks() {
        val s = link()
        s.ready()
        s.ack(REQUEST_MODE)
        val oldPrompt = s.prompt!!
        s.expire(5000)
        val oldWrite = s.op(REQUEST_MODE)
        s.completed(oldWrite)
        val oldTimer = s.deadline!!
        s.linkLost()
        val fresh = assertNotNull(s.reconnected(244))
        fresh.ready()
        assertEquals(3, fresh.op(REQUEST_MODE).id)
        fresh.completed(fresh.op(REQUEST_MODE))
        for (session in listOf(s, fresh)) {
            session.elapsed(oldTimer)
            session.elapsed(oldPrompt)
            session.completed(oldWrite)
            session.reply(ReplyChannel.CONTROL, byteArrayOf(10, 2, 1))
        }
        s.notify(9)
        assertEquals(LOST, s.phase)
        assertNull(s.pending)
        assertEquals(REQUESTING, fresh.phase)
        assertNull(fresh.hint)
        assertFalse(fresh.granted)
        fresh.reply(ReplyChannel.CONTROL, byteArrayOf(10, 3, 1))
        assertEquals(WAITING, fresh.phase)
    }

    @Test fun allButtonsUseSamePathAndBusyPressDoesNotReplay() {
        val s = link()
        s.running()
        for (code in 1..8) {
            val key = FunctionId.fromValue(code)!!
            for (mirror in listOf(false, true)) {
                assertEquals(PressResult.DELIVERED, if (mirror) s.mirror(key, s.confirmation) else s.notify(code))
                assertEquals(key, s.lastButton)
                if (code <= 2) {
                    assertEquals(PressResult.BUSY, s.notify(2))
                    val page = s.op(WRITE_PAGE)
                    s.completed(page)
                    assertEquals(PressResult.BUSY, s.mirror(FunctionId.PREVIOUS, s.confirmation))
                    s.reply(ReplyChannel.CONTROL, byteArrayOf(1, page.id.toByte(), 1))
                }
                assertNull(s.pending)
            }
        }
        assertEquals(24, s.inputCount)
        assertEquals("Test A", s.confirmedPage)
    }

    @Test fun delayedMirrorPressCannotActOnAnotherPageOrLink() {
        val s = link()
        s.running()
        val first = assertNotNull(s.confirmation)
        repeat(2) {
            s.notify(2)
            s.ack(WRITE_PAGE)
            assertEquals(PressResult.IGNORED, s.mirror(FunctionId.NEXT, first))
            assertNull(s.pending)
        }
        assertEquals(first.title, s.confirmedPage)
        val current = s.confirmation
        s.linkLost()
        val next = assertNotNull(s.reconnected(244))
        next.running()
        assertEquals(PressResult.IGNORED, next.mirror(FunctionId.NEXT, current))
        assertEquals(0, next.inputCount)
    }

    @Test fun revokeDuringQueuedOrSentPageAndReenter() {
        for (sent in listOf(true, false)) {
            val s = link()
            s.running()
            s.notify(2)
            val page = s.op(WRITE_PAGE)
            if (sent) s.completed(page)
            val timer = s.deadline!!
            s.notify(10)
            s.retry()
            assertTrue(s.inHondaMenu)
            assertNull(s.pending)
            assertNull(s.confirmedPage)
            s.notify(9)
            s.notify(9)
            s.completed(page)
            s.elapsed(timer)
            s.completed(s.op(WRITE_PAGE))
            s.reply(ReplyChannel.CONTROL, byteArrayOf(1, 3, 12))
            s.reply(ReplyChannel.CONTROL, byteArrayOf(1, 4, 1))
            assertEquals("Test A", s.confirmedPage)
        }
    }

    @Test fun lossAndReconnectPreserveMenuOnly() {
        val old = link()
        old.running()
        old.notify(10)
        old.linkLost()
        val next = assertNotNull(old.reconnected(244))
        assertNull(old.reconnected(244))
        old.notify(9)
        next.ready()
        assertEquals(HONDA_MENU, next.phase)
        assertFalse(next.granted)
        assertNull(next.pending)
        next.notify(9)
        assertEquals(3, next.op(WRITE_PAGE).id)
        next.ack(WRITE_PAGE)
        next.linkLost()
        val third = assertNotNull(next.reconnected(244))
        third.ready()
        assertEquals(4, third.op(REQUEST_MODE).id)
        third.stop()
        third.linkLost()
        assertNull(third.reconnected(244))
    }

    @Test fun grantDuringReconnectMustSurviveThroughEndAssignment() {
        for (revoke in listOf(true, false)) {
            val s = link(menu = true)
            s.subscribe()
            s.notify(9)
            if (revoke) s.notify(10)
            s.batch()
            if (revoke) assertEquals(HONDA_MENU, s.phase) else s.ack(WRITE_PAGE)
        }
    }

    @Test fun notificationCanPrecedeSubscriptionCompletion() {
        for (outcome in listOf(RUNNING, HONDA_MENU, FAILED)) {
            val s = link(menu = true)
            s.authenticated(s.op(AUTHENTICATE))
            s.profileRead(s.op(READ_PROFILE), "0536", "10.01", byteArrayOf(7))
            s.completed(s.op(SUBSCRIBE_CONTROL))
            val subscription = s.op(SUBSCRIBE_INPUT)
            s.notify(9)
            assertSame(subscription, s.pending)
            if (outcome == FAILED) {
                s.operationFailed(subscription)
                assertFalse(s.granted)
                assertNull(s.pending)
            } else {
                s.completed(subscription)
                if (outcome == HONDA_MENU) s.notify(10)
                s.completed(s.op(SUBSCRIBE_ASSIGNMENT))
                s.batch()
                if (outcome == RUNNING) s.ack(WRITE_PAGE) else assertNull(s.pending)
            }
            assertEquals(outcome, s.phase)
        }
    }

    @Test fun rolloverAndStopInvalidateOutstandingTimers() {
        val s = link()
        s.running()
        repeat(520) {
            s.notify(2)
            assertEquals((it + 2) % 255 + 1, s.op(WRITE_PAGE).id)
            s.ack(WRITE_PAGE)
        }
        s.notify(2)
        val stale = s.pending!!
        val timer = s.deadline!!
        s.stop()
        s.elapsed(timer)
        s.completed(stale)
        s.notify(9)
        assertEquals(STOPPED, s.phase)
        assertNull(s.pending)
        assertFalse(s.granted)
    }
}

class CockpitSessionTest {
    private fun demo(): SabSession = SabSession.cockpitDemo(244).apply {
        ready()
        ack(REQUEST_MODE)
        assertNull(confirmation)
        notify(9)
        ack(WRITE_PAGE)
    }

    private val SabSession.page get() = assertNotNull(confirmation?.cockpit)

    private fun exercise(feature: DemoFeature): SabSession = demo().apply {
        assertTrue(configureCockpit(listOf(feature), emptyList(), emptyList()))
        ack(WRITE_PAGE)
        assertTrue(page.title.contains("Test"))
        notify(4)
        ack(WRITE_PAGE)
        assertTrue(page.header.contains("Test"))
    }

    @Test fun optionalExercisesAreInertByDefaultAndOnRealLinks() {
        val s = demo()
        assertEquals(4, s.page.count)
        for (feature in listOf(DemoFeature.GARAGE, DemoFeature.SOS_TEST)) {
            assertEquals(PressResult.IGNORED, s.openDemo(feature, s.confirmation))
        }
        assertNull(s.pending)
        assertNull(s.sosTest)
        val real = link().apply { running() }
        assertFalse(real.configureCockpit(DemoFeature.entries, emptyList(), emptyList()))
        assertFalse(real.advanceSosTest(SosTest(), 10))
        assertFalse(real.cancelSosTest(SosTest()))
        assertFalse(real.expireGarage(real.confirmation))
        assertNull(real.sosTest)
        assertNull(real.pending)
    }

    @Test fun garageApprovalRequiresMatchingAcknowledgedQuestionExactlyOnce() {
        val s = exercise(DemoFeature.GARAGE)
        val choose = s.confirmation
        assertEquals("Tor A", s.page.garageTarget)
        s.mirror(FunctionId.SELECT, choose)
        assertFalse(s.page.garageConfirming)
        assertEquals(PressResult.BUSY, s.mirror(FunctionId.SELECT, choose))
        val question = s.op(WRITE_PAGE)
        s.completed(question)
        assertEquals(PressResult.BUSY, s.notify(4))
        assertFalse(s.expireGarage(choose))
        s.reply(ReplyChannel.CONTROL, question.payload!!.copyOf(2) + 1.toByte())
        val approval = s.confirmation
        assertTrue(s.page.garageConfirming)
        assertEquals(0, s.page.garageCount)
        assertEquals(PressResult.IGNORED, s.mirror(FunctionId.SELECT, choose))
        assertEquals(PressResult.IGNORED, s.showPopup(approval))
        s.mirror(FunctionId.SELECT, approval)
        assertEquals(PressResult.BUSY, s.mirror(FunctionId.SELECT, approval))
        assertFalse(s.expireGarage(approval))
        s.ack(WRITE_PAGE)
        assertEquals(1, s.page.garageCount)
        assertFalse(s.page.garageConfirming)
        assertEquals(PressResult.IGNORED, s.mirror(FunctionId.SELECT, approval))
        assertNull(s.pending)
    }

    @Test fun garageHasItsOwnMonotonicDeadlineEvenWhenSwiftTimerIsLate() {
        val clock = TestTimeSource()
        val garage = DemoGarage(clock)
        assertTrue(garage.select())
        assertFalse(garage.select())
        garage.acknowledge()
        clock += 9999.milliseconds
        garage.acknowledge()
        clock += 1.milliseconds
        assertTrue(garage.select())
        assertEquals(0, garage.count)
        assertFalse(garage.confirming)
        assertTrue(garage.select())
        garage.acknowledge()
        clock += 9999.milliseconds
        garage.select()
        assertEquals(1, garage.count)
    }

    @Test fun garageCancelChangeTargetTimeoutAndHondaHandoffRetireApproval() {
        val s = exercise(DemoFeature.GARAGE)
        fun question(): PageConfirmation {
            s.notify(4)
            s.ack(WRITE_PAGE)
            assertTrue(s.page.garageConfirming)
            return assertNotNull(s.confirmation)
        }
        val first = question()
        s.notify(3)
        s.ack(WRITE_PAGE)
        assertTrue(s.page.opened)
        assertFalse(s.page.garageConfirming)
        val second = question()
        assertFalse(s.expireGarage(first))
        s.notify(2)
        s.ack(WRITE_PAGE)
        assertEquals("Tor B", s.page.garageTarget)
        assertFalse(s.page.garageConfirming)
        val third = question()
        assertFalse(s.expireGarage(second))
        assertTrue(s.expireGarage(third))
        s.ack(WRITE_PAGE)
        assertFalse(s.page.garageConfirming)
        assertFalse(s.expireGarage(third))
        val fourth = question()
        s.notify(10)
        s.notify(9)
        s.ack(WRITE_PAGE)
        assertFalse(s.page.garageConfirming)
        assertEquals("Tor B", s.page.garageTarget)
        for (stale in listOf(first, second, third, fourth)) {
            assertEquals(PressResult.IGNORED, s.mirror(FunctionId.SELECT, stale))
        }
        assertEquals(0, s.page.garageCount)
        assertNull(s.pending)
    }

    @Test fun garageDoesNotRestoreConfirmationOnReconnectOrReenable() {
        val s = exercise(DemoFeature.GARAGE)
        s.notify(4)
        s.ack(WRITE_PAGE)
        val page = s.confirmation
        s.linkLost()
        val link = assertNotNull(s.reconnected(244))
        link.ready()
        link.ack(REQUEST_MODE)
        link.notify(9)
        link.ack(WRITE_PAGE)
        assertFalse(link.page.garageConfirming)
        assertEquals(PressResult.IGNORED, link.mirror(FunctionId.SELECT, page))
        link.notify(4)
        link.configureCockpit(listOf(DemoFeature.WEATHER), emptyList(), emptyList())
        link.ack(WRITE_PAGE)
        link.ack(WRITE_PAGE)
        link.configureCockpit(listOf(DemoFeature.GARAGE), emptyList(), emptyList())
        link.ack(WRITE_PAGE)
        assertFalse(link.page.garageConfirming)
        assertEquals(0, link.page.garageCount)
    }

    @Test fun sosStartsManuallyAndExpiresOnceWithoutReplayingOldTicks() {
        val s = exercise(DemoFeature.SOS_TEST)
        val idle = s.confirmation
        assertNull(s.sosTest)
        s.mirror(FunctionId.SELECT, idle)
        val token = assertNotNull(s.sosTest)
        assertEquals(10, token.secondsLeft)
        s.ack(WRITE_PAGE)
        assertEquals(PressResult.IGNORED, s.mirror(FunctionId.SELECT, idle))
        assertEquals(PressResult.IGNORED, s.showPopup(s.confirmation))
        s.notify(4)
        assertSame(token, s.sosTest)
        assertNull(s.pending)
        assertFalse(s.advanceSosTest(token, -1))
        assertFalse(s.advanceSosTest(token, 0))
        assertTrue(s.advanceSosTest(token, 3))
        assertFalse(s.advanceSosTest(token, 3))
        assertFalse(s.advanceSosTest(token, 1))
        assertEquals(7, token.secondsLeft)
        val tick = s.op(WRITE_PAGE)
        assertTrue(s.advanceSosTest(token, 6))
        assertTrue(s.advanceSosTest(token, Int.MAX_VALUE))
        assertNull(s.sosTest)
        assertSame(tick, s.pending)
        s.ack(WRITE_PAGE)
        s.ack(WRITE_PAGE)
        assertEquals(0, token.secondsLeft)
        assertEquals("Test beendet", s.page.title)
        assertEquals("Kein Versand", s.page.detail)
        assertFalse(s.advanceSosTest(token, 12))
        assertNull(s.pending)
        s.notify(4)
        val next = assertNotNull(s.sosTest)
        assertNotSame(next, token)
        assertFalse(s.cancelSosTest(token))
        assertFalse(s.advanceSosTest(token, 10))
        assertEquals(10, next.secondsLeft)
    }

    @Test fun sosBackAndPhoneCanCancelDuringDisplayUpdate() {
        val s = exercise(DemoFeature.SOS_TEST)
        s.notify(4)
        val first = assertNotNull(s.sosTest)
        s.ack(WRITE_PAGE)
        s.advanceSosTest(first, 1)
        assertEquals(PressResult.DELIVERED, s.mirror(FunctionId.BACK, s.confirmation))
        assertNull(s.sosTest)
        assertFalse(s.advanceSosTest(first, 2))
        s.ack(WRITE_PAGE)
        s.ack(WRITE_PAGE)
        assertEquals("Test abgebrochen", s.page.title)
        s.notify(4)
        val next = assertNotNull(s.sosTest)
        assertTrue(s.cancelSosTest(next))
        assertFalse(s.cancelSosTest(next))
        s.ack(WRITE_PAGE)
        s.ack(WRITE_PAGE)
        assertEquals("Test abgebrochen", s.page.title)
        assertNull(s.sosTest)
        assertNull(s.pending)
    }

    @Test fun sosClockAndCancellationStayAvailableWithNoDisplayOrLink() {
        val s = exercise(DemoFeature.SOS_TEST)
        s.notify(4)
        val first = assertNotNull(s.sosTest)
        s.notify(10)
        assertTrue(s.advanceSosTest(first, 2))
        assertEquals(8, first.secondsLeft)
        assertNull(s.pending)
        assertTrue(s.cancelSosTest(first))
        assertNull(s.pending)
        s.notify(9)
        s.ack(WRITE_PAGE)
        assertEquals("Test abgebrochen", s.page.title)
        s.notify(4)
        val next = assertNotNull(s.sosTest)
        s.linkLost()
        assertTrue(s.advanceSosTest(next, 1))
        assertTrue(s.cancelSosTest(next))
        assertNull(s.pending)
        assertNull(s.sosTest)
    }

    @Test fun sosReconnectTransfersOnlyCurrentCountdownAndStopRetiresIt() {
        val s = exercise(DemoFeature.SOS_TEST)
        s.notify(4)
        s.ack(WRITE_PAGE)
        val active = assertNotNull(s.sosTest)
        s.linkLost()
        val next = assertNotNull(s.reconnected(244))
        assertSame(active, next.sosTest)
        s.stop()
        assertFalse(s.cancelSosTest(active))
        assertTrue(next.advanceSosTest(active, 5))
        next.ready()
        next.ack(REQUEST_MODE)
        next.notify(9)
        next.ack(WRITE_PAGE)
        assertEquals("Test · 5 s", next.page.title)
        next.stop()
        assertNull(next.sosTest)
        assertFalse(next.advanceSosTest(active, 10))
        assertNull(next.pending)
    }

    @Test fun hidingTheExerciseCancelsCountdownAndAvoidsUnrelatedWrites() {
        val s = exercise(DemoFeature.SOS_TEST)
        s.configureCockpit(listOf(DemoFeature.SOS_TEST, DemoFeature.WEATHER), emptyList(), emptyList())
        s.notify(4)
        s.ack(WRITE_PAGE)
        val token = assertNotNull(s.sosTest)
        s.openDemo(DemoFeature.WEATHER, s.confirmation)
        s.ack(WRITE_PAGE)
        val weather = s.confirmation
        assertTrue(s.advanceSosTest(token, 3))
        assertSame(weather, s.confirmation)
        assertNull(s.pending)
        s.configureCockpit(listOf(DemoFeature.WEATHER), emptyList(), emptyList())
        assertNull(s.sosTest)
        assertFalse(s.advanceSosTest(token, 10))
        assertNull(s.pending)
    }

    @Test fun onlyAcknowledgedFramesReachTheMirror() {
        val s = demo()
        val weather = s.confirmation
        assertEquals("Wetter", s.page.title)
        assertEquals(PressResult.DELIVERED, s.mirror(FunctionId.SELECT, weather))
        val write = s.op(WRITE_PAGE)
        assertEquals("Wetter", s.page.title)
        assertEquals(PressResult.BUSY, s.mirror(FunctionId.NEXT, weather))
        s.completed(write)
        assertEquals("19 °C", s.sentPage)
        assertSame(weather, s.confirmation)
        s.reply(ReplyChannel.CONTROL, byteArrayOf(1, write.id.toByte(), 1))
        assertEquals("19 °C", s.page.title)
        assertEquals(PressResult.IGNORED, s.mirror(FunctionId.NEXT, weather))
        s.notify(4)
        assertNotNull(s.page.announcement)
        assertNull(s.pending)
        s.notify(2)
        assertEquals(4, s.page.volume)
        assertNull(s.pending)
        assertEquals(PressResult.DELIVERED, s.stepSample(true, s.confirmation))
        s.ack(WRITE_PAGE)
        assertNull(s.page.announcement)
        assertEquals("21 °C", s.page.title)
    }

    @Test fun allFeaturesEmitMenuAndLivePackets() {
        val s = demo()
        fun press(button: Int, type: Int) {
            s.notify(button)
            val packet = s.op(WRITE_PAGE).payload!!
            val body = 5 + packet[3].toInt()
            assertEquals(type, packet[body].toInt())
            s.ack(WRITE_PAGE)
            val text = packet.decodeToString()
            assertTrue(text.contains(s.page.title) && text.contains(s.page.detail))
        }
        press(2, 1)
        assertEquals("Navigation", s.page.title)
        press(4, 2)
        assertEquals("350 m", s.page.title)
        s.stepSample(true, s.confirmation)
        s.ack(WRITE_PAGE)
        assertEquals("1,2 km", s.page.title)
        press(3, 1)
        press(2, 1)
        press(4, 2)
        press(3, 2)
        assertTrue(s.page.playing)
        press(4, 2)
        assertEquals("Fernlicht", s.page.title)
        assertTrue(s.page.playing)
        s.notify(1)
        assertEquals(6, s.page.volume)
        assertNull(s.pending)
        press(8, 1)
        press(2, 1)
        assertEquals(DemoFeature.VOLUME, s.page.feature)
        press(4, 2)
        assertEquals("60 %", s.page.title)
        press(4, 2)
        assertEquals("Stumm", s.page.detail)
        press(7, 2)
        assertEquals("60 %", s.page.title)
        press(2, 2)
        assertEquals("50 %", s.page.title)
        press(3, 1)
        press(2, 1)
        assertEquals(DemoFeature.WEATHER, s.page.feature)
        press(1, 1)
        assertEquals(DemoFeature.VOLUME, s.page.feature)
    }

    @Test fun volumeIsLocalAndBounded() {
        val s = demo()
        repeat(15) { s.notify(5) }
        assertEquals(10, s.page.volume)
        s.notify(7)
        assertEquals(0, s.page.volume)
        s.notify(7)
        assertEquals(10, s.page.volume)
        repeat(15) { s.notify(6) }
        assertEquals(0, s.page.volume)
        assertNull(s.pending)
    }

    @Test fun reentryAndReconnectPreserveDemoModeButRetireOldPages() {
        val s = demo()
        val token = s.confirmation
        s.notify(2)
        s.notify(10)
        assertNull(s.confirmation)
        s.notify(9)
        s.ack(WRITE_PAGE)
        assertEquals("Wetter", s.confirmedPage)
        s.linkLost()
        val fresh = assertNotNull(s.reconnected(244))
        fresh.ready()
        fresh.ack(REQUEST_MODE)
        fresh.notify(9)
        fresh.ack(WRITE_PAGE)
        assertEquals("Wetter", fresh.page.title)
        assertEquals(PressResult.IGNORED, fresh.mirror(FunctionId.SELECT, token))
    }

    @Test fun realAndDiagnosticSessionsRejectEveryDemoEntryPoint() {
        val foreign = demo().confirmation
        val real = link().apply { running() }
        for (s in listOf(real, SabSession(true, 244, false))) {
            assertFalse(s.configureCockpit(listOf(DemoFeature.MUSIC), emptyList(), emptyList()))
            for (page in listOf(s.confirmation, foreign, null)) {
                assertEquals(PressResult.IGNORED, s.openDemo(DemoFeature.MUSIC, page))
                assertEquals(PressResult.IGNORED, s.stepSample(true, page))
                assertEquals(PressResult.IGNORED, s.showPopup(page))
            }
            assertNull(s.pending)
            assertNull(s.confirmation?.cockpit)
            assertNull(s.confirmation?.popup)
        }
        real.notify(2)
        assertEquals(1, real.op(WRITE_PAGE).payload!![0].toInt())
        real.ack(WRITE_PAGE)
        assertEquals("Test B", real.confirmedPage)
    }

    @Test fun menuOrderFilteringAndMembershipRemainValid() {
        val s = SabSession.cockpitDemo(244)
        val menu = mutableListOf(DemoFeature.NAVIGATION, DemoFeature.WEATHER, DemoFeature.NAVIGATION)
        val sample = DemoSample("100 m", "Am Park rechts", "Rechts abbiegen.")
        val samples = mutableListOf(sample)
        assertTrue(s.configureCockpit(menu, emptyList(), samples))
        menu.clear()
        samples.clear()
        s.ready()
        s.ack(REQUEST_MODE)
        s.notify(9)
        s.ack(WRITE_PAGE)
        assertEquals(0, s.page.index)
        assertEquals(2, s.page.count)
        assertEquals("100 m", s.page.detail)
        assertEquals(PressResult.IGNORED, s.openDemo(DemoFeature.MUSIC, s.confirmation))
        assertFalse(s.configureCockpit(emptyList(), emptyList(), listOf(sample)))
        s.notify(1)
        s.ack(WRITE_PAGE)
        assertEquals(1, s.page.index)
        assertEquals("Wetter", s.page.title)
        assertEquals(PressResult.DELIVERED, s.openDemo(DemoFeature.NAVIGATION, s.confirmation))
        s.ack(WRITE_PAGE)
        assertEquals(1, s.page.count)
        assertEquals(PressResult.IGNORED, s.stepSample(true, s.confirmation))
        assertTrue(s.configureCockpit(listOf(DemoFeature.VOLUME), emptyList(), emptyList()))
        s.ack(WRITE_PAGE)
        assertFalse(s.page.opened)
        assertEquals(DemoFeature.VOLUME, s.page.feature)
        assertEquals(1, s.page.count)
        s.notify(2)
        assertNull(s.pending)
    }

    @Test fun liveValuesCoalesceAcrossQueueAndReceiptWithoutAdvancingIds() {
        val s = demo()
        fun update(degrees: Int) = s.configureCockpit(emptyList(),
            listOf(DemoSample("$degrees °C", "Heute", "$degrees Grad")), emptyList())
        val menu = s.confirmation
        s.notify(4)
        val first = s.op(WRITE_PAGE)
        assertTrue(update(10))
        assertSame(first, s.pending)
        assertEquals(PressResult.BUSY, s.openDemo(DemoFeature.NAVIGATION, menu))
        s.completed(first)
        assertTrue(update(11))
        assertTrue(update(12))
        assertSame(menu, s.confirmation)
        assertNull(s.pending)
        s.reply(ReplyChannel.CONTROL, byteArrayOf(1, first.id.toByte(), 1))
        assertEquals("19 °C", s.page.title)
        val last = s.op(WRITE_PAGE)
        assertEquals(first.id + 1, last.id)
        assertTrue(last.payload!!.decodeToString().contains("12 °C"))
        assertTrue(update(99))
        assertTrue(update(12))
        s.ack(WRITE_PAGE)
        assertNull(s.pending)
        assertEquals("12 °C", s.page.title)
        assertFalse(update(12))
        assertEquals(PressResult.IGNORED, s.showPopup(menu))
        assertEquals(PressResult.IGNORED, s.stepSample(false, menu))
        assertEquals(PressResult.IGNORED, s.openDemo(DemoFeature.MUSIC, menu))
        s.notify(4)
        assertEquals("12 Grad", s.page.announcement)
        val firstSpeech = s.confirmation
        s.notify(4)
        assertNotSame(firstSpeech, s.confirmation)
        assertEquals("12 Grad", s.page.announcement)
        assertNull(s.pending)
        s.notify(3)
        assertEquals(last.id + 1, s.op(WRITE_PAGE).id)
    }

    @Test fun sampleChangesRespectTftLimitsAndKeepFullSpeech() {
        val s = demo()
        val label = "ä".repeat(15)
        fun update(title: String) = s.configureCockpit(emptyList(), emptyList(),
            listOf(DemoSample(title, "Dorfstraße", "Ansage · $title"), DemoSample("", "Ziel", "Ankunft")))
        update(label + " 1")
        assertNull(s.pending)
        s.openDemo(DemoFeature.NAVIGATION, s.confirmation)
        s.ack(WRITE_PAGE)
        assertEquals(label, s.page.title)
        val revised = "a\u0308".repeat(15) + " 2"
        update(revised)
        assertNull(s.pending)
        s.notify(4)
        assertEquals("Ansage · $revised", s.page.announcement)
        s.stepSample(false, s.confirmation)
        s.ack(WRITE_PAGE)
        assertEquals("Ziel", s.page.title)
        assertEquals("", s.page.detail)
        assertEquals(1, s.page.index)
        s.configureCockpit(emptyList(), emptyList(), listOf(DemoSample("100 m", "Links", "Links")))
        s.ack(WRITE_PAGE)
        assertEquals(0, s.page.index)
        assertEquals("100 m", s.page.title)
    }

    @Test fun demoFramesCarryIconInItsSlotWithNoInventedTurn() {
        val s = demo()
        s.openDemo(DemoFeature.NAVIGATION, s.confirmation)
        fun checkIcon(expected: Int) {
            val packet = s.op(WRITE_PAGE).payload!!
            val body = 5 + packet[3].toInt()
            assertEquals(2, packet[body].toInt())
            assertEquals(expected, packet[body + 5].toInt())
            s.ack(WRITE_PAGE)
            assertEquals(expected, s.page.icon)
        }
        checkIcon(44)
        s.stepSample(true, s.confirmation)
        checkIcon(53)
        // Same text, different data source. Do not retain the old symbolic arrow.
        s.configureCockpit(emptyList(), emptyList(), listOf(DemoSample(s.page.title, s.page.detail, "")))
        checkIcon(2)
        assertTrue(s.configureCockpit(emptyList(), emptyList(), emptyList()))
        checkIcon(44)
    }

    @Test fun demoMenuShowsArrowsOnlyWithMultiplePages() {
        val s = demo()
        assertTrue(s.configureCockpit(listOf(DemoFeature.WEATHER), emptyList(), emptyList()))
        val packet = s.op(WRITE_PAGE).payload!!
        val body = 5 + packet[3].toInt()
        assertContentEquals(byteArrayOf(1, 1, 0, 0, 0, 2, 0, 90, 0), packet.copyOfRange(body, body + 9))
        s.ack(WRITE_PAGE)
        assertEquals(1, s.page.count)
        assertTrue(s.configureCockpit(listOf(DemoFeature.WEATHER, DemoFeature.NAVIGATION), emptyList(), emptyList()))
        val expanded = s.op(WRITE_PAGE).payload!!
        assertContentEquals(byteArrayOf(1, 1, 3, 0, 4, 0, 0, 2, 0, 90, 0), expanded.copyOfRange(body, body + 11))
    }

    @Test fun popupUsesMeasuredSlotAndNeverLeavesOrphanedTint() {
        assertEquals(listOf(0, 18, 85, 0), listOf(17, 18, 85, 86).map(::popupIcon))
        for (hint in DemoNotice.entries) {
            val raw = hint.encode(1, 12)
            assertEquals(hint.icon, raw[3].toInt())
            val offset = if (hint.icon == 0) 4 else 5
            assertEquals(hint.text.encodeToByteArray().size, raw[offset].toInt())
            assertEquals(hint.text, raw.copyOfRange(offset + 1, raw.lastIndex).decodeToString())
        }
        assertEquals(0, DemoNotice.RAIN.icon)
        assertEquals(44, DemoNotice.TURN.icon)
    }

    @Test fun onlyHigherPriorityHintsReplaceAndOnlyCurrentTimerDismisses() {
        val s = demo()
        val weather = s.confirmation
        assertEquals(PressResult.DELIVERED, s.showNotice(DemoNotice.REST, weather))
        assertEquals(PressResult.BUSY, s.showNotice(DemoNotice.REST, weather))
        assertNull(s.confirmation?.notice)
        s.ack(WRITE_POPUP)
        val rest = assertNotNull(s.confirmation)
        assertEquals(DemoNotice.REST, rest.notice)
        assertEquals(PressResult.DELIVERED, s.showNotice(DemoNotice.TURN, rest))
        assertFalse(s.expireNotice(rest))
        s.ack(WRITE_POPUP)
        val turn = assertNotNull(s.confirmation)
        assertFalse(s.expireNotice(rest))
        assertEquals(PressResult.IGNORED, s.showNotice(DemoNotice.RAIN, turn))
        assertEquals(PressResult.IGNORED, s.showNotice(DemoNotice.TURN, turn))
        assertTrue(s.expireNotice(turn))
        assertFalse(s.expireNotice(turn))
        assertSame(turn, s.confirmation)
        s.ack(DISMISS_POPUP)
        assertNull(s.confirmation?.popup)
        assertEquals("Wetter", s.confirmedPage)
        assertEquals(0, s.inputCount)
        assertEquals(PressResult.IGNORED, s.mirror(FunctionId.SELECT, turn))
    }

    @Test fun timedHintsDoNotCrossDisplayOrLinkBoundaries() {
        val s = demo()
        s.showNotice(DemoNotice.RAIN, s.confirmation)
        s.ack(WRITE_POPUP)
        val rain = s.confirmation
        s.notify(10)
        assertFalse(s.expireNotice(rain))
        s.notify(9)
        s.ack(WRITE_PAGE)
        assertNull(s.confirmation?.notice)
        s.showNotice(DemoNotice.TURN, s.confirmation)
        s.ack(WRITE_POPUP)
        val turn = s.confirmation
        s.linkLost()
        assertFalse(s.expireNotice(turn))
        val next = assertNotNull(s.reconnected(244))
        next.ready()
        next.ack(REQUEST_MODE)
        next.notify(9)
        next.ack(WRITE_PAGE)
        assertFalse(next.expireNotice(turn))
        assertNull(next.confirmation?.notice)
        val native = SabSession.standTest(244, false)
        native.ready()
        native.ack(REQUEST_MODE)
        native.notify(9)
        native.ack(WRITE_PAGE)
        assertEquals(PressResult.IGNORED, native.showNotice(DemoNotice.TURN, native.confirmation))
        assertNull(native.pending)
    }

    @Test fun popupRequiresCorrelatedReceiptsAndBlocksUnderlyingControls() {
        val s = demo()
        s.notify(4)
        s.ack(WRITE_PAGE)
        s.notify(4)
        assertNotNull(s.page.announcement)
        val old = s.confirmation
        assertEquals(PressResult.DELIVERED, s.showPopup(old))
        assertEquals(PressResult.BUSY, s.showPopup(old))
        val modal = s.op(WRITE_POPUP)
        val bytes = modal.payload!!
        assertEquals(2, bytes[0].toInt())
        s.completed(modal)
        val timer = s.deadline
        s.reply(ReplyChannel.ASSIGNMENT, bytes.copyOf(2) + 1.toByte())
        s.reply(ReplyChannel.CONTROL, byteArrayOf(1, modal.id.toByte(), 1))
        s.reply(ReplyChannel.CONTROL, byteArrayOf(2, (modal.id + 1).toByte(), 1))
        assertSame(timer, s.deadline)
        assertSame(old, s.confirmation)
        s.reply(ReplyChannel.CONTROL, bytes.copyOf(2) + 0.toByte())
        val popup = assertNotNull(s.confirmation)
        assertTrue(bytes.decodeToString().contains(assertNotNull(popup.popup)))
        assertNull(s.page.announcement)
        assertEquals(PressResult.IGNORED, s.mirror(FunctionId.SELECT, old))
        assertEquals(PressResult.IGNORED, s.showPopup(popup))
        assertEquals(PressResult.IGNORED, s.openDemo(DemoFeature.MUSIC, popup))
        assertEquals(PressResult.IGNORED, s.stepSample(false, popup))
        assertEquals(PressResult.IGNORED, s.notify(1))
        assertEquals(5, s.page.volume)
        assertNull(s.pending)
        assertEquals(PressResult.DELIVERED, s.mirror(FunctionId.SELECT, popup))
        val dismiss = s.op(DISMISS_POPUP)
        assertContentEquals(byteArrayOf(2, dismiss.id.toByte(), 0, 0, 0), dismiss.payload)
        s.completed(dismiss)
        s.reply(ReplyChannel.CONTROL, bytes.copyOf(2) + 1.toByte())
        assertSame(popup, s.confirmation)
        s.reply(ReplyChannel.CONTROL, dismiss.payload!!.copyOf(2) + 1.toByte())
        assertNull(s.confirmation?.popup)
        assertEquals("19 °C", s.confirmedPage)
        assertNull(s.pending)
        assertEquals(PressResult.IGNORED, s.mirror(FunctionId.BACK, popup))
        assertEquals(PressResult.IGNORED, s.mirror(FunctionId.BACK, old))
    }

    @Test fun modalDefersNewBaseFrameUntilDismissed() {
        val s = demo()
        s.showPopup(s.confirmation)
        s.configureCockpit(listOf(DemoFeature.NAVIGATION), emptyList(), emptyList())
        s.ack(WRITE_POPUP)
        s.configureCockpit(listOf(DemoFeature.MUSIC), emptyList(), emptyList())
        assertEquals("Wetter", s.confirmedPage)
        assertNull(s.pending)
        s.notify(8)
        s.configureCockpit(listOf(DemoFeature.VOLUME), emptyList(), emptyList())
        s.ack(DISMISS_POPUP)
        assertEquals("Wetter", s.confirmedPage)
        assertNull(s.confirmation?.popup)
        s.ack(WRITE_PAGE)
        assertEquals("Lautstärke", s.confirmedPage)
        assertNull(s.pending)
    }

    @Test fun rejectedPopupAndMissingDismissalFailClosed() {
        val show = demo()
        show.showPopup(show.confirmation)
        show.ack(WRITE_POPUP, 12)
        assertEquals(SessionError.REJECTED, show.failure?.reason)
        assertEquals(WRITE_POPUP, show.failure?.operation)
        assertNull(show.confirmation)
        assertFalse(show.granted)
        val hide = demo()
        hide.showPopup(hide.confirmation)
        hide.ack(WRITE_POPUP)
        hide.notify(3)
        hide.completed(hide.op(DISMISS_POPUP))
        hide.expire(2000)
        assertEquals(SessionError.MISSING_REPLY, hide.failure?.reason)
        assertEquals(DISMISS_POPUP, hide.failure?.operation)
        assertNull(hide.confirmation)
    }

    @Test fun hondaAndNewLinkRetainConfirmedPageButDiscardStaleOperations() {
        val s = demo()
        s.openDemo(DemoFeature.MUSIC, s.confirmation)
        s.ack(WRITE_PAGE)
        s.notify(3)
        s.ack(WRITE_PAGE)
        val song = s.confirmation
        s.notify(4)
        val stale = s.op(WRITE_PAGE)
        s.completed(stale)
        s.notify(10)
        assertEquals(PressResult.IGNORED, s.showPopup(song))
        s.notify(9)
        s.reply(ReplyChannel.CONTROL, stale.payload!!.copyOf(2) + 1.toByte())
        assertNull(s.confirmation)
        s.ack(WRITE_PAGE)
        assertEquals("Küstenstraße", s.page.title)
        assertTrue(s.page.playing)
        s.showPopup(s.confirmation)
        s.ack(WRITE_POPUP)
        s.notify(10)
        s.linkLost()
        val fresh = assertNotNull(s.reconnected(244))
        assertFalse(s.configureCockpit(listOf(DemoFeature.VOLUME), emptyList(), emptyList()))
        fresh.ready()
        assertEquals(HONDA_MENU, fresh.phase)
        fresh.notify(9)
        fresh.ack(WRITE_PAGE)
        assertEquals("Küstenstraße", fresh.page.title)
        assertNull(fresh.confirmation?.popup)
        assertTrue(fresh.page.playing)
        assertEquals(PressResult.IGNORED, fresh.mirror(FunctionId.BACK, song))
    }
}

class StandCockpitTest {
    @Test fun physicalMusicKeysRequireCurrentNonEmptyDetailAndNoWrite() {
        with(SabSession.standTestWithPages(244, false, listOf(StandItem.MUSIC, StandItem.WEATHER))) {
            ready()
            ack(REQUEST_MODE)
            notify(9)
            ack(WRITE_PAGE, 0)
            val menu = assertNotNull(confirmation)
            assertFalse(consumeMusicKey(byteArrayOf(4), menu))
            notify(4)
            ack(WRITE_PAGE, 0)
            assertFalse(consumeMusicKey(byteArrayOf(4), assertNotNull(confirmation)))
            updateStand(null, null, "Spotify Pause")
            ack(WRITE_PAGE, 0)
            val music = assertNotNull(confirmation)
            assertFalse(consumeMusicKey(byteArrayOf(4), menu))
            val before = inputCount
            for (i in 1..10) assertEquals(i in listOf(1, 2, 4), consumeMusicKey(byteArrayOf(i.toByte()), music))
            assertEquals(before + 3, inputCount)
            assertNull(pending)
            updateStand(null, null, "Spotify Wiedergabe")
            assertFalse(consumeMusicKey(byteArrayOf(2), music))
            ack(WRITE_PAGE, 0)
            assertFalse(consumeMusicKey(byteArrayOf(2), music))
            val fresh = assertNotNull(confirmation)
            notify(10)
            assertFalse(consumeMusicKey(byteArrayOf(2), fresh))
        }
    }
    @Test fun allPageOrdersCycleInBothDirections() {
        fun permutations(chosen: List<StandItem>) {
            if (chosen.isNotEmpty()) {
                val menu = StandCockpit(chosen)
                assertEquals(chosen.first().label, menu.snapshot().text)
                for (i in chosen.indices) {
                    assertEquals(chosen.size > 1, menu.press(FunctionId.NEXT))
                    assertEquals(chosen[(i + 1) % chosen.size].label, menu.snapshot().text)
                }
                assertTrue(menu.press(FunctionId.SELECT))
                for (i in chosen.indices.reversed()) {
                    assertEquals(chosen.size > 1, menu.press(FunctionId.PREVIOUS))
                    assertEquals(chosen[i].label, menu.snapshot().header)
                }
            }
            for (page in StandItem.entries) if (page !in chosen) permutations(chosen + page)
        }
        permutations(emptyList())
    }

    @Test fun singlePageRejectsCyclingAndHiddenValues() {
        val pages = mutableListOf(StandItem.MUSIC, StandItem.MUSIC)
        val menu = SabSession.standTestWithPages(244, false, pages)
        pages.clear()
        with(menu) {
            ready()
            ack(REQUEST_MODE)
            notify(9)
            ack(WRITE_PAGE, 0)
            assertEquals("Musik", confirmation?.stand?.text)
            assertEquals(PressResult.IGNORED, notify(2))
            assertNull(pending)
            notify(4)
            ack(WRITE_PAGE, 0)
            updateStand("Versteckt", "Versteckt", null)
            assertNull(pending)
            assertEquals("Kein Musiktitel", confirmation?.stand?.text)
            assertEquals(PressResult.IGNORED, notify(1))
            assertNull(pending)
            notify(3)
            ack(WRITE_PAGE, 0)
            assertEquals("Musik", confirmation?.stand?.text)
        }
        assertEquals("Navigation", StandCockpit(emptyList()).snapshot().text)
    }

    @Test fun customPagesSurviveReconnectAndRejectForeignReceipts() {
        val menu = SabSession.standTestWithPages(244, false, listOf(StandItem.MUSIC, StandItem.WEATHER))
        menu.ready()
        menu.ack(REQUEST_MODE)
        menu.notify(9)
        menu.ack(WRITE_PAGE, 0)
        val original = assertNotNull(menu.confirmation)
        assertEquals("Musik", original.stand?.text)
        menu.notify(2)
        menu.ack(WRITE_PAGE, 0)
        val weather = assertNotNull(menu.confirmation)
        assertEquals("Wetter", weather.stand?.text)
        menu.notify(2)
        val stale = menu.op(WRITE_PAGE)
        menu.completed(stale)
        menu.linkLost()
        val restored = assertNotNull(menu.reconnected(244))
        restored.ready()
        restored.ack(REQUEST_MODE)
        restored.notify(9)
        val fresh = restored.op(WRITE_PAGE)
        restored.completed(stale)
        assertSame(fresh, restored.pending)
        restored.ack(WRITE_PAGE, 0)
        assertEquals("Wetter", restored.confirmation?.stand?.text)
        assertEquals(PressResult.IGNORED, restored.mirror(FunctionId.SELECT, weather))
        restored.notify(2)
        restored.ack(WRITE_PAGE, 0)
        assertEquals("Musik", restored.confirmation?.stand?.text)
        assertEquals(PressResult.IGNORED, restored.mirror(FunctionId.SELECT, original))
        assertNull(restored.pending)
    }

    @Test fun noContentBeforeGrantAndReceipt() = with(SabSession.standTest(244, false)) {
        assertTrue(updateStand("Geheim", null, null))
        ready()
        ack(REQUEST_MODE)
        assertNull(pending)
        assertNull(confirmation)
        assertEquals(PressResult.IGNORED, notify(4))
        notify(9)
        assertEquals(PressResult.BUSY, notify(4))
        ack(WRITE_PAGE, 0)
        val menu = assertNotNull(confirmation)
        assertNull(menu.cockpit)
        assertEquals("Navigation", menu.stand?.text)
        assertEquals(PressResult.IGNORED, showPopup(menu))
        assertEquals(PressResult.DELIVERED, mirror(FunctionId.SELECT, menu))
        val write = op(WRITE_PAGE)
        assertContentEquals(
            DisplayEncoder.live(
                write.id, 12, DisplayText("Navigation", 0), 1,
                null, null, 1, null, DisplayText("Geheim", 0), null
            ), write.payload
        )
        ack(WRITE_PAGE, 0)
        assertEquals("Cockpit", confirmedPage)
        assertEquals("Cockpit", sentPage)
        assertEquals("Geheim", confirmation?.stand?.text)
        assertEquals(PressResult.IGNORED, mirror(FunctionId.BACK, menu))
        assertFalse(configureCockpit(emptyList(), emptyList(), emptyList()))
        assertFalse(link().updateStand("A", "B", "C"))
    }

    @Test fun unsentFrameOnlyUsesLatestValues() = with(SabSession.standTest(244, false)) {
        ready()
        ack(REQUEST_MODE)
        notify(9)
        ack(WRITE_PAGE, 0)
        updateStand("Veraltet", null, null)
        notify(4)
        val old = op(WRITE_PAGE)
        updateStand("Aktuell", null, null)
        refreshUnsentStand(old)
        val fresh = op(WRITE_PAGE)
        assertNotSame(old, fresh)
        completed(old)
        assertSame(fresh, pending)
        ack(WRITE_PAGE, 0)
        assertEquals("Aktuell", confirmation?.stand?.text)
        updateStand("Unwichtig", null, null)
        val held = op(WRITE_PAGE)
        updateStand("Aktuell", null, null)
        refreshUnsentStand(held)
        assertNull(pending)
        assertNull(deadline)
    }

    @Test fun discardStaleInputsAndWrites() = with(SabSession.standTest(244, false)) {
        ready()
        ack(REQUEST_MODE)
        notify(9)
        ack(WRITE_PAGE, 0)
        val menu = assertNotNull(confirmation)
        notify(2)
        val old = op(WRITE_PAGE)
        completed(old)
        notify(10)
        assertNull(confirmation)
        updateStand(null, "Warm", null)
        assertNull(pending)
        notify(9)
        completed(op(WRITE_PAGE))
        reply(ReplyChannel.CONTROL, old.payload!!.copyOf(2) + 0.toByte())
        assertNull(confirmation)
        expire(2000)
        assertEquals(FAILED, phase)
        assertEquals(PressResult.IGNORED, mirror(FunctionId.NEXT, menu))
    }

    @Test fun pagesReconnectAndDataBounds() = with(SabSession.standTest(244, false)) {
        ready()
        ack(REQUEST_MODE)
        notify(9)
        ack(WRITE_PAGE, 0)
        updateStand("x".repeat(31), "12 C", "y".repeat(30))
        assertNull(pending)
        notify(4)
        ack(WRITE_PAGE, 0)
        assertEquals("Keine aktive Route", confirmation?.stand?.text)
        notify(1)
        ack(WRITE_PAGE, 0)
        assertEquals("y".repeat(30), confirmation?.stand?.text)
        updateStand(null, "12 C", "bad\nline")
        updateStand(null, "12 C", "aktuell")
        ack(WRITE_PAGE, 0)
        assertEquals("Kein Musiktitel", confirmation?.stand?.text)
        ack(WRITE_PAGE, 0)
        assertEquals("aktuell", confirmation?.stand?.text)
        notify(1)
        ack(WRITE_PAGE, 0)
        assertEquals("12 C", confirmation?.stand?.text)
        val old = assertNotNull(confirmation)
        notify(3)
        linkLost()
        val second = assertNotNull(reconnected(244))
        stop()
        second.ready()
        second.ack(REQUEST_MODE)
        assertNull(second.pending)
        second.notify(9)
        second.ack(WRITE_PAGE, 0)
        assertEquals("Kein Wetterwert", second.confirmation?.stand?.text)
        assertEquals(PressResult.IGNORED, second.mirror(FunctionId.SELECT, old))
        second.notify(8)
        second.ack(WRITE_PAGE, 0)
        assertEquals("Wetter", second.confirmation?.stand?.text)
    }
}

/** Pure event sequences. No sleeps, radio or platform scheduler. */
class SessionLifecycleStressTest {
    private fun SessionOperation.receipt() = payload!!.copyOf(2) + 0.toByte()

    @Test fun ignitionCyclesRetireCommandsClocksAndMirrorAcrossIdWraps() {
        var current = link()
        var lastId = 0
        var wraps = 0
        fun next(kind: OperationKind): SessionOperation {
            val command = current.op(kind)
            if (lastId == 255) wraps++
            assertEquals(lastId % 255 + 1, command.id)
            lastId = command.id
            return command
        }
        repeat(512) { cycle ->
            val owner = current
            with(owner) {
                ready()
                val request = next(REQUEST_MODE)
                completed(request)
                if (cycle % 2 == 0) notify(9)
                assertNull(pending)
                assertNull(confirmation)
                reply(ReplyChannel.CONTROL, request.receipt())
                if (cycle % 2 != 0) {
                    assertEquals(WAITING, phase)
                    assertFalse(granted)
                    notify(9)
                }
                next(WRITE_PAGE)
                ack(WRITE_PAGE, 0)
                val page = assertNotNull(confirmation)
                assertEquals("Test A", page.title)
                assertEquals(PressResult.DELIVERED, mirror(FunctionId.NEXT, page))
                val interrupted = next(WRITE_PAGE)
                if (cycle % 2 == 0) completed(interrupted)
                val stale = assertNotNull(deadline)
                linkLost()
                assertFalse(granted)
                assertNull(confirmation)
                current = assertNotNull(reconnected(244))
                assertNull(reconnected(244))
                val auth = current.op(AUTHENTICATE)
                completed(interrupted)
                reply(ReplyChannel.CONTROL, interrupted.receipt())
                elapsed(stale)
                assertEquals(LOST, phase)
                current.completed(interrupted)
                current.operationFailed(interrupted)
                current.elapsed(stale)
                current.reply(ReplyChannel.CONTROL, interrupted.receipt())
                assertSame(auth, current.pending)
                assertFalse(current.granted)
                assertEquals(PressResult.IGNORED, current.mirror(FunctionId.NEXT, page))
            }
        }
        assertEquals(6, wraps)
        current.stop()
    }

    @Test fun hondaMenuCyclesRequireFreshGrantsAndRejectPriorReceipts() = with(link()) {
        running()
        repeat(256) {
            val page = assertNotNull(confirmation)
            notify(2)
            val lost = op(WRITE_PAGE)
            completed(lost)
            val expired = assertNotNull(deadline)
            notify(10)
            assertEquals(HONDA_MENU, phase)
            assertNull(pending)
            assertEquals(PressResult.IGNORED, notify(2))
            notify(9)
            val fresh = op(WRITE_PAGE)
            completed(fresh)
            val active = assertNotNull(deadline)
            elapsed(expired)
            reply(ReplyChannel.CONTROL, lost.receipt())
            assertSame(active, deadline)
            assertNull(confirmation)
            reply(ReplyChannel.CONTROL, fresh.receipt())
            assertEquals("Test A", confirmedPage)
            assertEquals(PressResult.IGNORED, mirror(FunctionId.NEXT, page))
            assertNull(pending)
        }
    }

    @Test fun eachAssignmentTimeoutBlocksProjectionEvenAfterLateAck() {
        for (missing in 1..27) with(link()) {
            subscribe()
            for (record in 1..27) {
                val write = op(WRITE_ASSIGNMENT)
                completed(write)
                val receipt = write.payload!!.copyOf(3) + 1.toByte()
                if (record == missing) expire(300)
                reply(ReplyChannel.ASSIGNMENT, receipt)
            }
            completed(op(END_ASSIGNMENT))
            assertEquals(FAILED, phase)
            assertEquals(SessionError.MISSING_REPLY, failure?.reason)
            assertEquals(missing, failure?.requestId)
            assertEquals(26, acceptedAssignments)
            assertEquals(PressResult.IGNORED, notify(9))
            assertNull(pending)
        }
    }

    @Test fun sameTextCannotKeepMusicControlsAliveAfterSourceDisappears() {
        with(SabSession.standTestWithPages(244, false, listOf(StandItem.MUSIC))) {
            updateStand(null, null, "Kein Musiktitel")
            ready()
            ack(REQUEST_MODE)
            notify(9)
            ack(WRITE_PAGE, 0)
            notify(4)
            ack(WRITE_PAGE, 0)
            val track = assertNotNull(confirmation)
            assertTrue(consumeMusicKey(byteArrayOf(2), track))
            updateStand(null, null, null)
            assertFalse(consumeMusicKey(byteArrayOf(2), track))
            assertEquals(PressResult.IGNORED, mirror(FunctionId.BACK, track))
            val empty = assertNotNull(confirmation)
            assertEquals(false, empty.stand?.musicOpen)
            assertEquals(track.stand?.text, empty.stand?.text)
            assertNull(pending)
            updateStand(null, null, "Kein Musiktitel")
            assertFalse(consumeMusicKey(byteArrayOf(2), empty))
            assertTrue(consumeMusicKey(byteArrayOf(2), assertNotNull(confirmation)))
            assertNull(pending)
            // Drop the source while the identical detail is on its way to the TFT.
            notify(3)
            ack(WRITE_PAGE, 0)
            notify(4)
            val sent = op(WRITE_PAGE)
            completed(sent)
            updateStand(null, null, null)
            reply(ReplyChannel.CONTROL, sent.receipt())
            val latest = assertNotNull(confirmation)
            assertEquals(false, latest.stand?.musicOpen)
            assertFalse(consumeMusicKey(byteArrayOf(2), latest))
            assertNull(pending)
        }
    }
}
