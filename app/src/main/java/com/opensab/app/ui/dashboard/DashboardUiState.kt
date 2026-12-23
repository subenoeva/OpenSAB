package com.opensab.app.ui.dashboard

import androidx.annotation.StringRes
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.vehicle.KnownVehicle

data class DashboardUiState(
    val sessionState: SabSessionState = SabSessionState.Disconnected,
    val activeVehicle: KnownVehicle? = null,
    /** Which connection this is, counted by the ViewModel. It names nothing outside of it. */
    val sessionGeneration: Long = 0,
    val mirrorState: MirrorState = MirrorState.Idle,

    /**
     * Defaults to `true`, unlike [com.opensab.app.ui.scan.VehicleScanUiState.blePermissionsGranted]: the
     * card **appears** when the grant is missing, so a `false` default would flash it on a phone
     * that has it. `init` corrects it before there is a collector, so the default only governs
     * previews.
     */
    val mediaAccessGranted: Boolean = true
)

sealed interface DashboardUiIntent {
    /** Confirmed for the session with this [sessionGeneration], and void for any other. */
    data class Disconnect(val sessionGeneration: Long) : DashboardUiIntent

    /** The rider asking the cluster to hand the screen over. Never implicit. */
    data object RequestHandover : DashboardUiIntent

    /** Sent on ON_RESUME. */
    data object RefreshPermissions : DashboardUiIntent
    data object OpenPermissions : DashboardUiIntent
    data object OpenRidingMode : DashboardUiIntent
}

sealed interface DashboardUiEvent {
    data object NavigateToPermissions : DashboardUiEvent
    data object NavigateToRidingMode : DashboardUiEvent
    data class ShowToast(@StringRes val messageResId: Int) : DashboardUiEvent
}
