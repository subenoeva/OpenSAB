package com.opensab.app.ui.dashboard

import androidx.lifecycle.viewModelScope
import com.opensab.app.service.SessionLauncher
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.app.ui.garage.GarageTouch
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.app.ui.permissions.isAnsweringBlocked
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionAttemptId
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
    private val permissionStatusReader: PermissionStatusReader,
    private val garage: GarageTouch
) : BaseViewModel<DashboardUiState, DashboardUiIntent, DashboardUiEvent>(DashboardUiState()) {

    /** The connection [DashboardUiState.sessionGeneration] counts, told apart by identity. */
    private var shownSession: SabSessionState.Connected? = null
    private var disconnectedGeneration: Long? = null
    private var stoppedAttempt: SessionAttemptId? = null

    private var handover: Job? = null

    init {
        refreshPermissions()

        viewModelScope.launch {
            sabSessions.state.collect { session ->
                val isNew = session is SabSessionState.Connected && session !== shownSession
                shownSession = session as? SabSessionState.Connected
                // It keeps its attempt when it is lost again, and that recovery can be stopped too.
                if (shownSession != null) stoppedAttempt = null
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
            }
        }

        // It only paints, so it idles with the screen in the background. The session does not: a
        // disconnect is checked against it.
        viewModelScope.launch {
            projectionMirror.state.whileSubscribed().collect { mirror ->
                updateState { copy(mirrorState = mirror) }
            }
        }

        viewModelScope.launch {
            garage.panel.whileSubscribed().collect { panel -> updateState { copy(garage = panel) } }
        }

        viewModelScope.launch {
            crashAlertController.state.collect { alert ->
                // The controller of the session drops a disconnect that an alert overtook, and then the
                // rider has to be able to ask again.
                if (alert !is CrashAlertState.Idle) {
                    disconnectedGeneration = null
                    stoppedAttempt = null
                }
            }
        }
    }

    /** A door must not wait behind anything: it would open once the rider has given up on it. */
    override fun handleAtOnce(intent: DashboardUiIntent): Boolean {
        if (intent !is DashboardUiIntent.ConfirmGarage) return false
        garage.confirm(intent.offer)
        return true
    }

    override suspend fun handleIntent(intent: DashboardUiIntent) {
        when (intent) {
            is DashboardUiIntent.Disconnect -> disconnect(intent.sessionGeneration)
            is DashboardUiIntent.StopReconnecting -> stopReconnecting(intent.attempt)
            is DashboardUiIntent.ChooseGarage -> garage.choose(intent.id)
            is DashboardUiIntent.ConfirmGarage -> Unit // Done in handleAtOnce.
            is DashboardUiIntent.RequestHandover -> requestHandover(intent.sessionGeneration)
            is DashboardUiIntent.RefreshPermissions -> {
                refreshPermissions()
            }
            is DashboardUiIntent.OpenPermissions -> {
                sendEvent(DashboardUiEvent.NavigateToPermissions)
            }
        }
    }

    /** The session the rider was looking at, or null once it is over. */
    private fun sessionOf(generation: Long): SabSessionState.Connected? =
        shownSession?.takeIf { sabSessions.state.value === it && generation == currentState.sessionGeneration }

    /**
     * One at a time, whoever made the one that is out. It runs beside the other intents: the answer can
     * take as long as the motorcycle wants, and a confirmed disconnect must not wait for it.
     */
    private fun requestHandover(generation: Long) {
        if (sessionOf(generation) == null) {
            Timber.i("Handover request dropped: that session is over")
            return
        }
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
        val shown = sessionOf(generation)
        if (shown == null) {
            Timber.i("Disconnect dropped: that session is over")
            return
        }
        if (isSomethingMoreUrgent()) {
            Timber.i("Disconnect dropped: something more urgent came up")
            return
        }
        if (disconnectedGeneration == generation) return
        disconnectedGeneration = generation
        sessionLauncher.stop(SessionOrigin.DASHBOARD, confirmedFor = shown.attempt)
    }

    /** Like [disconnect], for a link that is being recovered. */
    private fun stopReconnecting(attempt: SessionAttemptId) {
        val session = sabSessions.state.value
        if (session !is SabSessionState.Connecting || !session.recovering || session.attempt != attempt) {
            Timber.i("Stop reconnecting dropped: that recovery is over")
            return
        }
        if (isSomethingMoreUrgent()) {
            Timber.i("Stop reconnecting dropped: something more urgent came up")
            return
        }
        if (stoppedAttempt == attempt) return
        stoppedAttempt = attempt
        sessionLauncher.stop(SessionOrigin.DASHBOARD, confirmedFor = attempt)
    }

    private fun isSomethingMoreUrgent(): Boolean =
        crashAlertController.state.value !is CrashAlertState.Idle || projectionMirror.state.value.isInterruption

    private fun refreshPermissions() {
        val granted = permissionEntries
            .filter { it.id == PermissionId.NOTIFICATION_ACCESS }
            .all { permissionStatusReader.statusOf(it) == PermissionStatus.GRANTED }

        val answeringBlocked = permissionStatusReader.isAnsweringBlocked(permissionEntries)

        updateState { copy(mediaAccessGranted = granted, answeringBlocked = answeringBlocked) }
    }
}
