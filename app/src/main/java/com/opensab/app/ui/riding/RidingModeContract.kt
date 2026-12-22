package com.opensab.app.ui.riding

import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.sab.protocol.assignment.FunctionId

data class RidingModeUiState(
    val stage: RidingStage = RidingStage.Connecting,
    /** From the controller that owns it, not from the page: it goes on when the motorcycle is lost. */
    val alert: AlertSnapshot = AlertSnapshot.NONE
)

sealed interface RidingModeUiIntent {

    /** [renderToken] names the frame the button was painted from; a later one makes it void. */
    data class Press(val functionId: FunctionId, val renderToken: Long) : RidingModeUiIntent

    data class Select(val index: Int, val renderToken: Long) : RidingModeUiIntent

    /** The button that says so, and nothing else, ends an alert: the one it was drawn for. */
    data class CancelAlert(val runId: AlertRunId) : RidingModeUiIntent

    /** The system back gesture. */
    data object Back : RidingModeUiIntent

    /** The close button: leaves the screen without pressing anything on the motorcycle. */
    data object Close : RidingModeUiIntent

    data object RequestHandover : RidingModeUiIntent
}

sealed interface RidingModeUiEvent {
    data object Close : RidingModeUiEvent
}
