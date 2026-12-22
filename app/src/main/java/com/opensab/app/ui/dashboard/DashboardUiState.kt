package com.opensab.app.ui.dashboard

import androidx.annotation.StringRes
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.vehicle.KnownVehicle

data class DashboardUiState(
    val sessionState: SabSessionState = SabSessionState.Disconnected,
    val activeVehicle: KnownVehicle? = null,
    /** Which connection this is, counted by the ViewModel. It names nothing outside of it. */
    val sessionGeneration: Long = 0,
    val mirrorState: MirrorState = MirrorState.Idle,

    /** From the controller that owns it, not from the mirror: it goes on whatever the cluster shows. */
    val alert: AlertSnapshot = AlertSnapshot.NONE,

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

    /** Cancel on a crash alert, naming the one that was drawn. It is not a cluster press. */
    data class CancelCrashAlert(val runId: AlertRunId) : DashboardUiIntent

    /** The rider asking the cluster to hand the screen over. Never implicit. */
    data object RequestHandover : DashboardUiIntent

    /** Sent on ON_RESUME. */
    data object RefreshPermissions : DashboardUiIntent
    data object OpenPermissions : DashboardUiIntent
    data object OpenRidingMode : DashboardUiIntent
}

sealed interface DashboardUiEvent {
    data object NavigateToScan : DashboardUiEvent
    data object NavigateToPermissions : DashboardUiEvent
    data object NavigateToRidingMode : DashboardUiEvent
    data class ShowToast(@StringRes val messageResId: Int) : DashboardUiEvent
}
