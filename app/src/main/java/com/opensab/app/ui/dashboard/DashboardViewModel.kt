package com.opensab.app.ui.dashboard

import androidx.lifecycle.viewModelScope
import com.opensab.app.service.SessionLauncher
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionOrigin
import dagger.hilt.android.lifecycle.HiltViewModel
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
            crashAlertController.alert.whileSubscribed().collect { alert -> updateState { copy(alert = alert) } }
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
            is DashboardUiIntent.RequestHandover -> {
                Timber.i("Rider asked the cluster to hand the screen over")
                handoverCoordinator.requestClusterHandover().onFailure { error ->
                    Timber.w(error, "Could not ask the cluster for the screen")
                }
            }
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
     * Ends the session the rider confirmed, once. The service is told to stop and not which session, so
     * one that took its place since the question was asked must not reach it.
     */
    private fun disconnect(generation: Long) {
        val shown = shownSession
        if (shown == null || sabSessions.state.value !== shown || generation != currentState.sessionGeneration) {
            Timber.i("Disconnect dropped: that session is over")
            return
        }
        if (disconnectedGeneration == generation) return
        disconnectedGeneration = generation
        sessionLauncher.stop(SessionOrigin.DASHBOARD)
    }

    private fun refreshPermissions() {
        val granted = permissionEntries
            .filter { it.id == PermissionId.NOTIFICATION_ACCESS }
            .all { permissionStatusReader.statusOf(it) == PermissionStatus.GRANTED }

        updateState { copy(mediaAccessGranted = granted) }
    }
}
