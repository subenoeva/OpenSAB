package com.opensab.sab.session

import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.assignment.DefaultAssignmentManager
import com.opensab.sab.session.ble.BleConnectionState
import com.opensab.sab.session.ble.GattId
import com.opensab.sab.session.ble.GattIds
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.ble.WriteLimits
import com.opensab.sab.session.ble.cts.CtsServer
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.crypto.SecuritySessionManager
import com.opensab.sab.session.input.DefaultInputDispatcher
import com.opensab.sab.session.input.SabModeFallbacks
import com.opensab.sab.session.input.SabModeRetry
import com.opensab.sab.session.input.SabModeWatchdog
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.projection.DefaultControlPointGateway
import com.opensab.sab.session.projection.DefaultScreenProjector
import com.opensab.sab.session.vehicle.DefaultVehicleInfoReader
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

internal expect fun fixtureSecuritySession(): SecuritySession

/** Both transport policies run on each target. Only the peer and the platform boundaries are fakes. */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedPipelineTest {
    private class Peer(override val supportsMtuRequest: Boolean) : GattTransport {
        override val negotiatedMtu = 23
        override val writeLimits = if (supportsMtuRequest) null else WriteLimits(512, 244)
        override val connectionState = MutableStateFlow<BleConnectionState>(BleConnectionState.Connected(negotiatedMtu))
        val trace = mutableListOf<String>()
        val allowAssignment = CompletableDeferred<Unit>()
        val armed = mutableSetOf<GattId>()
        val modes = Channel<ByteArray>(Channel.UNLIMITED)
        val assignments = Channel<ByteArray>(Channel.UNLIMITED)
        private val receipts = Channel<ByteArray>(Channel.UNLIMITED)
        var records = 0

        override suspend fun requestMtu(mtu: Int): Result<Int> {
            trace += "mtu"
            check(mtu == GattIds.TARGET_MTU)
            return Result.success(mtu)
        }

        override suspend fun readCharacteristic(serviceUuid: GattId, characteristicUuid: GattId): Result<ByteArray> {
            val value = when (characteristicUuid) {
                GattIds.CHAR_SERIES_CODE -> byteArrayOf(0x36, 0x05)
                GattIds.CHAR_DISPLAY_CAPABILITY -> byteArrayOf(7)
                GattIds.CHAR_SWITCH_TYPE -> byteArrayOf(0)
                GattIds.CHAR_DFU_FIRMWARE_VERSION -> byteArrayOf(10, 1)
                GattIds.CHAR_VEHICLE_TYPE, GattIds.CHAR_CATEGORY_ID, GattIds.CHAR_DESTINATION_ID -> byteArrayOf(1)
                else -> error("Unexpected read")
            }
            if (characteristicUuid == GattIds.CHAR_VEHICLE_TYPE) trace += "identity"
            return Result.success(value)
        }

        override fun observeNotifications(
            serviceUuid: GattId, characteristicUuid: GattId, onSubscriptionArmed: (suspend () -> Unit)?
        ) = flow {
            val source = when (characteristicUuid) {
                GattIds.CHAR_DATA_COMM_CONTROL_POINT -> receipts
                GattIds.CHAR_FUNCTION_NOTIFICATION -> modes
                GattIds.CHAR_ASSIGNMENT_CONTROL -> {
                    allowAssignment.await()
                    assignments
                }
                else -> error("Unexpected subscription")
            }
            check(armed.add(characteristicUuid))
            try {
                onSubscriptionArmed?.invoke()
                for (event in source) emit(event)
            } finally {
                armed.remove(characteristicUuid)
            }
        }

        override suspend fun writeCharacteristic(
            serviceUuid: GattId, characteristicUuid: GattId, payload: ByteArray, withResponse: Boolean
        ): Result<ByteArray> {
            check(armed.size == 3 && !withResponse)
            check(writeLimits?.permits(payload.size, withResponse) != false)
            when (characteristicUuid) {
                GattIds.CHAR_ASSIGNMENT_CONTROL -> {
                    check(serviceUuid == GattIds.SERVICE_ASSIGNMENT)
                    if (payload.contentEquals(byteArrayOf(3))) {
                        check(records == 27)
                        trace += "end"
                    } else {
                        records++
                        assignments.send(byteArrayOf(payload[0], payload[1], payload[2], 1))
                    }
                }
                GattIds.CHAR_DATA_COMM_CONTROL_POINT -> {
                    check(serviceUuid == GattIds.SERVICE_DATA_COMM)
                    assertContentEquals(byteArrayOf(10, 1), payload)
                    trace += "request"
                    receipts.send(byteArrayOf(10, 1, 1))
                }
                else -> error("Unexpected write")
            }
            return Result.success(payload)
        }

        override suspend fun disconnect() {
            trace += "close"
            connectionState.value = BleConnectionState.Disconnected
        }
    }

    private val gateway = DefaultControlPointGateway()
    private val input = DefaultInputDispatcher(gateway)
    private val links = LiveSessionLinkHolder()
    private val capabilities = VehicleCapabilitiesHolder()

    private fun TestScope.start(peer: Peer, clock: CtsServer? = null): SabSessionController {
        val ids = RequestIdGenerator()
        val pipeline = DefaultSessionPipeline(
            sessionManager = object : SecuritySessionManager {
                override suspend fun establishSession(macAddress: String, transport: GattTransport): Result<SecuritySession> {
                    peer.trace += "session"
                    return Result.success(fixtureSecuritySession())
                }
            },
            vehicleReader = DefaultVehicleInfoReader.stationaryPilot(),
            assignmentManager = DefaultAssignmentManager.strict(),
            inputDispatcher = input,
            screenProjector = DefaultScreenProjector(ids, gateway),
            requestIdGenerator = ids,
            capabilitiesHolder = capabilities,
            controlPointGateway = gateway,
            sabModeWatchdog = SabModeWatchdog(10.seconds),
            sabModeRetry = SabModeRetry(),
            onSabModeNotGranted = { peer.trace += "timeout" },
            sabModeFallbacks = { SabModeFallbacks() },
            activeIndicatorsPublisher = null, ctsServer = clock, clockSyncEnabled = { clock != null },
            liveLinkHolder = links, announcer = null, storedProfileResolver = null
        )
        val owner = SabSessionController(
            preparationForTest { peer.trace += "prepare"; Result.success(Unit) },
            LinkOpener { peer.trace += "open"; Result.success(peer) },
            pipeline, emptyList(), coroutineContext, null, ReconnectPolicy.NONE, VehiclePresence.Unknown, { false }
        )
        owner.submit(SessionCommand.Start("synthetic", SessionOrigin.SCANNER, 1))
        return owner
    }

    @Test
    fun appleSkipsMtuAndWaitsForAllChannelsBeforeAssignment() = runTest { exercise(false) }

    @Test
    fun androidNegotiatesMtuBeforeOpeningTheSession() = runTest { exercise(true) }

    private suspend fun TestScope.exercise(requestMtu: Boolean) {
        val peer = Peer(requestMtu)
        val owner = start(peer)
        try {
            runCurrent()
            val before = listOf("prepare", "open") + (if (requestMtu) listOf("mtu") else emptyList()) +
                listOf("session", "identity")
            assertEquals(before, peer.trace)
            assertEquals(ConnectionStep.RUNNING_ASSIGNMENT, assertIs<SabSessionState.Connecting>(owner.state.value).step)
            assertEquals(setOf(GattIds.CHAR_DATA_COMM_CONTROL_POINT, GattIds.CHAR_FUNCTION_NOTIFICATION), peer.armed)
            assertEquals(0, peer.records)
            assertNull(links.current)

            peer.allowAssignment.complete(Unit)
            runCurrent()
            assertIs<SabSessionState.Connected>(owner.state.value)
            val session = assertNotNull(links.current).session
            assertEquals(27, peer.records)
            assertEquals(before + listOf("end", "request"), peer.trace)
            assertEquals(ScreenGrant.NONE, input.screenGrant.value)
            peer.modes.send(byteArrayOf(9))
            runCurrent()
            assertEquals(ScreenGrant.CONFIRMED, input.screenGrant.value)

            if (requestMtu) owner.submit(SessionCommand.Disconnect(SessionOrigin.DASHBOARD, 2))
            else peer.connectionState.value = BleConnectionState.Disconnected
            runCurrent()
            assertEquals(SabSessionState.Disconnected, owner.state.value)
            assertTrue(session.isClosed)
            assertClean(peer)
            advanceTimeBy(12.seconds)
            runCurrent()
            assertEquals(before + listOf("end", "request", "close"), peer.trace)
        } finally {
            owner.shutdown()
        }
    }

    @Test
    fun lossReopensOnceWithFreshAssignmentAndNoInheritedDisplayGrant() = runTest {
        val host = ForegroundSessionHost()
        host.foreground(true)
        host.radio(true)
        assertEquals(ForegroundSessionHost.Effect.OPEN, host.start())
        repeat(2) { index ->
            val generation = assertNotNull(host.owner)
            val peer = Peer(false)
            val controller = start(peer)
            try {
                peer.allowAssignment.complete(Unit)
                runCurrent()
                assertIs<SabSessionState.Connected>(controller.state.value)
                host.established(generation)
                val session = assertNotNull(links.current).session
                session.onCloseWithReason("host") { host.closing(generation, it, 1L) }
                assertEquals(27, peer.records)
                assertEquals(ScreenGrant.NONE, input.screenGrant.value)
                peer.modes.send(byteArrayOf(9))
                runCurrent()
                assertEquals(ScreenGrant.CONFIRMED, input.screenGrant.value)
                peer.connectionState.value = BleConnectionState.Disconnected
                runCurrent()
                assertEquals(SabSessionState.Disconnected, controller.state.value)
                assertClean(peer)
            } finally {
                controller.shutdown()
            }
            assertEquals(ForegroundSessionHost.Effect.NONE, host.closed(generation, false, 2L))
            if (index == 0) {
                val proof = assertNotNull(host.ticket)
                assertEquals(ForegroundSessionHost.Effect.OPEN, host.present(proof, 3L))
            } else {
                assertNull(host.ticket)
                assertEquals(ForegroundSessionHost.Status.RETRY_SPENT, host.status)
            }
        }
        assertNull(host.owner)
    }

    @Test
    fun explicitStopDeliversDisconnectOnceBeforeTransportRetirement() = runTest {
        checkCloseReason(explicit = true)
    }

    @Test
    fun unexpectedLossDeliversLinkLostOnceBeforeTransportRetirement() = runTest {
        checkCloseReason(explicit = false)
    }

    private suspend fun TestScope.checkCloseReason(explicit: Boolean) {
        val peer = Peer(false)
        val owner = start(peer)
        try {
            peer.allowAssignment.complete(Unit)
            runCurrent()
            assertIs<SabSessionState.Connected>(owner.state.value)
            val session = assertNotNull(links.current).session
            val offset = peer.trace.size
            session.onClose("earlier") { peer.trace += "earlier" }
            session.onCloseWithReason("observer") { reason ->
                peer.trace += "reason=$reason closed=${session.isClosed}"
                error("synthetic observer failure")
            }
            session.onClose("later") { peer.trace += "later" }

            if (explicit) owner.submit(SessionCommand.Disconnect(SessionOrigin.DASHBOARD, 2))
            else peer.connectionState.value = BleConnectionState.Disconnected
            runCurrent()
            // A stale request after teardown cannot notify the observer again.
            session.requestClose(if (explicit) CloseReason.LINK_LOST else CloseReason.DISCONNECT)
            runCurrent()
            val expected = if (explicit) CloseReason.DISCONNECT else CloseReason.LINK_LOST
            assertEquals(
                listOf("later", "reason=$expected closed=true", "earlier", "close"),
                peer.trace.drop(offset)
            )
            assertEquals(SabSessionState.Disconnected, owner.state.value)
            assertClean(peer)
        } finally {
            owner.shutdown()
        }
    }

    @Test
    fun theClockOutlivesTheTransportWhenSetupIsCancelled() = runTest {
        val peer = Peer(true)
        val clock = object : CtsServer {
            override fun start(): Boolean {
                peer.trace += "clock-start"
                return true
            }
            override fun stop() { peer.trace += "clock-stop" }
            override fun isRunning() = true
            override fun notifyTimeUpdated() = Unit
        }
        val owner = start(peer, clock)
        runCurrent()
        owner.shutdown()
        owner.shutdown()
        assertEquals(
            listOf("prepare", "clock-start", "open", "mtu", "session", "identity", "close", "clock-stop"),
            peer.trace
        )
        assertEquals(0, peer.records)
        assertClean(peer)
    }

    @Test
    fun linkLossReportedByTheAdapterWhileArmingCannotStartAssignment() = runTest {
        val peer = Peer(false)
        val owner = start(peer)
        try {
            runCurrent()
            assertEquals(ConnectionStep.RUNNING_ASSIGNMENT, assertIs<SabSessionState.Connecting>(owner.state.value).step)
            peer.connectionState.value = BleConnectionState.Disconnected
            // The adapter fails its pending subscription operation on disconnect.
            peer.allowAssignment.completeExceptionally(IllegalStateException("Synthetic link loss"))
            runCurrent()
            assertIs<SabSessionState.Error>(owner.state.value)
            assertEquals(0, peer.records)
            assertEquals(listOf("prepare", "open", "session", "identity", "close"), peer.trace)
            assertClean(peer)
        } finally {
            owner.shutdown()
        }
    }

    @Test
    fun assignmentNotificationsEndingImmediatelyAfterArmingCannotStartProjection() = runTest {
        val peer = Peer(false)
        peer.assignments.close()
        peer.allowAssignment.complete(Unit)
        val owner = start(peer)
        try {
            runCurrent()
            assertIs<SabSessionState.Error>(owner.state.value)
            assertEquals(0, peer.records)
            assertEquals(listOf("prepare", "open", "session", "identity", "close"), peer.trace)
            assertClean(peer)
        } finally {
            owner.shutdown()
        }
    }

    @Test
    fun stalledAssignmentArmingFailsClosedAndLateReadinessCannotReviveIt() = runTest {
        val peer = Peer(false)
        val owner = start(peer)
        try {
            advanceTimeBy(3.seconds)
            runCurrent()
            assertIs<SabSessionState.Error>(owner.state.value)
            peer.allowAssignment.complete(Unit)
            runCurrent()
            assertEquals(0, peer.records)
            assertEquals(listOf("prepare", "open", "session", "identity", "close"), peer.trace)
            assertClean(peer)
        } finally {
            owner.shutdown()
        }
    }

    private fun assertClean(peer: Peer) {
        assertTrue(peer.armed.isEmpty())
        assertNull(links.current)
        assertNull(capabilities.vehicleAddress)
        assertEquals(ScreenGrant.NONE, input.screenGrant.value)
    }
}
