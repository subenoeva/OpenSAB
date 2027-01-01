package com.opensab.cluster.nav

import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.PopUpBand
import com.opensab.cluster.icons.toProjectionIconId
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.nav.NavInstruction
import com.opensab.domain.nav.route.RouteCue
import com.opensab.domain.nav.route.RouteInstructionWriter
import com.opensab.domain.settings.NavigationStripMode
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.minutes

/**
 * Keeps the next turn in the band under the page while the rider is on another one. It has no buttons
 * and takes no presses: the handlebar stays with the page.
 *
 * [com.opensab.cluster.BaseStateManager] owns it and says when it may be seen.
 */
class NavigationStrip(
    private val instruction: StateFlow<NavInstruction?>,
    private val capabilities: VehicleCapabilitiesHolder,
    private val band: PopUpBand,
    private val mode: StateFlow<NavigationStripMode> = MutableStateFlow(NavigationStripMode.ALWAYS),
    private val routeWriter: RouteInstructionWriter,
    /** What [routeWriter] writes in: the turn up is written again when it changes. */
    private val language: StateFlow<*>
) {

    /**
     * What makes a turn another one. The distance is of the same, but for the own route: how far is all
     * it has to say, so each figure is new. Its [route] has no language, and another one is the same turn.
     */
    private data class Turn(val maneuver: ManeuverType, val title: String, val street: String, val route: RouteCue?)

    private var visible = false

    /** The turn became another one less than [NEW_FOR] ago, whatever page there was meanwhile. */
    private var isNew = false
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        stop()
        job = scope.launch {
            launch {
                instruction.map { it?.let { turn -> Turn(turn.maneuver, turn.title, turn.streetName, turn.route) } }
                    .distinctUntilChanged()
                    .collectLatest { if (it == null) isNew = false else countNew() }
            }
            combine(instruction, capabilities.state, mode, language) { _, _, _, _ -> }.collect { publish() }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        isNew = false
        setVisible(false)
    }

    private suspend fun countNew() {
        isNew = true
        publish()
        delay(NEW_FOR)
        isNew = false
        publish()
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
        val isWanted = when (mode.value) {
            NavigationStripMode.ALWAYS -> true
            NavigationStripMode.WHEN_NEEDED -> isNew
            NavigationStripMode.OFF -> false
        }
        if (!isWanted) return null
        val turn = instruction.value?.let(routeWriter::write) ?: return null
        // The distance first: the band cuts the text off at some 28 characters.
        val text = navigationText(turn.distanceFormatted.ifBlank { turn.title }, turn.streetName)
        // The cluster accepts an arrow with no text and draws nothing.
        if (text.isEmpty()) return null
        return LiveScreenPresets.navigationStrip(text, turn.maneuver.toProjectionIconId())
    }

    private companion object {
        val NEW_FOR = 1.minutes
    }
}
