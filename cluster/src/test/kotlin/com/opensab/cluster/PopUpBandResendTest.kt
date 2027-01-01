package com.opensab.cluster

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.ble.MockGattTransport
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.DefaultControlPointGateway
import com.opensab.sab.session.projection.DefaultScreenProjector
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.projection.ReceiptRetryPolicy
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds

/** The band over the real gateway, which writes again what the cluster does not answer. */
@OptIn(ExperimentalCoroutinesApi::class)
class PopUpBandResendTest {

    private val message = PopUpContent("Ana: see you", ColorId.BLUE)
    private val ride = PopUpContent("42.3 km", ColorId.GREEN)
    private val turn = PopUpContent("200 m", ColorId.GREEN_DARK)

    private val transport = MockGattTransport()
    private val projector =
        DefaultScreenProjector(RequestIdGenerator(), DefaultControlPointGateway(ReceiptRetryPolicy.RESEND_SCREENS))
    private val host = object : PopUpHost {
        override suspend fun pageWritten() = Unit
        override fun onCovered(popUp: ShownPopUp) = Unit
        override fun onUncovered() = Unit
        override fun idleHold() = ScreenHold(ScreenGrant.CONFIRMED)
    }
    private val band = DefaultPopUpBand(
        projector, VehicleCapabilitiesHolder().apply { adopt(vehicle()) }, ActiveIndicatorsPublisher(projector), host
    )

    /** What was written in the band and when, with [CLEARED] for a removal. */
    private val written = mutableListOf<Pair<Long, String>>()
    private var answers = false

    private fun TestScope.start() {
        transport.connect()
        transport.onCharacteristicWrite = { _, payload ->
            if (payload[0] == CommandId.POP_UP.value.toByte()) {
                val bytes = payload.decodeToString()
                written += currentTime to (listOf(message, ride, turn).firstOrNull { it.text in bytes }?.text ?: CLEARED)
                if (answers) {
                    transport.emitNotification(
                        SabGattUuids.SERVICE_DATA_COMM,
                        SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT,
                        byteArrayOf(payload[0], payload[1], 0x00)
                    )
                }
            }
        }
        projector.start(transport, MutableStateFlow(DashboardMode.SAB_MODE), backgroundScope)
        runCurrent()
        band.start(backgroundScope)
        runCurrent()
    }

    /** Everything before [millis] has happened, and nothing of that very moment. */
    private fun TestScope.justBefore(millis: Long) = advanceTimeBy((millis - currentTime).milliseconds)

    private fun TestScope.at(millis: Long) {
        justBefore(millis)
        runCurrent()
    }

    private fun times(content: PopUpContent) = written.filter { it.second == content.text }.map { it.first }

    @Test
    fun anExpiredStripIsNotSentAgain() = runTest {
        start()
        at(4_000)
        band.show(PopUpFunction.MESSAGE_PREVIEW, message)
        at(5_000)
        band.withdraw(PopUpFunction.MESSAGE_PREVIEW)
        at(5_999)
        assertEquals(listOf(4_000L to message.text), written)

        answers = true
        at(60_000)
        assertEquals(listOf(4_000L to message.text, 6_000L to CLEARED), written)
    }

    @Test
    fun expiringAsItIsSentAgainEndsInTheRemoval() {
        for (isResentFirst in listOf(false, true)) for (isOverTheRide in listOf(false, true)) runTest {
            val case = "resent first: $isResentFirst, over the ride: $isOverTheRide"
            band.stop()
            projector.stop()
            written.clear()
            answers = true
            start()
            if (isOverTheRide) band.show(PopUpFunction.RIDE_SUMMARY, ride)
            at(4_000)
            answers = false
            band.show(PopUpFunction.MESSAGE_PREVIEW, message)
            if (isResentFirst) at(6_000) else justBefore(6_000)
            band.withdraw(PopUpFunction.MESSAGE_PREVIEW)
            answers = true
            at(60_000)

            assertEquals(case, if (isResentFirst) listOf(4_000L, 6_000L) else listOf(4_000L), times(message))
            assertEquals(case, 6_000L to if (isOverTheRide) ride.text else CLEARED, written.last())
        }
    }

    @Test
    fun aLostTurnIsStillSentAgain() = runTest {
        start()
        band.show(PopUpFunction.NAVIGATION, turn)
        at(1_000)
        band.withdraw(PopUpFunction.NAVIGATION)
        at(60_000)

        assertEquals(listOf(0L, 2_000L, 4_000L), times(turn))
    }

    private fun vehicle() = KnownVehicle(
        macAddress = "02:00:00:12:34:56",
        displayName = "test",
        vehicleInfo = VehicleInformation(
            vehicleType = 0x01,
            displayCapability = byteArrayOf(0x07),
            switchType = SwitchType.TYPE_B,
            categoryId = 0x01,
            seriesCode = "0583",
            destinationId = DestinationId.EU
        ),
        firmwareVersion = null,
        clusterDisplay = ClusterDisplay.COLOR
    )

    private companion object {
        const val CLEARED = "cleared"
    }
}
