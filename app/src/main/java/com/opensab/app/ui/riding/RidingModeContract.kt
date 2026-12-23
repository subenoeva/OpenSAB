package com.opensab.app.ui.riding

import com.opensab.app.ui.garage.RidingGarage
import com.opensab.cluster.garage.GarageView
import com.opensab.sab.protocol.assignment.FunctionId

data class RidingModeUiState(
    val stage: RidingStage = RidingStage.Connecting,
    val garage: RidingGarage = RidingGarage()
)

sealed interface RidingModeUiIntent {

    /**
     * [renderToken] names the frame the button was painted from, and for a call the one that was there
     * when the finger went down. The engine tells whether it is still about the same thing.
     * [pressedAt] is when the finger went down, on the clock of [System.nanoTime].
     */
    data class Press(val functionId: FunctionId, val renderToken: Long, val pressedAt: Long) : RidingModeUiIntent

    data class Select(val index: Int, val renderToken: Long, val pressedAt: Long) : RidingModeUiIntent

    /** The rider held [offer] for as long as it takes. It is the one drawn when the finger went down. */
    data class ConfirmGarage(val offer: GarageView) : RidingModeUiIntent

    /** Leaves the screen without pressing anything on the motorcycle. */
    data object Close : RidingModeUiIntent

    data object RequestHandover : RidingModeUiIntent
}

sealed interface RidingModeUiEvent {
    data object Close : RidingModeUiEvent
}
