package com.opensab.cluster.nav

import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.PopUpBand
import com.opensab.cluster.icons.toProjectionIconId
import com.opensab.domain.nav.NavInstruction
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the next turn in the band under the page while the rider is on another one. It has no buttons
 * and takes no presses: the handlebar stays with the page.
 *
 * [com.opensab.cluster.BaseStateManager] owns it and says when it may be seen.
 */
class NavigationStrip(
    private val instruction: StateFlow<NavInstruction?>,
    private val capabilities: VehicleCapabilitiesHolder,
    private val band: PopUpBand
) {

    private var visible = false
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        stop()
        job = scope.launch {
            combine(instruction, capabilities.state) { _, _ -> }.collect { publish() }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        setVisible(false)
    }

    fun setVisible(visible: Boolean) {
        if (this.visible == visible) return
        this.visible = visible
        publish()
    }

    private fun publish() {
        val turn = wanted()
        if (turn == null) band.withdraw(PopUpFunction.NAVIGATION) else band.show(PopUpFunction.NAVIGATION, turn)
    }

    private fun wanted(): PopUpContent? {
        if (!visible || !capabilities.state.value.supportsModals) return null
        val turn = instruction.value ?: return null
        // The distance first: the band cuts the text off at some 28 characters.
        val text = navigationText(turn.distanceFormatted.ifBlank { turn.title }, turn.streetName)
        // The cluster accepts an arrow with no text and draws nothing.
        if (text.isEmpty()) return null
        return LiveScreenPresets.navigationStrip(text, turn.maneuver.toProjectionIconId())
    }
}
