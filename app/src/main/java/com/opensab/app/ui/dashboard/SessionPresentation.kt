package com.opensab.app.ui.dashboard

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.app.ui.riding.isLiveCall
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.projection.PopUpPriority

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
    ConnectionStep.RECOVERING_LINK -> R.string.dashboard_step_recovering_link
}

/** How the link is doing, in one line. */
@StringRes
internal fun sessionStatusOf(session: SabSessionState): Int = when (session) {
    SabSessionState.Disconnected, is SabSessionState.Error -> R.string.dashboard_status_disconnected
    is SabSessionState.Connecting -> session.step.labelRes()
    is SabSessionState.Connected -> R.string.dashboard_status_connected
}

/** Something the rider has to deal with first, so nothing that ends the session is offered. */
internal val MirrorState.isInterruption: Boolean
    get() = this is MirrorState.Projecting && when {
        page.alertRun != null -> true
        popUp != null -> popUp?.priority == PopUpPriority.INCOMING_CALL
        else -> page.content.isLiveCall
    }
