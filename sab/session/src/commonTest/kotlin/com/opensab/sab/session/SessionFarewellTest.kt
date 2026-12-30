package com.opensab.sab.session

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.ble.BleConnectionState
import com.opensab.sab.session.ble.GattId
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.AsciiFoldingTextSanitizer
import com.opensab.sab.session.projection.DefaultControlPointGateway
import com.opensab.sab.session.projection.DefaultScreenProjector
import com.opensab.sab.session.projection.ProjectionSupersededException
import com.opensab.sab.session.projection.ReceiptRetryPolicy
import com.opensab.sab.session.projection.VehicleFramePolicy
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/** What a session leaves on the cluster when it is closed, and what it does not even try. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionFarewellTest {

    private class Write(val at: Long, val payload: ByteArray) {
        val command = payload[0].toInt()
    }

    /** Answers each frame with the status [statusOf] says, or not at all when it is null. */
    private class Cluster(private val scope: TestScope) : GattTransport {
        val writes = mutableListOf<Write>()
        val commands get() = writes.map { it.command }
        var statusOf: (command: Int) -> Int? = { 0 }
        var onWrite: () -> Unit = {}
        private val inbox = Channel<ByteArray>(Channel.UNLIMITED)

        override val negotiatedMtu = 247
        override val connectionState = MutableStateFlow<BleConnectionState>(BleConnectionState.Connected(negotiatedMtu))
        override suspend fun requestMtu(mtu: Int) = Result.success(mtu)
        override suspend fun disconnect() = Unit
        override suspend fun readCharacteristic(serviceUuid: GattId, characteristicUuid: GattId): Result<ByteArray> =
            Result.failure(IllegalStateException("Nothing to read here"))

        override suspend fun writeCharacteristic(
            serviceUuid: GattId, characteristicUuid: GattId, payload: ByteArray, withResponse: Boolean
        ): Result<ByteArray> {
            writes += Write(scope.currentTime, payload.copyOf())
            onWrite()
            statusOf(payload[0].toInt())?.let { inbox.send(byteArrayOf(payload[0], payload[1], it.toByte())) }
            return Result.success(payload)
        }

        override fun observeNotifications(
            serviceUuid: GattId, characteristicUuid: GattId, onSubscriptionArmed: (suspend () -> Unit)?
        ): Flow<ByteArray> = flow {
            onSubscriptionArmed?.invoke()
            for (value in inbox) emit(value)
        }
    }

    private class Rig(
        private val scope: TestScope,
        declared: Int = ALL,
        display: ClusterDisplay = ClusterDisplay.COLOR,
        grant: ScreenGrant = ScreenGrant.CONFIRMED,
        private val bandUp: Boolean = false
    ) {
        val cluster = Cluster(scope)
        val gateway = DefaultControlPointGateway(ReceiptRetryPolicy.RESEND_SCREENS)
        val ids = RequestIdGenerator()
        val projector = DefaultScreenProjector(ids, gateway)
        val indicators = ActiveIndicatorsPublisher(projector)
        val cleared = mutableListOf<String>()
        private val vehicle = KnownVehicle(
            macAddress = MAC,
            displayName = "test",
            vehicleInfo = VehicleInformation(
                vehicleType = 1,
                displayCapability = byteArrayOf(declared.toByte()),
                switchType = SwitchType.TYPE_B,
                categoryId = 1,
                seriesCode = "0583",
                destinationId = DestinationId.EU
            ),
            clusterDisplay = display
        )
        private val farewell = SessionFarewell(
            gateway = gateway,
            indicators = indicators,
            policy = VehicleFramePolicy(AsciiFoldingTextSanitizer()),
            capabilities = VehicleCapabilitiesHolder().apply { adopt(vehicle) },
            requestIds = ids,
            screenHold = MutableStateFlow(ScreenHold(grant)),
            bandMayBeUp = { it == MAC && bandUp },
            onBandCleared = { cleared += it }
        )

        suspend fun start() = apply {
            gateway.start(cluster, scope.backgroundScope)
            projector.start(cluster, MutableStateFlow(DashboardMode.SAB_MODE), scope.backgroundScope)
            scope.runCurrent()
        }

        suspend fun say(reason: CloseReason = CloseReason.DISCONNECT, connected: Boolean = true) {
            val session = SabSession(
                id = 1L,
                macAddress = MAC,
                origin = SessionOrigin.SCANNER,
                parent = scope.backgroundScope.coroutineContext,
                stallThreshold = null,
                onCloseRequested = { _, _ -> }
            )
            if (connected) session.connected = SabSessionState.Connected(vehicle, fixtureSecuritySession())
            farewell.say(session, cluster, reason)
        }
    }

    private fun menuWith(requestId: Int, background: ColorId) = ProjectionFrame.MenuScreen(
        requestId = requestId,
        headerBgColorId = background, headerText = null, headerTextColorId = null, bodyBgColorId = background,
        upActionIconId = IconId.IC_NONE, upActionIconTintColorId = null,
        downActionIconId = IconId.IC_NONE, downActionIconTintColorId = null,
        leftActionIconId = IconId.IC_NONE, leftActionIconTintColorId = null,
        rightActionIconId = IconId.IC_NONE, rightActionIconTintColorId = null,
        contentIconId = IconId.IC_NONE, contentIconTintColorId = null,
        contentTextLine1 = "OpenSAB", contentTextColorIdLine1 = ColorId.PURE_WHITE,
        contentTextLine2 = "OFF", contentTextColorIdLine2 = ColorId.PURE_WHITE
    ).encode()

    @Test
    fun theWholeFarewell() = runTest {
        val rig = Rig(this).start()

        rig.say()

        val (indicators, dismissal, _) = rig.cluster.writes.also { assertEquals(listOf(3, 2, 1), rig.cluster.commands) }
        assertContentEquals(
            ProjectionFrame.ActiveIndicators(indicators.payload[1].toInt(), indicatorMask = 0).encode(), indicators.payload
        )
        assertContentEquals(ProjectionFrame.DismissModal(dismissal.payload[1].toInt()).encode(), dismissal.payload)
    }

    @Test
    fun theLastPageHasNoHeaderIconsOrArrows() = runTest {
        val rig = Rig(this).start()

        rig.say()

        val page = rig.cluster.writes.last().payload
        assertContentEquals(menuWith(page[1].toInt(), ColorId.GREY_LIGHT), page)
    }

    @Test
    fun aSegmentClusterGetsWhiteOnBlack() = runTest {
        val rig = Rig(this, display = ClusterDisplay.SEGMENT).start()

        rig.say()

        val page = rig.cluster.writes.last().payload
        assertContentEquals(menuWith(page[1].toInt(), ColorId.PURE_BLACK), page)
    }

    @Test
    fun inHuThePageIsLeftAlone() = runTest {
        for (grant in listOf(ScreenGrant.NONE, ScreenGrant.ASSUMED)) {
            val rig = Rig(this, grant = grant).start()

            rig.say()

            assertEquals(listOf(3, 2), rig.cluster.commands, "$grant")
        }
    }

    @Test
    fun onlyAClosingWeChoseSaysGoodbye() = runTest {
        for (reason in CloseReason.entries) {
            val rig = Rig(this).start()
            rig.say(reason)
            val expected = when (reason) {
                CloseReason.DISCONNECT, CloseReason.REPLACED -> listOf(3, 2, 1)
                CloseReason.LINK_LOST, CloseReason.PIPELINE_FAILED -> emptyList()
            }
            assertEquals(expected, rig.cluster.commands, "$reason")
        }

        val neverConnected = Rig(this).start()
        neverConnected.say(connected = false)
        assertTrue(neverConnected.cluster.writes.isEmpty())

        val noLink = Rig(this).start()
        noLink.cluster.connectionState.value = BleConnectionState.Disconnected
        noLink.say()
        assertTrue(noLink.cluster.writes.isEmpty())
    }

    @Test
    fun aClusterThatDeclaresNothing() = runTest {
        for ((bandUp, expected) in listOf(false to listOf(3, 1), true to listOf(3, 2, 1))) {
            val rig = Rig(this, declared = 0, bandUp = bandUp).start()

            rig.say()

            assertEquals(expected, rig.cluster.commands)
        }
    }

    @Test
    fun aMuteClusterCostsTwoAndAHalfSeconds() = runTest {
        val rig = Rig(this).start()
        rig.cluster.statusOf = { null }

        rig.say()

        assertEquals(2_500, currentTime)
        assertEquals(listOf(0L, 1_000L, 2_000L), rig.cluster.writes.map { it.at })
    }

    @Test
    fun aRefreshInFlightDoesNotDelayIt() = runTest {
        val rig = Rig(this).start()
        rig.cluster.statusOf = { null }
        backgroundScope.launch { rig.indicators.refresh() }
        delay(100.milliseconds)
        assertEquals(listOf(3), rig.cluster.commands)
        rig.cluster.statusOf = { 0 }

        rig.say()

        assertEquals(100, currentTime)
        assertEquals(listOf(3, 3, 2, 1), rig.cluster.commands)
    }

    @Test
    fun aPageBeingResentDoesNotDelayIt() = runTest {
        val rig = Rig(this).start()
        rig.cluster.statusOf = { null }
        val page = async {
            runCatching {
                rig.gateway.dispatch(rig.cluster, CommandId.MYSTERY_BOX, 99, byteArrayOf(1, 99, 1, 2, 3))
            }
        }
        delay(2_500.milliseconds)
        assertEquals(listOf(1, 1), rig.cluster.commands)
        rig.cluster.statusOf = { 0 }

        rig.say()

        assertEquals(2_500, currentTime)
        assertIs<ProjectionSupersededException>(page.await().exceptionOrNull())
        assertEquals(listOf(1, 1, 3, 2, 1), rig.cluster.commands)
    }

    @Test
    fun aRefusedFrameDoesNotStopTheRest() = runTest {
        val rig = Rig(this).start()
        rig.cluster.statusOf = { command -> if (command == 3) 0x0C else 0 }

        rig.say()

        assertEquals(listOf(3, 2, 1), rig.cluster.commands)
    }

    @Test
    fun aLostLinkEndsIt() = runTest {
        val rig = Rig(this).start()
        rig.cluster.onWrite = { rig.cluster.connectionState.value = BleConnectionState.Disconnected }

        rig.say()

        assertEquals(1, rig.cluster.writes.size)
    }

    @Test
    fun theLabKeepsItsChannel() = runTest {
        val rig = Rig(this).start()
        val lease = rig.gateway.acquireExclusive("lab")

        rig.say()

        assertTrue(rig.cluster.writes.isEmpty())
        assertTrue(rig.gateway.releaseExclusive(lease))
    }

    @Test
    fun aConfirmedDismissalIsPassedOn() = runTest {
        for ((status, expected) in listOf(0 to listOf(MAC), 0x0C to emptyList(), null to emptyList())) {
            val rig = Rig(this).start()
            rig.cluster.statusOf = { command -> if (command == 2) status else 0 }

            rig.say()

            assertEquals(expected, rig.cleared, "status=$status")
        }
    }

    private companion object {
        const val MAC = "02:00:00:12:34:56"
        const val ALL = 7
    }
}
