package com.opensab.app.ui.riding

import com.opensab.sab.protocol.assignment.FunctionId

data class RidingModeUiState(
    val stage: RidingStage = RidingStage.Connecting
)

sealed interface RidingModeUiIntent {

    /**
     * [renderToken] names the frame the button was painted from, and for a call the one that was there
     * when the finger went down. The engine tells whether it is still about the same thing.
     * [pressedAt] is when the finger went down, on the clock of [System.nanoTime].
     */
    data class Press(val functionId: FunctionId, val renderToken: Long, val pressedAt: Long) : RidingModeUiIntent

    data class Select(val index: Int, val renderToken: Long, val pressedAt: Long) : RidingModeUiIntent

    /** Leaves the screen without pressing anything on the motorcycle. */
    data object Close : RidingModeUiIntent

    data object RequestHandover : RidingModeUiIntent
}

sealed interface RidingModeUiEvent {
    data object Close : RidingModeUiEvent
}
