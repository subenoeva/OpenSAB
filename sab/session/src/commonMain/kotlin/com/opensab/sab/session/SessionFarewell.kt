package com.opensab.sab.session

import com.opensab.logging.Log
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.ble.BleConnectionState
import com.opensab.sab.session.ble.GattTransport
import com.opensab.sab.session.coroutines.isCancellationOfTheCaller
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.ControlPointExclusiveHoldException
import com.opensab.sab.session.projection.ControlPointGateway
import com.opensab.sab.session.projection.VehicleFramePolicy
import com.opensab.sab.session.vehicle.VehicleCapabilities
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * What the cluster is left showing when a session is closed on purpose: no indicators, no band under the
 * page and, where the screen is ours, a last page that says OFF. Without it the cluster keeps the last
 * frame until the rider switches the motorcycle off.
 *
 * Each frame is written once and the whole of it is bounded by [TOTAL], well under the time a session
 * gives each of its close actions: a mute BTU must not keep the link from being closed.
 *
 * @param bandMayBeUp whether that motorcycle may still have a band under the page, by address.
 * @param onBandCleared told the address once the cluster has confirmed that the band is gone.
 */
class SessionFarewell(
    private val gateway: ControlPointGateway,
    private val indicators: ActiveIndicatorsPublisher,
    private val policy: VehicleFramePolicy,
    private val capabilities: VehicleCapabilitiesHolder,
    private val requestIds: RequestIdGenerator,
    private val screenHold: StateFlow<ScreenHold>,
    private val bandMayBeUp: (String) -> Boolean,
    private val onBandCleared: (String) -> Unit
) {

    /** Writes nothing unless the session got to connect, its link is up and somebody chose to close it. */
    suspend fun say(session: SabSession, transport: GattTransport, reason: CloseReason) {
        val isChosen = reason == CloseReason.DISCONNECT || reason == CloseReason.REPLACED
        if (!isChosen || session.connected == null) return
        // First, so that nobody else's write gets in between.
        indicators.suppressNow()
        val finished = withTimeoutOrNull(TOTAL) {
            Farewell(transport).say(session.macAddress, capabilities.state.value)
            true
        }
        if (finished == null) Log.w("The farewell did not fit in %s", TOTAL)
    }

    private inner class Farewell(private val transport: GattTransport) {

        /** Nothing more can be written: the link is gone or the lab has the ControlPoint. */
        private var isOver = false

        /** Only the first one ends what was being written; there is nothing left for the others to end. */
        private var isFirst = true

        suspend fun say(macAddress: String, caps: VehicleCapabilities) {
            val declared = caps.declaredCapabilities
            if (declared.isEmpty() || VehicleCapabilities.CAP_INDICATOR in declared) {
                val _ = write { ProjectionFrame.ActiveIndicators(it, indicatorMask = 0) }
            }
            if (caps.supportsModals || bandMayBeUp(macAddress)) {
                if (write { ProjectionFrame.DismissModal(it) }) onBandCleared(macAddress)
            }
            // In HU_MODE the screen belongs to the motorcycle.
            if (caps.supportsPages && screenHold.value.grant == ScreenGrant.CONFIRMED) {
                val _ = write { policy.adapt(lastPage(it), caps) }
            }
        }

        /** Returns whether the cluster took it. */
        private suspend fun write(frameOf: (requestId: Int) -> ProjectionFrame): Boolean {
            if (isOver || transport.connectionState.value !is BleConnectionState.Connected) return false
            val frame = frameOf(requestIds.nextId())
            return try {
                val _ = gateway.dispatchOnce(
                    transport = transport,
                    commandId = frame.commandId,
                    requestId = frame.requestId,
                    payload = frame.encode(),
                    timeout = PER_FRAME,
                    preempt = isFirst
                )
                true
            } catch (failure: Exception) {
                if (failure.isCancellationOfTheCaller()) throw failure
                if (failure is ControlPointExclusiveHoldException) isOver = true
                Log.w(failure, "The cluster did not take farewell command 0x%02X", frame.commandId.value)
                false
            } finally {
                isFirst = false
            }
        }
    }

    private fun lastPage(requestId: Int) = ProjectionFrame.MenuScreen(
        requestId = requestId,
        headerBgColorId = ColorId.GREY_LIGHT,
        headerText = null,
        headerTextColorId = null,
        bodyBgColorId = ColorId.GREY_LIGHT,
        upActionIconId = IconId.IC_NONE,
        upActionIconTintColorId = null,
        downActionIconId = IconId.IC_NONE,
        downActionIconTintColorId = null,
        leftActionIconId = IconId.IC_NONE,
        leftActionIconTintColorId = null,
        rightActionIconId = IconId.IC_NONE,
        rightActionIconTintColorId = null,
        contentIconId = IconId.IC_NONE,
        contentIconTintColorId = null,
        contentTextLine1 = "OpenSAB",
        contentTextColorIdLine1 = ColorId.PURE_WHITE,
        contentTextLine2 = "OFF",
        contentTextColorIdLine2 = ColorId.PURE_WHITE
    )

    private companion object {
        val PER_FRAME = 1.seconds
        val TOTAL = 2_500.milliseconds
    }
}
