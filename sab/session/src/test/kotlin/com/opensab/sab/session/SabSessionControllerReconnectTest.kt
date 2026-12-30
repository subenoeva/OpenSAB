package com.opensab.sab.session

import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.ble.BleTimeoutException
import com.opensab.sab.session.ble.BondFailedException
import com.opensab.sab.session.ble.DeviceBonder
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.ble.MockGattTransport
import com.opensab.sab.session.crypto.KeyValidationException
import com.opensab.sab.session.crypto.NoStoredKeyException
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.vehicle.KnownVehicle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/**
 * The retry [SabSessionController] owns. 2026-10-02 16:43: one ACL_CONNECTED, one attempt, `Could
 * not open a transport`, the service stopped and the motorcycle stayed linked for another 11 s with
 * nobody trying again; the rider had no session that day.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SabSessionControllerReconnectTest {

    private val linked = MutableStateFlow(true)
    private val presence = VehiclePresence { linked }
    private val links = ScriptedLinks()
    private val pipeline = RecordingPipeline()
    private val bonder = ScriptedBonder()
    private val idles = mutableListOf<Int>()

    private fun TestScope.controller(policy: ReconnectPolicy = ReconnectPolicy(listOf(2.seconds, 5.seconds))) =
        SabSessionController(
            bonder = bonder,
            links = links,
            pipeline = pipeline,
            participants = emptyList(),
            parent = backgroundScope.coroutineContext,
            stallThreshold = null,
            reconnect = policy,
            presence = presence,
            alertOngoing = { false }
        ).also { controller ->
            backgroundScope.launch { controller.idle.collect { idles += it } }
            runCurrent()
        }

    private fun SabSessionController.start(startId: Int = 1) =
        submit(SessionCommand.Start(MAC, SessionOrigin.RECEIVER, startId))

    @Test
    fun `a transport that cannot open is tried again while the vehicle stays linked`() = runTest {
        links.failures += UNREACHABLE
        val controller = controller()

        controller.start()
        runCurrent()

        assertEquals(ConnectionStep.WAITING_TO_RETRY, (controller.state.value as SabSessionState.Connecting).step)
        assertEquals("a pending retry keeps the service up", emptyList<Int>(), idles)
        assertEquals(1, links.calls)

        advanceTimeBy(1_999)
        runCurrent()
        assertEquals("not before its backoff", 1, links.calls)
        advanceTimeBy(2)
        runCurrent()

        assertEquals(2, links.calls)
        assertTrue(controller.state.value is SabSessionState.Connected)
    }

    @Test
    fun `the wait, the next try and the last failure are all of the attempt that was asked for`() = runTest {
        links.failures += listOf(UNREACHABLE, UNREACHABLE)
        val controller = controller(ReconnectPolicy(listOf(2.seconds)))
        val asked = SessionAttemptId("asked")

        controller.submit(SessionCommand.Start(MAC, SessionOrigin.SCANNER, 1, asked))
        runCurrent()
        assertEquals(SabSessionState.Connecting(ConnectionStep.WAITING_TO_RETRY, asked), controller.state.value)

        advanceTimeBy(2_001)
        runCurrent()
        assertTrue(controller.state.value is SabSessionState.Error)
        assertEquals(asked, controller.state.value.attempt)
    }

    @Test
    fun `a disconnect for an attempt ends its wait and nobody else's`() = runTest {
        links.failures += UNREACHABLE
        val controller = controller()
        val asked = SessionAttemptId("asked")
        controller.submit(SessionCommand.Start(MAC, SessionOrigin.SCANNER, 1, asked))
        runCurrent()

        controller.submit(SessionCommand.Disconnect(SessionOrigin.SCANNER, 2, confirmedFor = SessionAttemptId("another")))
        runCurrent()
        assertEquals(SabSessionState.Connecting(ConnectionStep.WAITING_TO_RETRY, asked), controller.state.value)

        controller.submit(SessionCommand.Disconnect(SessionOrigin.SCANNER, 3, confirmedFor = asked))
        runCurrent()
        assertEquals(SabSessionState.Disconnected, controller.state.value)
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("no retry was opened", 1, links.calls)
    }

    @Test
    fun `a failure with the vehicle no longer linked is final`() = runTest {
        links.failures += UNREACHABLE
        linked.value = false
        val controller = controller()

        controller.start(startId = 4)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        assertTrue(controller.state.value is SabSessionState.Error)
        assertEquals(1, links.calls)
        assertEquals(listOf(4), idles)
    }

    @Test
    fun `the attempts are bounded and the last failure is the one published`() = runTest {
        val last = BleTimeoutException("third")
        links.failures += listOf(UNREACHABLE, BleTimeoutException("second"), last)
        val controller = controller()

        controller.start(startId = 9)
        runCurrent()
        advanceTimeBy(2_001)
        runCurrent()
        assertEquals(2, links.calls)
        advanceTimeBy(4_998)
        runCurrent()
        assertEquals("the second wait is the longer one", 2, links.calls)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(3, links.calls)
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals("one attempt and two retries, then nothing", 3, links.calls)
        val state = controller.state.value
        assertTrue(state is SabSessionState.Error)
        assertSame(last, (state as SabSessionState.Error).cause.cause)
        assertEquals("idle only once it has given up", listOf(9), idles)
    }

    /** 2026-10-07 21:10:46: ACL_DISCONNECTED arrived 75 ms after the pipeline failed. */
    @Test
    fun `the vehicle leaving ends the wait at once`() = runTest {
        links.failures += UNREACHABLE
        val controller = controller()
        controller.start(startId = 2)
        runCurrent()

        advanceTimeBy(75)
        linked.value = false
        runCurrent()

        assertTrue(controller.state.value is SabSessionState.Error)
        assertEquals(listOf(2), idles)

        linked.value = true
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals("an abandoned retry never fires", 1, links.calls)
    }

    @Test
    fun `a disconnect ends the wait and nothing is tried afterwards`() = runTest {
        links.failures += UNREACHABLE
        val controller = controller()
        controller.start(startId = 1)
        runCurrent()

        controller.submit(SessionCommand.Disconnect(SessionOrigin.DASHBOARD, startId = 2))
        runCurrent()

        assertEquals(SabSessionState.Disconnected, controller.state.value)
        assertEquals(listOf(2), idles)

        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(1, links.calls)
        assertEquals(SabSessionState.Disconnected, controller.state.value)
    }

    /** A fresh ACL_CONNECTED is better evidence than a timer: it opens now, and only once. */
    @Test
    fun `a start during the wait opens at once and the timer opens nothing more`() = runTest {
        links.failures += UNREACHABLE
        val controller = controller()
        controller.start(startId = 1)
        runCurrent()

        controller.start(startId = 2)
        runCurrent()

        assertEquals(2, links.calls)
        assertTrue(controller.state.value is SabSessionState.Connected)

        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(2, links.calls)
        assertEquals("never two sessions at once", 1, pipeline.mostLiveAtOnce)
    }

    /** 2026-10-07 21:10:46: the link died mid-pipeline (`GATT refused the write ... status=201`). */
    @Test
    fun `a failed pipeline is retried only after its session has closed`() = runTest {
        pipeline.failures += IllegalStateException("GATT refused the write")
        val controller = controller()

        controller.start()
        runCurrent()
        assertEquals(ConnectionStep.WAITING_TO_RETRY, (controller.state.value as SabSessionState.Connecting).step)
        assertEquals(listOf("open #1", "close #1"), pipeline.events)

        advanceTimeBy(2_001)
        runCurrent()

        assertEquals(listOf("open #1", "close #1", "open #2"), pipeline.events)
        assertTrue(controller.state.value is SabSessionState.Connected)
        assertEquals(1, pipeline.mostLiveAtOnce)
    }

    /** The rider said no to the pairing dialog; asking again three times is not robustness. */
    @Test
    fun `a bond failure is not retried`() = runTest {
        bonder.failure = BondFailedException(MAC, reason = 3)
        val controller = controller()

        controller.start()
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        assertTrue(controller.state.value is SabSessionState.Error)
        assertEquals(1, bonder.calls)
        assertEquals(0, links.calls)
    }

    @Test
    fun `a link lost after connecting is not retried`() = runTest {
        val controller = controller()
        controller.start()
        runCurrent()

        pipeline.lastSession!!.requestClose(CloseReason.LINK_LOST)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(SabSessionState.Disconnected, controller.state.value)
        assertEquals(1, links.calls)
    }

    @Test
    fun `a new start gets the whole budget again`() = runTest {
        links.failures += listOf(UNREACHABLE, UNREACHABLE, UNREACHABLE, UNREACHABLE)
        val controller = controller()
        controller.start(startId = 1)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(3, links.calls)

        controller.start(startId = 2)
        runCurrent()
        advanceTimeBy(2_001)
        runCurrent()

        assertEquals(5, links.calls)
        assertTrue(controller.state.value is SabSessionState.Connected)
    }

    @Test
    fun `with no retries in the policy a failure is final`() = runTest {
        links.failures += UNREACHABLE
        val controller = controller(policy = ReconnectPolicy.NONE)

        controller.start(startId = 3)
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        assertTrue(controller.state.value is SabSessionState.Error)
        assertEquals(1, links.calls)
        assertEquals(listOf(3), idles)
    }

    /** A key this phone does not have will not be there in two seconds either. */
    @Test
    fun `a final failure is not retried`() = runTest {
        pipeline.failures += NoStoredKeyException()
        val controller = controller()

        controller.start()
        runCurrent()
        advanceTimeBy(60_000)
        runCurrent()

        assertEquals(1, links.calls)
        assertTrue(controller.state.value is SabSessionState.Error)
    }

    @Test
    fun `a rejected key is still retried`() = runTest {
        pipeline.failures += KeyValidationException(rejected = true)
        val controller = controller()

        controller.start()
        runCurrent()

        assertEquals(ConnectionStep.WAITING_TO_RETRY, (controller.state.value as SabSessionState.Connecting).step)
        assertNull("not final yet", controller.failure.value)
    }

    @Test
    fun `the final failure says whose it was, before the state does`() = runTest {
        val cause = NoStoredKeyException()
        pipeline.failures += cause
        val controller = controller()
        val seen = mutableListOf<Any>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.failure.collect { if (it != null) seen += it }
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.state.collect { if (it is SabSessionState.Error) seen += it }
        }

        controller.start()
        runCurrent()

        assertEquals(2, seen.size)
        val failure = seen[0] as SessionFailure
        val state = seen[1] as SabSessionState.Error
        assertEquals(MAC, failure.macAddress)
        assertEquals(SessionOrigin.RECEIVER, failure.origin)
        assertSame(cause, failure.cause)
        assertEquals(state.attempt, failure.attempt)
    }

    @Test
    fun `the vehicle leaving during the wait publishes the failure too`() = runTest {
        links.failures += UNREACHABLE
        val controller = controller()
        controller.start()
        runCurrent()

        linked.value = false
        runCurrent()

        val failure = controller.failure.value!!
        assertEquals(MAC, failure.macAddress)
        assertSame(UNREACHABLE, failure.cause.cause)
        assertEquals(controller.state.value.attempt, failure.attempt)
    }

    @Test
    fun `a new start, a connection and a dismissal each clear it`() = runTest {
        pipeline.failures += listOf(NoStoredKeyException(), NoStoredKeyException())
        val controller = controller()
        val seen = mutableListOf<Pair<Boolean, String>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.state.collect { seen += (controller.failure.value != null) to it::class.java.simpleName }
        }
        controller.start()
        runCurrent()
        assertTrue(controller.failure.value != null)

        controller.dismissFailure(controller.failure.value!!.attempt)
        assertNull("dismissed", controller.failure.value)

        controller.start(startId = 2)
        runCurrent()
        assertTrue("the second one failed as well", controller.failure.value != null)
        seen.clear()

        controller.start(startId = 3)
        runCurrent()

        assertEquals(listOf(false to "Connecting", false to "Connected"), seen)
        assertNull(controller.failure.value)
    }

    @Test
    fun `dismissing another attempt leaves it`() = runTest {
        pipeline.failures += NoStoredKeyException()
        val controller = controller()
        controller.start()
        runCurrent()
        val shown = controller.failure.value!!

        controller.dismissFailure(SessionAttemptId("another"))

        assertSame(shown, controller.failure.value)
    }

    @Test
    fun `a late dismissal does not take the next failure with it`() = runTest {
        pipeline.failures += listOf(NoStoredKeyException(), NoStoredKeyException())
        val controller = controller()
        controller.start(startId = 1)
        runCurrent()
        val first = controller.failure.value!!
        controller.start(startId = 2)
        runCurrent()
        val second = controller.failure.value!!
        assertTrue(first.attempt != second.attempt)

        controller.dismissFailure(first.attempt)

        assertSame(second, controller.failure.value)
    }

    @Test
    fun `a scan that joins the attempt owns its failure`() = runTest {
        pipeline.failures += NoStoredKeyException()
        val controller = controller()
        joinWhileBonding(controller, SessionAttemptId("scan"))

        val failure = controller.failure.value!!
        assertEquals(SessionOrigin.SCANNER, failure.origin)
        assertEquals(SessionAttemptId("scan"), failure.attempt)
    }

    @Test
    fun `a scan that joined still owns the failure after a retry`() = runTest {
        links.failures += UNREACHABLE
        pipeline.failures += NoStoredKeyException()
        val controller = controller()
        joinWhileBonding(controller, SessionAttemptId("scan"))
        assertNull(controller.failure.value)

        advanceTimeBy(2_001)
        runCurrent()

        val failure = controller.failure.value!!
        assertEquals(SessionOrigin.SCANNER, failure.origin)
        assertEquals(SessionAttemptId("scan"), failure.attempt)
        assertEquals("the session itself was opened by the receiver", SessionOrigin.RECEIVER, pipeline.lastSession!!.origin)
    }

    @Test
    fun `a start with no attempt of its own does not take the failure over`() = runTest {
        pipeline.failures += NoStoredKeyException()
        val controller = controller()
        joinWhileBonding(controller, attempt = null)

        val failure = controller.failure.value!!
        assertEquals(SessionOrigin.RECEIVER, failure.origin)
        assertEquals(SessionAttemptId("receiver"), failure.attempt)
    }

    /** RECEIVER starts, SCANNER asks for the same motorcycle while it bonds, and the bond goes through. */
    private fun TestScope.joinWhileBonding(controller: SabSessionController, attempt: SessionAttemptId?) {
        val gate = CompletableDeferred<Unit>()
        bonder.gate = gate
        controller.submit(SessionCommand.Start(MAC, SessionOrigin.RECEIVER, 1, SessionAttemptId("receiver")))
        runCurrent()
        controller.submit(SessionCommand.Start(MAC, SessionOrigin.SCANNER, 2, attempt))
        runCurrent()
        gate.complete(Unit)
        runCurrent()
    }

    @Test
    fun `a disconnect publishes no failure`() = runTest {
        links.failures += UNREACHABLE
        val controller = controller()
        controller.start(startId = 1)
        runCurrent()

        controller.submit(SessionCommand.Disconnect(SessionOrigin.DASHBOARD, startId = 2))
        runCurrent()

        assertEquals(SabSessionState.Disconnected, controller.state.value)
        assertNull(controller.failure.value)
    }

    private class ScriptedBonder : DeviceBonder {
        var failure: Throwable? = null
        var calls = 0
        var gate: CompletableDeferred<Unit>? = null
        override suspend fun ensureBonded(macAddress: String): Result<Unit> {
            calls++
            gate?.await()
            return failure?.let { Result.failure(it) } ?: Result.success(Unit)
        }
    }

    /** Fails with the queued failures, in order, then opens. */
    private class ScriptedLinks : LinkOpener {
        val failures = ArrayDeque<Throwable>()
        var calls = 0
        override suspend fun open(macAddress: String): Result<GattTransport> {
            calls++
            val failure = failures.removeFirstOrNull()
            return if (failure != null) Result.failure(failure) else Result.success(MockGattTransport().apply { connect() })
        }
    }

    private class RecordingPipeline : SessionPipeline {
        val failures = ArrayDeque<Throwable>()
        val events = mutableListOf<String>()
        var lastSession: SabSession? = null
        var mostLiveAtOnce = 0
        private var live = 0

        override suspend fun open(
            session: SabSession,
            transport: GattTransport,
            report: (ConnectionStep) -> Unit
        ): SabSessionState.Connected {
            lastSession = session
            events += "open #${session.id}"
            live++
            mostLiveAtOnce = maxOf(mostLiveAtOnce, live)
            session.onClose("transport") {
                live--
                events += "close #${session.id}"
            }
            report(ConnectionStep.NEGOTIATING_MTU)
            failures.removeFirstOrNull()?.let { throw it }
            return SabSessionState.Connected(vehicle = VEHICLE, session = SecuritySession(MAC, ByteArray(16)))
        }

        override fun announceOpened(session: SabSession) = Unit
        override fun announceClosing(session: SabSession) = Unit
    }

    private companion object {
        const val MAC = "02:00:00:00:00:AB"
        val UNREACHABLE = BleTimeoutException("Service discovery")
        val VEHICLE = KnownVehicle(
            macAddress = MAC,
            displayName = "Honda",
            vehicleInfo = VehicleInformation(
                vehicleType = 0x01,
                displayCapability = byteArrayOf(0x01, 0x02),
                switchType = SwitchType.TYPE_B,
                categoryId = 0x01,
                seriesCode = "0583",
                destinationId = DestinationId.EU
            )
        )
    }
}
