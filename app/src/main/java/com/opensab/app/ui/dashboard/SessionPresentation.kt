package com.opensab.app.ui.dashboard

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.session.ConnectionStep

/*
 * How the session and the mirror are worded. Pure functions of the state they are given: whoever
 * draws them already observes it, and a second copy here could only disagree.
 */

/** The stage a connection attempt is at. */
@StringRes
internal fun ConnectionStep.labelRes(): Int = when (this) {
    ConnectionStep.NEGOTIATING_MTU -> R.string.dashboard_step_negotiating_mtu
    ConnectionStep.ESTABLISHING_SECURITY -> R.string.dashboard_step_establishing_security
    ConnectionStep.READING_VEHICLE_IDENTITY -> R.string.dashboard_step_reading_vehicle_identity
    ConnectionStep.ARMING_CHANNELS -> R.string.dashboard_step_arming_channels
    ConnectionStep.RUNNING_ASSIGNMENT -> R.string.dashboard_step_running_assignment
    ConnectionStep.STARTING_ADAPTERS -> R.string.dashboard_step_starting_adapters
    ConnectionStep.WAITING_TO_RETRY -> R.string.dashboard_step_waiting_to_retry
}

/**
 * Why there is nothing to mirror. Once a wait for the screen has run out it suggests the one thing
 * that has released the screen before; it cannot say why the cluster kept it.
 */
@StringRes
internal fun MirrorState.ClusterOwnsScreen.bodyRes(): Int =
    if (grantOverdue && !handoverPending) {
        R.string.mirror_state_grant_overdue_body
    } else {
        R.string.mirror_state_cluster_owns_body
    }

/** The button that asks for the screen, which says it is waiting while a request is out. */
@StringRes
internal fun MirrorState.ClusterOwnsScreen.handoverLabelRes(): Int =
    if (handoverPending) R.string.mirror_state_handover_pending else R.string.mirror_state_request_handover

/** What a delivery means to the rider, for whoever picks its colour. */
internal enum class DeliveryTone { PENDING, SHOWN, UNSURE, FAILED }

/** [textRes] takes the status and the byte of a [MirrorDelivery.Rejected], and nothing otherwise. */
internal data class DeliveryUi(@param:StringRes val textRes: Int, val tone: DeliveryTone)

internal fun MirrorDelivery.ui(): DeliveryUi = when (this) {
    MirrorDelivery.InFlight -> DeliveryUi(R.string.mirror_delivery_in_flight, DeliveryTone.PENDING)
    MirrorDelivery.Confirmed -> DeliveryUi(R.string.mirror_delivery_confirmed, DeliveryTone.SHOWN)
    MirrorDelivery.HandoverUnconfirmed ->
        DeliveryUi(R.string.mirror_delivery_handover_unconfirmed, DeliveryTone.UNSURE)
    is MirrorDelivery.Rejected -> DeliveryUi(R.string.mirror_delivery_rejected, DeliveryTone.FAILED)
    MirrorDelivery.TimedOut -> DeliveryUi(R.string.mirror_delivery_timed_out, DeliveryTone.FAILED)
}
