package com.opensab.app.ui.riding

import com.opensab.cluster.safety.CrashAlertState
import com.opensab.sab.protocol.assignment.FunctionId

data class RidingModeUiState(
    val stage: RidingStage = RidingStage.Connecting,
    /** From the controller that owns it, not from the page: it is what the cancel button acts on. */
    val alert: CrashAlertState = CrashAlertState.Idle
)

sealed interface RidingModeUiIntent {

    /** [renderToken] names the frame the button was painted from; a later one makes it void. */
    data class Press(val functionId: FunctionId, val renderToken: Long) : RidingModeUiIntent

    data class Select(val index: Int, val renderToken: Long) : RidingModeUiIntent

    /**
     * The button that says so, and nothing else, ends an alert. [shown] is what the rider was
     * looking at: an alert that has moved on to something else is left alone.
     */
    data class CancelAlert(val shown: CrashAlertState) : RidingModeUiIntent

    /** The system back gesture. */
    data object Back : RidingModeUiIntent

    /** The close button: leaves the screen without pressing anything on the motorcycle. */
    data object Close : RidingModeUiIntent

    data object RequestHandover : RidingModeUiIntent
}

sealed interface RidingModeUiEvent {
    data object Close : RidingModeUiEvent
}
