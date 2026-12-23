package com.opensab.app.ui.dashboard

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.app.ui.riding.isLiveCall
import com.opensab.cluster.mirror.MirrorDelivery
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
}

/**
 * Why there is nothing to mirror. A request that was refused or got no answer says which. Once a wait
 * for the screen has run out it suggests the one thing that has released the screen before; it cannot
 * say why the cluster kept it.
 */
@StringRes
internal fun MirrorState.ClusterOwnsScreen.bodyRes(): Int = when {
    handoverPending -> R.string.riding_dash_screen_body
    refused -> R.string.mirror_state_refused_body
    unanswered -> R.string.mirror_state_unanswered_body
    grantOverdue -> R.string.mirror_state_grant_overdue_body
    else -> R.string.riding_dash_screen_body
}

/** The button that asks for the screen, which says it is waiting while a request is out. */
@StringRes
internal fun MirrorState.ClusterOwnsScreen.handoverLabelRes(): Int =
    if (handoverPending) R.string.mirror_state_handover_pending else R.string.mirror_state_request_handover

/** What a delivery means to the rider, for whoever picks its colour. */
internal enum class DeliveryTone { PENDING, SHOWN, UNSURE, FAILED }

/** [shortRes] is for a glance and [textRes] is the whole of it. */
internal data class DeliveryUi(@param:StringRes val shortRes: Int, @param:StringRes val textRes: Int, val tone: DeliveryTone)

internal fun MirrorDelivery.ui(): DeliveryUi = when (this) {
    MirrorDelivery.InFlight -> DeliveryUi(
        R.string.dashboard_delivery_in_flight, R.string.mirror_delivery_in_flight, DeliveryTone.PENDING
    )
    MirrorDelivery.Confirmed -> DeliveryUi(
        R.string.dashboard_delivery_confirmed, R.string.mirror_delivery_confirmed, DeliveryTone.SHOWN
    )
    MirrorDelivery.HandoverUnconfirmed -> DeliveryUi(
        R.string.dashboard_delivery_unconfirmed, R.string.mirror_delivery_handover_unconfirmed, DeliveryTone.UNSURE
    )
    is MirrorDelivery.Rejected -> DeliveryUi(
        R.string.dashboard_delivery_rejected, R.string.mirror_delivery_rejected, DeliveryTone.FAILED
    )
    MirrorDelivery.TimedOut -> DeliveryUi(
        R.string.dashboard_delivery_timed_out, R.string.mirror_delivery_timed_out, DeliveryTone.FAILED
    )
}

/** How the link is doing, in one line. [detail] is there only when there is a delivery to explain. */
internal data class SessionStatus(
    @param:StringRes val textRes: Int,
    val tone: DeliveryTone,
    val detail: DeliveryDetail? = null
)

/** [trail] is the way to the page in the words of the menu, empty when some step has none. */
internal data class DeliveryDetail(@param:StringRes val textRes: Int, val trail: List<Int>)

/** How the link is doing, in one line. */
@StringRes
internal fun sessionStatusOf(session: SabSessionState): Int = when (session) {
    SabSessionState.Disconnected, is SabSessionState.Error -> R.string.dashboard_status_disconnected
    is SabSessionState.Connecting -> session.step.labelRes()
    is SabSessionState.Connected -> R.string.dashboard_status_connected
}

/** The session goes first: what the mirror kept from a link that dropped says nothing about this one. */
internal fun sessionStatusOf(session: SabSessionState, mirror: MirrorState): SessionStatus = when (session) {
    SabSessionState.Disconnected, is SabSessionState.Error ->
        SessionStatus(R.string.dashboard_status_disconnected, DeliveryTone.PENDING)
    is SabSessionState.Connecting -> SessionStatus(session.step.labelRes(), DeliveryTone.PENDING)
    is SabSessionState.Connected -> when (mirror) {
        MirrorState.Idle, is MirrorState.ClusterOwnsScreen ->
            SessionStatus(R.string.dashboard_status_connected, DeliveryTone.SHOWN)
        is MirrorState.Projecting -> mirror.delivery.ui().let {
            SessionStatus(it.shortRes, it.tone, DeliveryDetail(it.textRes, trailLabelsOf(mirror.trail)))
        }
    }
}

/** One step alone says nothing the summary does not, and a gap would show a way that does not exist. */
private fun trailLabelsOf(trail: List<String>): List<Int> {
    val labels = trail.map { sectionLabelOf(it) ?: return emptyList() }
    return labels.filterIndexed { index, label -> index == 0 || label != labels[index - 1] }
        .takeIf { it.size > 1 }.orEmpty()
}

/** The part of the menu a page of the engine belongs to, or null for one that is outside it. */
@StringRes
internal fun sectionLabelOf(pageName: String): Int? = when (pageName) {
    "RootMenu" -> R.string.mirror_action_open_root_menu
    "MusicPage", "MusicLoadingPage", "MusicErrorPage" -> R.string.cluster_header_music
    "VolumePage" -> R.string.cluster_header_volume
    "NavMenu", "NavigationPage", "NavVoiceSearchPage" -> R.string.cluster_header_navigation
    "WeatherPage" -> R.string.cluster_header_weather
    "CallMenu", "CallPage", "CallDialPage" -> R.string.cluster_header_phone
    "MessageMenu", "MessagePage", "MessagePromptPage", "MessageReplyPage", "MessageComposePage",
    "MessageContactSelectPage" -> R.string.cluster_header_messages
    else -> null
}

/** Something the rider has to deal with first, so nothing that ends the session is offered. */
internal val MirrorState.isInterruption: Boolean
    get() = this is MirrorState.Projecting && when {
        page.alertRun != null -> true
        popUp != null -> popUp?.priority == PopUpPriority.INCOMING_CALL
        else -> page.content.isLiveCall
    }
