package com.opensab.app.ui.dashboard

import androidx.annotation.StringRes
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.AlertRunId
import com.opensab.domain.music.MusicState
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.vehicle.KnownVehicle

data class DashboardUiState(
    val sessionState: SabSessionState = SabSessionState.Disconnected,
    val activeVehicle: KnownVehicle? = null,
    val musicState: MusicState = MusicState(),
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
    data object Disconnect : DashboardUiIntent

    /**
     * A tap on a mirrored zone, carrying the very press that zone stands for. [pressedAt] is when
     * the finger went down, on the clock of [System.nanoTime].
     */
    data class MirrorAction(
        val functionId: FunctionId,
        val renderToken: Long,
        val pressedAt: Long
    ) : DashboardUiIntent

    /** Cancel on a mirrored crash alert, naming the one that was drawn. It is not a cluster press. */
    data class CancelCrashAlert(val runId: AlertRunId) : DashboardUiIntent

    /** Dismiss on the outcome of a mirrored crash alert, which is not a way to cancel one. */
    data class DismissCrashAlert(val runId: AlertRunId) : DashboardUiIntent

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
