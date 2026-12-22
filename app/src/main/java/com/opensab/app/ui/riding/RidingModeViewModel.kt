package com.opensab.app.ui.riding

import androidx.lifecycle.viewModelScope
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.app.ui.dashboard.mirror.actionOn
import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.input.InputDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Riding mode holds no cursor and no page of its own: it paints what the engine mirrors and sends
 * back presses and selections, through the same dispatcher the handlebar arrives by. Each one is
 * checked again here against what is mounted now, and once more by the engine.
 */
@HiltViewModel
class RidingModeViewModel @Inject constructor(
    private val sabSessions: SabSessions,
    private val projectionMirror: ProjectionMirror,
    private val inputDispatcher: InputDispatcher,
    private val crashAlertController: CrashAlertController,
    private val handoverCoordinator: ClusterHandoverCoordinator
) : BaseViewModel<RidingModeUiState, RidingModeUiIntent, RidingModeUiEvent>(
    RidingModeUiState(
        stage = ridingStageOf(sabSessions.state.value, projectionMirror.state.value),
        alert = crashAlertController.alert.value
    )
) {

    init {
        viewModelScope.launch {
            combine(sabSessions.state, projectionMirror.state, ::ridingStageOf)
                .whileSubscribed()
                .collect { stage -> updateState { copy(stage = stage) } }
        }
        viewModelScope.launch {
            crashAlertController.alert.whileSubscribed().collect { alert -> updateState { copy(alert = alert) } }
        }
    }

    /** Straight to the alert: a handover the motorcycle has not answered yet cannot hold it up. */
    override fun handleAtOnce(intent: RidingModeUiIntent): Boolean {
        if (intent !is RidingModeUiIntent.CancelAlert) return false
        crashAlertController.cancelIfCurrent(intent.runId)
        return true
    }

    override suspend fun handleIntent(intent: RidingModeUiIntent) {
        when (intent) {
            is RidingModeUiIntent.Press -> press(intent.functionId, intent.renderToken, intent.pressedAt)

            is RidingModeUiIntent.Select -> {
                val mirror = mirrorAt(intent.renderToken) ?: return
                val items = mirror.page.content as? MirrorContent.Items ?: return
                if (mirror.popUp != null || intent.index !in items.entries.indices) return
                inputDispatcher.injectMirrorSelection(intent.index, intent.renderToken, intent.pressedAt).logRefusal()
            }

            is RidingModeUiIntent.CancelAlert -> Unit // Done in handleAtOnce.

            is RidingModeUiIntent.Back -> when (val back = currentState.stage.back(alertUp = isAlertUp())) {
                is RidingBack.Press -> press(back.functionId, back.renderToken, intent.pressedAt)
                RidingBack.Close -> sendEvent(RidingModeUiEvent.Close)
                RidingBack.Stay -> Unit
            }

            RidingModeUiIntent.Close -> sendEvent(RidingModeUiEvent.Close)

            RidingModeUiIntent.RequestHandover ->
                handoverCoordinator.requestClusterHandover().onFailure { error ->
                    Timber.w(error, "Could not ask the cluster for the screen")
                }
        }
    }

    private fun isAlertUp(): Boolean = crashAlertController.alert.value.state !is CrashAlertState.Idle

    private suspend fun press(functionId: FunctionId, renderToken: Long, pressedAt: Long) {
        val action = mirrorAt(renderToken)?.actionOn(functionId) ?: return
        if (action.purpose != MirrorPurpose.Ordinary) return
        inputDispatcher.injectMirrorPress(functionId, renderToken, pressedAt).logRefusal()
    }

    /** What is mounted right now, as long as it is still the frame [renderToken] names. */
    private fun mirrorAt(renderToken: Long): MirrorState.Projecting? =
        (ridingStageOf(sabSessions.state.value, projectionMirror.state.value) as? RidingStage.Live)
            ?.mirror
            ?.takeIf { it.renderToken == renderToken }

    /** A touch that crossed with the cluster taking its screen back: the new state already says so. */
    private fun Result<Unit>.logRefusal() {
        onFailure { Timber.w(it, "Riding mode input refused") }
    }
}
