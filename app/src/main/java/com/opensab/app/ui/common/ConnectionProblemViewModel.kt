package com.opensab.app.ui.common

import androidx.lifecycle.viewModelScope
import com.opensab.app.service.SessionLauncher
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.app.ui.scan.ScanError
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionAttemptId
import com.opensab.sab.session.SessionFailure
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.vehicle.VehicleRepository
import com.opensab.sab.session.vehicle.defaultVehicleName
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

/** The way out the card offers for its problem. */
sealed interface ConnectionProblemAction {
    data object OpenBluetoothSettings : ConnectionProblemAction
    data object Retry : ConnectionProblemAction

    /** A retry the rider asked for, which may pair. */
    data object PairAgain : ConnectionProblemAction
}

internal fun connectionProblemAction(error: ScanError): ConnectionProblemAction = when (error) {
    // Both leave a pairing behind that only the rider can remove, and only there.
    ScanError.ClusterResetRequired, is ScanError.BondFailed -> ConnectionProblemAction.OpenBluetoothSettings
    ScanError.NotBonded -> ConnectionProblemAction.PairAgain
    else -> ConnectionProblemAction.Retry
}

/** [attempt] is the one that failed or, while [retrying], the one the retry asked for. */
data class ConnectionProblem(
    val vehicleName: String,
    val error: ScanError,
    val action: ConnectionProblemAction,
    val attempt: SessionAttemptId,
    val retrying: Boolean = false,
    /** Where the retry is; null until the controller tells. */
    val step: ConnectionStep? = null
)

sealed interface ConnectionProblemIntent {
    data object OpenBluetoothSettings : ConnectionProblemIntent
    data class RetryConnection(val attempt: SessionAttemptId) : ConnectionProblemIntent
    data class PairAgain(val attempt: SessionAttemptId) : ConnectionProblemIntent

    /** Closes the card. A retry under way goes on. */
    data class Dismiss(val attempt: SessionAttemptId) : ConnectionProblemIntent
}

sealed interface ConnectionProblemEvent {
    data object OpenBluetoothSettings : ConnectionProblemEvent
}

/**
 * The connection nobody was watching when it failed: one the receiver or the dashboard asked for.
 * The scan screen shows its own failures, so those are left out here, unless the connection had already
 * been made and lost: by then that screen had stopped following it. Null when there is nothing to
 * say. The address never leaves this class.
 */
@HiltViewModel
class ConnectionProblemViewModel @Inject constructor(
    private val sabSessions: SabSessions,
    private val vehicleRepository: VehicleRepository,
    private val sessionLauncher: SessionLauncher
) : BaseViewModel<ConnectionProblem?, ConnectionProblemIntent, ConnectionProblemEvent>(null) {

    /** The retry this card asked for. Compared by identity: each press is a different one. */
    private class Retry(val attempt: SessionAttemptId, val from: SessionFailure, val shown: ConnectionProblem) {

        /**
         * Whether somebody else has the word now. An [SabSessionState.Error] alone does not say so:
         * it is what was there when the rider pressed, and a new one comes with its own failure.
         */
        fun isOver(failure: SessionFailure?, state: SabSessionState): Boolean = when {
            failure != null && failure !== from -> true
            state is SabSessionState.Connecting -> state.attempt != attempt
            else -> state is SabSessionState.Connected || state is SabSessionState.Disconnected
        }

        fun card(state: SabSessionState): ConnectionProblem =
            shown.copy(attempt = attempt, retrying = true, step = (state as? SabSessionState.Connecting)?.step)
    }

    private val retry = MutableStateFlow<Retry?>(null)

    init {
        viewModelScope.launch {
            combine(sabSessions.failure, sabSessions.state, retry, ::Triple).collect { (failure, state, asked) ->
                if (asked != null && asked.isOver(failure, state)) {
                    end(asked)
                } else {
                    val card = asked?.card(state) ?: failure?.let { problemOf(it) }
                    updateState { card }
                }
            }
        }
        viewModelScope.launch {
            sabSessions.abandoned.collect { abandoned ->
                retry.value?.let { if (it.attempt == abandoned) end(it) }
            }
        }
    }

    override suspend fun handleIntent(intent: ConnectionProblemIntent) {
        when (intent) {
            is ConnectionProblemIntent.OpenBluetoothSettings -> sendEvent(ConnectionProblemEvent.OpenBluetoothSettings)
            is ConnectionProblemIntent.RetryConnection -> retryConnection(intent.attempt)
            is ConnectionProblemIntent.PairAgain -> retryConnection(intent.attempt)
            is ConnectionProblemIntent.Dismiss -> dismiss(intent.attempt)
        }
    }

    private suspend fun retryConnection(failed: SessionAttemptId) {
        if (retry.value != null) return
        val failure = sabSessions.failure.value?.takeIf { it.attempt == failed } ?: return
        val shown = problemOf(failure) ?: return
        val asked = Retry(SessionAttemptId.next(), failure, shown)
        retry.value = asked
        sessionLauncher.start(failure.macAddress, SessionOrigin.DASHBOARD, asked.attempt)
        // Once the controller has picked it up, the controller is the one that always ends it. It forgets
        // the old failure then, long before there is a stage: pairing and opening the link tell none.
        viewModelScope.launch {
            withTimeoutOrNull(START_LIMIT) {
                combine(sabSessions.state, sabSessions.failure) { state, current ->
                    state.attempt == asked.attempt || current !== asked.from
                }.first { it }
            } ?: end(asked)
        }
    }

    private fun dismiss(attempt: SessionAttemptId) {
        val asked = retry.value?.takeIf { it.attempt == attempt }
        // Before the retry goes, or the card would be back with the failure it came from.
        sabSessions.dismissFailure(asked?.from?.attempt ?: attempt)
        if (asked != null) end(asked)
    }

    private fun end(asked: Retry) {
        retry.compareAndSet(asked, null)
    }

    private suspend fun problemOf(failure: SessionFailure): ConnectionProblem? {
        if (failure.origin == SessionOrigin.SCANNER && !failure.afterConnected) return null
        val error = connectionErrorOf(failure.cause)
        return ConnectionProblem(
            vehicleName = vehicleRepository.getVehicle(failure.macAddress)?.displayName ?: defaultVehicleName(""),
            error = error,
            action = connectionProblemAction(error),
            attempt = failure.attempt
        )
    }

    private companion object {
        /** How long a retry may go without the controller picking it up. */
        val START_LIMIT = 10.seconds
    }
}
