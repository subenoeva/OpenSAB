package com.opensab.app.ui.dashboard

import androidx.annotation.StringRes
import com.opensab.app.ui.garage.GaragePanel
import com.opensab.cluster.garage.GarageView
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SessionAttemptId
import com.opensab.sab.session.vehicle.KnownVehicle

data class DashboardUiState(
    val sessionState: SabSessionState = SabSessionState.Disconnected,
    val activeVehicle: KnownVehicle? = null,
    /** Which connection this is, counted by the ViewModel. It names nothing outside of it. */
    val sessionGeneration: Long = 0,
    val mirrorState: MirrorState = MirrorState.Idle,

    /** Null when there is nothing to open: no session, no action set up, or something more urgent. */
    val garage: GaragePanel? = null,

    /**
     * Defaults to `true`, unlike [com.opensab.app.ui.scan.VehicleScanUiState.blePermissionsGranted]: the
     * card **appears** when the grant is missing, so a `false` default would flash it on a phone
     * that has it. `init` corrects it before there is a collector, so the default only governs
     * previews.
     */
    val mediaAccessGranted: Boolean = true,

    /** Calls are shown and Android would not let them be answered. */
    val answeringBlocked: Boolean = false
)

sealed interface DashboardUiIntent {
    /** Confirmed for the session with this [sessionGeneration], and void for any other. */
    data class Disconnect(val sessionGeneration: Long) : DashboardUiIntent

    /** Gives up on the lost link that [attempt] is trying to get back, and on no other. */
    data class StopReconnecting(val attempt: SessionAttemptId) : DashboardUiIntent

    /** The rider asking the cluster of the session with this [sessionGeneration], and no other, for the screen. Never implicit. */
    data class RequestHandover(val sessionGeneration: Long) : DashboardUiIntent

    data class ChooseGarage(val id: String) : DashboardUiIntent

    /** The rider held [offer] for as long as it takes. It is the one drawn when the finger went down. */
    data class ConfirmGarage(val offer: GarageView) : DashboardUiIntent

    /** Sent on ON_RESUME. */
    data object RefreshPermissions : DashboardUiIntent
    data object OpenPermissions : DashboardUiIntent
}

sealed interface DashboardUiEvent {
    data object NavigateToPermissions : DashboardUiEvent
    data class ShowToast(@StringRes val messageResId: Int) : DashboardUiEvent
}
