package com.opensab.app.ui.riding

import androidx.lifecycle.viewModelScope
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.input.InputDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/**
 * Riding mode holds no cursor and no page of its own: it paints what the engine mirrors and sends
 * back presses and selections, through the same dispatcher the handlebar arrives by.
 */
@HiltViewModel
class RidingModeViewModel @Inject constructor(
    sabSessions: SabSessions,
    projectionMirror: ProjectionMirror,
    private val inputDispatcher: InputDispatcher,
    private val handoverCoordinator: ClusterHandoverCoordinator
) : BaseViewModel<RidingModeUiState, RidingModeUiIntent, RidingModeUiEvent>(
    RidingModeUiState(ridingStageOf(sabSessions.state.value, projectionMirror.state.value))
) {

    init {
        viewModelScope.launch {
            combine(sabSessions.state, projectionMirror.state, ::ridingStageOf)
                .whileSubscribed()
                .collect { stage -> updateState { copy(stage = stage) } }
        }
    }

    override suspend fun handleIntent(intent: RidingModeUiIntent) {
        when (intent) {
            is RidingModeUiIntent.Press ->
                inputDispatcher.injectMirrorPress(intent.functionId, intent.renderToken).logRefusal()

            is RidingModeUiIntent.Select ->
                inputDispatcher.injectMirrorSelection(intent.index, intent.renderToken).logRefusal()

            RidingModeUiIntent.Back -> when (val back = currentState.stage.back()) {
                is RidingBack.Press ->
                    inputDispatcher.injectMirrorPress(back.functionId, back.renderToken).logRefusal()
                RidingBack.Close -> sendEvent(RidingModeUiEvent.Close)
            }

            RidingModeUiIntent.Close -> sendEvent(RidingModeUiEvent.Close)

            RidingModeUiIntent.RequestHandover ->
                handoverCoordinator.requestClusterHandover().onFailure { error ->
                    Timber.w(error, "Could not ask the cluster for the screen")
                }
        }
    }

    /** A touch that crossed with the cluster taking its screen back: the new state already says so. */
    private fun Result<Unit>.logRefusal() {
        onFailure { Timber.w(it, "Riding mode input refused") }
    }
}
