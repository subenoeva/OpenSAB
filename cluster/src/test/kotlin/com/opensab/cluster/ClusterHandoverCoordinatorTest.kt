package com.opensab.cluster

import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.CloseReason
import com.opensab.sab.session.LiveSessionLink
import com.opensab.sab.session.LiveSessionLinkHolder
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.ble.MockGattTransport
import com.opensab.sab.session.closeForTest
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.input.DefaultInputDispatcher
import com.opensab.sab.session.input.FakeInputDispatcher
import com.opensab.sab.session.input.InputDispatcher
import com.opensab.sab.session.input.SabModeWatchdog
import com.opensab.sab.session.markConnectedForTest
import com.opensab.sab.session.projection.DefaultControlPointGateway
import com.opensab.sab.session.vehicle.KnownVehicle
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.async
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ClusterHandoverCoordinatorTest {

    private fun createRig(): Rig {
        val linkHolder = LiveSessionLinkHolder()
        val gateway = DefaultControlPointGateway()
        val inputDispatcher = DefaultInputDispatcher(gateway)
        val requestIdGenerator = RequestIdGenerator()
        val watchdog = SabModeWatchdog(timeout = 100.milliseconds)
        val mirror = ProjectionMirror()
        val coordinator = DefaultClusterHandoverCoordinator(
            liveLinkHolder = linkHolder,
            inputDispatcher = inputDispatcher,
            requestIdGenerator = requestIdGenerator,
            sabModeWatchdog = watchdog,
            projectionMirror = mirror
        )
        return Rig(linkHolder, gateway, inputDispatcher, requestIdGenerator, watchdog, mirror, coordinator)
    }

    private data class Rig(
        val linkHolder: LiveSessionLinkHolder,
        val gateway: DefaultControlPointGateway,
        val inputDispatcher: DefaultInputDispatcher,
        val requestIdGenerator: RequestIdGenerator,
        val watchdog: SabModeWatchdog,
        val mirror: ProjectionMirror,
        val coordinator: ClusterHandoverCoordinator
    )

    private fun TestScope.createConnectedSession(transport: MockGattTransport): SabSession {
        val session = SabSession(
            id = 1L,
            macAddress = "AA:BB:CC:DD:EE:FF",
            origin = SessionOrigin.RECEIVER,
            parent = backgroundScope.coroutineContext,
            stallThreshold = null,
            onCloseRequested = { _, _ -> }
        )
        val vehicle = KnownVehicle(
            macAddress = "AA:BB:CC:DD:EE:FF",
            displayName = "Honda CB650R",
            vehicleInfo = VehicleInformation(
                vehicleType = 0x01,
                displayCapability = byteArrayOf(0x01, 0x02),
                switchType = SwitchType.TYPE_B,
                categoryId = 0x01,
                seriesCode = "0583",
                destinationId = DestinationId.EU
            )
        )
        session.markConnectedForTest(
            SabSessionState.Connected(
                vehicle = vehicle,
                session = SecuritySession("AA:BB:CC:DD:EE:FF", ByteArray(16))
            )
        )
        return session
    }

    private fun armAcknowledgeReceipt(transport: MockGattTransport) {
        transport.onCharacteristicWrite = { uuid, payload ->
            if (uuid == SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT) {
                val cmdId = payload[0].toInt() and 0xFF
                val reqId = payload[1].toInt() and 0xFF
                transport.emitNotification(
                    SabGattUuids.SERVICE_DATA_COMM,
                    SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT,
                    byteArrayOf(cmdId.toByte(), reqId.toByte(), 0x00)
                )
            }
        }
    }

    @Test
    fun failedWriteCannotReplaceGrantedPage() = runTest {
        val rig = createRig()
        val transport = MockGattTransport()
        rig.linkHolder.set(LiveSessionLink(createConnectedSession(transport), transport))
        rig.inputDispatcher.assumeSabMode()
        val page = MirrorPage(
            pageName = "RootMenu",
            title = "Weather",
            lines = emptyList(),
            accent = ColorId.ORANGE,
            actions = emptyList()
        )
        rig.mirror.publishPage(page, emptyList())
        val expected = rig.mirror.state.value
        assertTrue(rig.coordinator.requestClusterHandover().isFailure)
        assertEquals(expected, rig.mirror.state.value)
    }

    @Test
    fun replacedLinkCannotExpireNewRequest() = runTest {
        val rig = createRig()
        val transport = MockGattTransport()
        transport.connect()
        armAcknowledgeReceipt(transport)
        rig.gateway.start(transport, backgroundScope)
        rig.linkHolder.set(LiveSessionLink(createConnectedSession(transport), transport))
        rig.mirror.publishClusterOwnsScreen()
        rig.coordinator.requestClusterHandover().getOrThrow()
        rig.linkHolder.set(LiveSessionLink(createConnectedSession(transport), transport))
        rig.mirror.markHandoverRequested()
        advanceTimeBy(150.milliseconds)
        assertEquals(MirrorState.ClusterOwnsScreen(handoverPending = true), rig.mirror.state.value)
    }

    @Test
    fun closingSessionCancelsReceiptWait() = runTest {
        val rig = createRig()
        val transport = MockGattTransport()
        transport.connect()
        val session = createConnectedSession(transport)
        rig.linkHolder.set(LiveSessionLink(session, transport))
        rig.gateway.start(transport, backgroundScope)
        val waiting = async { rig.coordinator.requestClusterHandover() }
        runCurrent()
        session.closeForTest(CloseReason.DISCONNECT)
        runCurrent()
        assertTrue(waiting.isCancelled)
    }

    @Test
    fun `fails with IllegalStateException when no active session link exists`() = runTest {
        val rig = createRig()
        val result = rig.coordinator.requestClusterHandover()
        assertTrue("Must fail when link is null", result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun `fails with IllegalStateException when session is closed`() = runTest {
        val rig = createRig()
        val transport = MockGattTransport()
        val session = createConnectedSession(transport)
        session.closeForTest(CloseReason.DISCONNECT)
        rig.linkHolder.set(LiveSessionLink(session, transport))

        val result = rig.coordinator.requestClusterHandover()
        assertTrue("Must fail when session is closed", result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun `fails with IllegalStateException when session is not connected`() = runTest {
        val rig = createRig()
        val transport = MockGattTransport()
        val session = SabSession(
            id = 1L,
            macAddress = "AA:BB:CC:DD:EE:FF",
            origin = SessionOrigin.RECEIVER,
            parent = backgroundScope.coroutineContext,
            stallThreshold = null,
            onCloseRequested = { _, _ -> }
        )
        rig.linkHolder.set(LiveSessionLink(session, transport))

        val result = rig.coordinator.requestClusterHandover()
        assertTrue("Must fail when session has no connected state", result.isFailure)
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun `successful handover marks mirror and sets watchdog`() = runTest {
        val rig = createRig()
        rig.mirror.publishClusterOwnsScreen()
        val transport = MockGattTransport()
        transport.connect()
        armAcknowledgeReceipt(transport)
        val session = createConnectedSession(transport)
        val link = LiveSessionLink(session, transport)
        rig.linkHolder.set(link)
        rig.gateway.start(transport, backgroundScope)
        rig.inputDispatcher.startListening(transport, backgroundScope)

        val result = rig.coordinator.requestClusterHandover()
        assertTrue("Handover request should succeed", result.isSuccess)
        assertEquals(MirrorState.ClusterOwnsScreen(handoverPending = true), rig.mirror.state.value)
        assertNotNull("Watchdog job must be active", link.watchdogJob.get())

        // When the watchdog expires the button comes back, flagged so the dashboard can hint
        advanceTimeBy(150.milliseconds)
        runCurrent()
        assertEquals(
            MirrorState.ClusterOwnsScreen(handoverPending = false, grantOverdue = true),
            rig.mirror.state.value
        )
    }

    /**
     * The rider pressed "Take the screen" inside the opening window and the session then started
     * projecting on an assumed grant. The handover watchdog still finds no 0x09 when it fires, but
     * the mirror is no longer on the tachometer and must not be dragged back to it under an engine
     * that keeps writing.
     */
    @Test
    fun `the watchdog does not put the mirror on the tachometer while the grant is assumed`() = runTest {
        val rig = createRig()
        rig.mirror.publishClusterOwnsScreen()
        val transport = MockGattTransport()
        transport.connect()
        armAcknowledgeReceipt(transport)
        val session = createConnectedSession(transport)
        rig.linkHolder.set(LiveSessionLink(session, transport))
        rig.gateway.start(transport, backgroundScope)
        rig.inputDispatcher.startListening(transport, backgroundScope)
        rig.coordinator.requestClusterHandover()

        rig.inputDispatcher.assumeSabMode()
        val page = MirrorPage(
            pageName = "RootMenu",
            title = "Weather",
            lines = emptyList(),
            accent = ColorId.ORANGE,
            actions = emptyList()
        )
        rig.mirror.publishPage(page, emptyList())
        advanceTimeBy(150.milliseconds)
        runCurrent()

        assertEquals(MirrorState.Projecting(page = page, renderToken = 1L), rig.mirror.state.value)
    }

    /** Asks for the screen with a link that does [onWrite] with the request, and leaves the wait for the receipt behind. */
    private suspend fun TestScope.screenAfterAsking(onWrite: suspend (MockGattTransport, ByteArray) -> Unit): MirrorState {
        val rig = createRig()
        rig.mirror.publishClusterOwnsScreen()
        val transport = MockGattTransport()
        transport.connect()
        transport.onCharacteristicWrite = { uuid, payload ->
            if (uuid == SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT) onWrite(transport, payload)
        }
        rig.linkHolder.set(LiveSessionLink(createConnectedSession(transport), transport))
        rig.gateway.start(transport, backgroundScope)
        val asked = async { rig.coordinator.requestClusterHandover() }
        advanceTimeBy(2_100.milliseconds)
        runCurrent()
        assertTrue("The request must have failed by now", asked.isCompleted && asked.getCompleted().isFailure)
        val after = rig.mirror.state.value
        rig.mirror.markHandoverRequested()
        assertEquals("Asking again starts clean", MirrorState.ClusterOwnsScreen(handoverPending = true), rig.mirror.state.value)
        return after
    }

    @Test
    fun `only the cluster turning the request down reads as refused`() = runTest {
        val after = screenAfterAsking { transport, payload ->
            transport.emitNotification(
                SabGattUuids.SERVICE_DATA_COMM,
                SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT,
                byteArrayOf(payload[0], payload[1], 0x04)
            )
        }
        assertEquals(MirrorState.ClusterOwnsScreen(refused = true), after)
    }

    @Test
    fun `a request that could not be written reads as unanswered`() = runTest {
        assertEquals(
            MirrorState.ClusterOwnsScreen(unanswered = true),
            screenAfterAsking { _, _ -> throw IOException("write failed") }
        )
    }

    @Test
    fun `a request with no receipt reads as unanswered`() = runTest {
        assertEquals(MirrorState.ClusterOwnsScreen(unanswered = true), screenAfterAsking { _, _ -> })
    }

    @Test
    fun `closing session during handover triggers denied state via cleanup hook`() = runTest {
        val rig = createRig()
        rig.mirror.publishClusterOwnsScreen()
        val transport = MockGattTransport()
        transport.connect()
        armAcknowledgeReceipt(transport)
        val session = createConnectedSession(transport)
        val link = LiveSessionLink(session, transport)
        rig.linkHolder.set(link)
        rig.gateway.start(transport, backgroundScope)
        rig.inputDispatcher.startListening(transport, backgroundScope)

        val result = rig.coordinator.requestClusterHandover()
        assertTrue("Handover request should succeed", result.isSuccess)
        assertEquals(MirrorState.ClusterOwnsScreen(handoverPending = true), rig.mirror.state.value)

        session.closeForTest(CloseReason.DISCONNECT)
        runCurrent()
        assertEquals(MirrorState.ClusterOwnsScreen(handoverPending = false), rig.mirror.state.value)
    }

    @Test
    fun `a cancelled request propagates instead of reading as a denied handover`() = runTest {
        val mirror = ProjectionMirror()
        mirror.publishClusterOwnsScreen()
        val cancelled = object : InputDispatcher by FakeInputDispatcher() {
            override suspend fun requestSabMode(transport: GattTransport, requestId: Int): Result<Unit> =
                throw CancellationException("session closed mid-request")
        }
        val linkHolder = LiveSessionLinkHolder()
        val coordinator = DefaultClusterHandoverCoordinator(
            liveLinkHolder = linkHolder,
            inputDispatcher = cancelled,
            requestIdGenerator = RequestIdGenerator(),
            sabModeWatchdog = SabModeWatchdog(timeout = 100.milliseconds),
            projectionMirror = mirror
        )
        val transport = MockGattTransport()
        linkHolder.set(LiveSessionLink(createConnectedSession(transport), transport))

        try {
            coordinator.requestClusterHandover()
            fail("cancellation must propagate")
        } catch (expected: CancellationException) {
            assertEquals(MirrorState.ClusterOwnsScreen(handoverPending = false), mirror.state.value)
        }
    }

    // --- For a call -------------------------------------------------------------------------

    /** A live session on a cluster that answers each request with [receipt], or with nothing if it is null. */
    private inner class CallRig(private val test: TestScope, private val receipt: Int? = 0x00, connected: Boolean = true) {
        val rig = createRig()
        val requests = mutableListOf<Int>()
        val states = mutableListOf<MirrorState>()
        private val transport = MockGattTransport()
        lateinit var link: LiveSessionLink
            private set

        init {
            transport.connect()
            transport.onCharacteristicWrite = { uuid, payload ->
                if (uuid == SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT) {
                    requests += payload[1].toInt()
                    if (receipt != null) {
                        transport.emitNotification(
                            SabGattUuids.SERVICE_DATA_COMM,
                            SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT,
                            byteArrayOf(payload[0], payload[1], receipt.toByte())
                        )
                    }
                }
            }
            test.backgroundScope.launch { rig.gateway.start(transport, test.backgroundScope) }
            if (connected) connect()
            rig.mirror.publishClusterOwnsScreen()
            test.backgroundScope.launch { rig.mirror.state.collect { states += it } }
            test.runCurrent()
        }

        fun connect() {
            link = LiveSessionLink(test.createConnectedSession(transport), transport)
            rig.linkHolder.set(link)
        }

        fun ask(callId: Long) = test.backgroundScope.async { rig.coordinator.requestForCall(callId) }

        fun pass(millis: Long = 2_500) {
            test.advanceTimeBy(millis.milliseconds)
            test.runCurrent()
        }
    }

    @Test
    fun aCallAsksForTheScreenOnce() = runTest {
        val calls = CallRig(this)
        for (id in listOf(7L, 7L, 8L, 7L)) {
            calls.ask(id)
            calls.pass()
        }

        assertEquals(2, calls.requests.size)
        assertEquals("each with an id of its own", 2, calls.requests.distinct().size)
    }

    @Test
    fun itAsksForNothingWhenTheScreenIsOurs() = runTest {
        val calls = CallRig(this)
        calls.rig.inputDispatcher.assumeSabMode()
        calls.ask(7)
        calls.pass()

        assertEquals(emptyList<Int>(), calls.requests)
    }

    /** Turned down, unanswered, and accepted by a cluster that then keeps its screen. */
    @Test
    fun itSaysNothingToTheRiderWhenItFails() {
        for (receipt in listOf(0x04, null, 0x00)) runTest {
            val calls = CallRig(this, receipt)
            val asked = calls.ask(7)
            calls.pass(10_000)

            assertEquals("receipt=$receipt", receipt == 0x00, asked.await().isSuccess)
            assertEquals("receipt=$receipt", 1, calls.requests.size)
            assertEquals("receipt=$receipt", listOf<MirrorState>(MirrorState.ClusterOwnsScreen()), calls.states)
        }
    }

    @Test
    fun itDoesNotTakeOverAWaitThatIsRunning() = runTest {
        val calls = CallRig(this)
        var verdicts = 0
        val wait = calls.rig.watchdog.start(calls.rig.inputDispatcher.currentMode, backgroundScope) { verdicts++ }
        calls.link.watchdogJob.set(wait)
        calls.ask(7)
        calls.pass(50)
        assertTrue(wait.isActive)
        assertSame(wait, calls.link.watchdogJob.get())

        calls.pass()
        assertEquals(1, calls.requests.size)
        assertEquals(1, verdicts)
    }

    @Test
    fun itDoesNotAskOverTheRidersOwnRequest() = runTest {
        val calls = CallRig(this)
        calls.rig.mirror.markHandoverRequested()
        calls.ask(7)
        calls.pass()

        assertEquals(emptyList<Int>(), calls.requests)
    }

    @Test
    fun theRidersRequestStillWorksAfterIt() = runTest {
        val calls = CallRig(this)
        calls.ask(7)
        calls.pass(50)
        backgroundScope.launch { calls.rig.coordinator.requestClusterHandover() }
        calls.pass(20)
        assertEquals(MirrorState.ClusterOwnsScreen(handoverPending = true), calls.rig.mirror.state.value)

        calls.pass()
        assertEquals(2, calls.requests.size)
        assertEquals(MirrorState.ClusterOwnsScreen(grantOverdue = true), calls.rig.mirror.state.value)
    }

    @Test
    fun aRecoveredSessionDoesNotAskAgainForTheSameCall() = runTest {
        val calls = CallRig(this)
        calls.ask(7)
        calls.pass()
        calls.connect()
        calls.ask(7)
        calls.pass()

        assertEquals(1, calls.requests.size)
    }

    @Test
    fun withNoSessionTheCallIsNotSpent() = runTest {
        val calls = CallRig(this, connected = false)
        val asked = calls.ask(7)
        calls.pass()
        assertTrue(asked.await().isFailure)

        calls.connect()
        calls.ask(7)
        calls.pass()
        assertEquals(1, calls.requests.size)
    }
}
