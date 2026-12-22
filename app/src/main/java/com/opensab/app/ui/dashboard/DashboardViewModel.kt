package com.opensab.app.ui.dashboard

import androidx.lifecycle.viewModelScope
import com.opensab.app.service.SessionLauncher
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.coroutines.runCatchingCancellable
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/** Owns the live dashboard: the session, a summary of what the cluster shows and any crash alert. */
@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val handoverCoordinator: ClusterHandoverCoordinator,
    private val sabSessions: SabSessions,
    /** The single door into a session: this screen never disconnects one itself. */
    private val sessionLauncher: SessionLauncher,
    private val projectionMirror: ProjectionMirror,
    private val crashAlertController: CrashAlertController,
    private val permissionEntries: List<PermissionEntry>,
    private val permissionStatusReader: PermissionStatusReader
) : BaseViewModel<DashboardUiState, DashboardUiIntent, DashboardUiEvent>(
    DashboardUiState(alert = crashAlertController.alert.value)
) {

    /** The connection [DashboardUiState.sessionGeneration] counts, told apart by identity. */
    private var shownSession: SabSessionState.Connected? = null
    private var disconnectedGeneration: Long? = null

    private var handover: Job? = null

    init {
        refreshPermissions()

        // Deliberately NOT whileSubscribed(): this observer navigates back to the scan screen when
        // the link dies on its own. Stopping it while nothing is subscribed would strand the rider
        // on a dashboard that is no longer talking to anything.
        viewModelScope.launch {
            var wasConnected = false
            sabSessions.state.collect { session ->
                val connected = session is SabSessionState.Connected
                val isNew = session is SabSessionState.Connected && session !== shownSession
                shownSession = session as? SabSessionState.Connected
                updateState {
                    copy(
                        sessionState = session,
                        sessionGeneration = if (isNew) sessionGeneration + 1 else sessionGeneration,
                        // Keep the last known motorcycle on screen while the link drops: the
                        // dashboard would otherwise blank out its identity mid-ride.
                        activeVehicle = (session as? SabSessionState.Connected)?.vehicle
                            ?: activeVehicle
                    )
                }
                // Covers the rider disconnecting and the link dying on its own alike, so the
                // Disconnect intent does not have to emit the event itself.
                if (wasConnected && !connected) {
                    sendEvent(DashboardUiEvent.NavigateToScan)
                }
                wasConnected = connected
            }
        }

        // Unlike the session observer, this one only paints and navigates nowhere, so there is no
        // point in it running with the screen in the background.
        viewModelScope.launch {
            projectionMirror.state.whileSubscribed().collect { mirror ->
                updateState { copy(mirrorState = mirror) }
            }
        }

        viewModelScope.launch {
            crashAlertController.alert.collect { alert ->
                // The controller of the session drops a disconnect that an alert overtook, and then the
                // rider has to be able to ask again.
                if (alert.state !is CrashAlertState.Idle) disconnectedGeneration = null
                updateState { copy(alert = alert) }
            }
        }
    }

    /** Straight to the alert: a pending handover or a cluster that took its screen back cannot stop it. */
    override fun handleAtOnce(intent: DashboardUiIntent): Boolean {
        if (intent !is DashboardUiIntent.CancelCrashAlert) return false
        crashAlertController.cancelIfCurrent(intent.runId)
        return true
    }

    override suspend fun handleIntent(intent: DashboardUiIntent) {
        when (intent) {
            is DashboardUiIntent.Disconnect -> disconnect(intent.sessionGeneration)
            is DashboardUiIntent.CancelCrashAlert -> Unit // Done in handleAtOnce.
            is DashboardUiIntent.RequestHandover -> requestHandover()
            is DashboardUiIntent.RefreshPermissions -> {
                refreshPermissions()
            }
            is DashboardUiIntent.OpenPermissions -> {
                sendEvent(DashboardUiEvent.NavigateToPermissions)
            }
            is DashboardUiIntent.OpenRidingMode -> {
                sendEvent(DashboardUiEvent.NavigateToRidingMode)
            }
        }
    }

    /**
     * One at a time, whoever made the one that is out. It runs beside the other intents: the answer can
     * take as long as the motorcycle wants, and a confirmed disconnect must not wait for it.
     */
    private fun requestHandover() {
        val pending = (projectionMirror.state.value as? MirrorState.ClusterOwnsScreen)?.handoverPending == true
        if (pending || handover?.isActive == true) {
            Timber.i("Handover request dropped: one is already out")
            return
        }
        Timber.i("Rider asked the cluster to hand the screen over")
        handover = viewModelScope.launch {
            runCatchingCancellable { handoverCoordinator.requestClusterHandover().getOrThrow() }
                .onFailure { Timber.w(it, "Could not ask the cluster for the screen") }
        }
    }

    /**
     * Ends the session the rider confirmed, once. The order names it, because it still has to get to
     * the controller, which checks again as it closes.
     */
    private fun disconnect(generation: Long) {
        val shown = shownSession
        if (shown == null || sabSessions.state.value !== shown || generation != currentState.sessionGeneration) {
            Timber.i("Disconnect dropped: that session is over")
            return
        }
        if (crashAlertController.state.value !is CrashAlertState.Idle || projectionMirror.state.value.isInterruption) {
            Timber.i("Disconnect dropped: something more urgent came up")
            return
        }
        if (disconnectedGeneration == generation) return
        disconnectedGeneration = generation
        sessionLauncher.stop(SessionOrigin.DASHBOARD, confirmedFor = shown.attempt)
    }

    private fun refreshPermissions() {
        val granted = permissionEntries
            .filter { it.id == PermissionId.NOTIFICATION_ACCESS }
            .all { permissionStatusReader.statusOf(it) == PermissionStatus.GRANTED }

        updateState { copy(mediaAccessGranted = granted) }
    }
}
