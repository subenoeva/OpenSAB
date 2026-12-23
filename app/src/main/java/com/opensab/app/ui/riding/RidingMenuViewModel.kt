package com.opensab.app.ui.riding

import androidx.lifecycle.viewModelScope
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.app.ui.dashboard.mirror.actionOn
import com.opensab.app.ui.garage.GarageTouch
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.input.InputDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * The menu holds no cursor and no page of its own: it paints what the engine mirrors and sends
 * back presses and selections, through the same dispatcher the handlebar arrives by. Each one is
 * checked again here against what is mounted now, and once more by the engine.
 */
@HiltViewModel
class RidingMenuViewModel @Inject constructor(
    private val sabSessions: SabSessions,
    private val projectionMirror: ProjectionMirror,
    private val inputDispatcher: InputDispatcher,
    private val garage: GarageTouch
) : BaseViewModel<RidingMenuUiState, RidingMenuUiIntent, Nothing>(
    RidingMenuUiState(ridingStageOf(sabSessions.state.value, projectionMirror.state.value))
) {

    private val stages: Flow<RidingStage> = combine(sabSessions.state, projectionMirror.state, ::ridingStageOf)

    init {
        viewModelScope.launch {
            stages
                .whileSubscribed()
                .collect { stage -> updateState { copy(stage = stage) } }
        }
        viewModelScope.launch {
            garage.riding(onPage = stages.map { it.garagePurpose != null }.distinctUntilChanged()).whileSubscribed().collect { garage -> updateState { copy(garage = garage) } }
        }
    }

    /** A door must not wait behind anything: it would open once the rider has given up on it. */
    override fun handleAtOnce(intent: RidingMenuUiIntent): Boolean {
        if (intent !is RidingMenuUiIntent.ConfirmGarage) return false
        val mounted = ridingStageOf(sabSessions.state.value, projectionMirror.state.value).garagePurpose
        if (mounted?.reference === intent.offer.reference) garage.confirm(intent.offer)
        return true
    }

    override suspend fun handleIntent(intent: RidingMenuUiIntent) {
        when (intent) {
            is RidingMenuUiIntent.Press -> press(intent.functionId, intent.renderToken, intent.pressedAt)

            is RidingMenuUiIntent.Select -> {
                val mirror = mirrorAt(intent.renderToken) ?: return
                val items = mirror.page.content as? MirrorContent.Items ?: return
                if (mirror.popUp != null || intent.index !in items.entries.indices) return
                inputDispatcher.injectMirrorSelection(intent.index, intent.renderToken, intent.pressedAt).logRefusal()
            }

            is RidingMenuUiIntent.ConfirmGarage -> Unit // Done in handleAtOnce.
        }
    }

    private suspend fun press(functionId: FunctionId, renderToken: Long, pressedAt: Long) {
        val action = mirrorAt(renderToken)?.actionOn(functionId) ?: return
        if (action.purpose != MirrorPurpose.Ordinary) return
        inputDispatcher.injectMirrorPress(functionId, renderToken, pressedAt).logRefusal()
    }

    /** What [renderToken] names, as long as it is a drawing of the page that is up. */
    private fun mirrorAt(renderToken: Long): MirrorState.Projecting? =
        projectionMirror.drawing(renderToken)
            ?.takeIf { ridingStageOf(sabSessions.state.value, projectionMirror.state.value) is RidingStage.Live }

    /** A touch that crossed with the cluster taking its screen back: the new state already says so. */
    private fun Result<Unit>.logRefusal() {
        onFailure { Timber.w(it, "Menu input refused") }
    }
}
