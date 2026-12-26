package com.opensab.cluster.nav

import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.icons.toProjectionIconId
import com.opensab.domain.nav.NavInstruction
import com.opensab.logging.Log
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps the next turn in the band under the page while the rider is on another one.
 *
 * The band is where the cluster draws a popup, and it stays until it is told otherwise. This is not a
 * popup of [com.opensab.cluster.PopupManager] though: those own every press until they are dismissed,
 * and the strip must leave the handlebar to the page.
 *
 * [com.opensab.cluster.BaseStateManager] owns it and says when it may be seen. Only the latest turn is
 * written, one write at a time, and never the same one twice.
 *
 * @param pageWritten returns once the page has nothing left to write, so that an alert goes out before
 *   the strip it takes down.
 */
class NavigationStrip(
    private val instruction: StateFlow<NavInstruction?>,
    private val capabilities: VehicleCapabilitiesHolder,
    private val screenProjector: ScreenProjector,
    private val requestIdGenerator: RequestIdGenerator,
    private val pageWritten: suspend () -> Unit
) {

    /** [epoch] moves when what the cluster shows stops being known, which has to wake the writer too. */
    private data class Stage(val visible: Boolean = false, val epoch: Int = 0)

    private val stage = MutableStateFlow(Stage())
    private val writing = Mutex()
    private var job: Job? = null

    /** What the cluster accepted last, or null if that is nothing or not known. */
    private var shown: ProjectionFrame.PopUp? = null

    /**
     * The motorcycles whose cluster may still have a strip up, by address. It outlives the session on
     * purpose: a link that drops takes the chance to clear it along, and the next session with that same
     * motorcycle has to do it.
     */
    private val mayBeUpOn = MutableStateFlow(emptySet<String?>())

    fun start(scope: CoroutineScope) {
        stop()
        job = scope.launch {
            combine(instruction, capabilities.state, stage) { _, _, _ -> }.conflate().collect { settle() }
        }
    }

    /** Writes nothing: the link may be gone already. */
    fun stop() {
        job?.cancel()
        job = null
        forgetShown()
        setVisible(false)
    }

    fun setVisible(visible: Boolean) = stage.update { it.copy(visible = visible) }

    /** The cluster may have lost the strip, so it is written again if it still has to be there. */
    fun forgetShown() {
        shown = null
        stage.update { it.copy(epoch = it.epoch + 1) }
    }

    /** A popup is taking the band, and clearing the strip now would take the popup down. */
    fun giveWay() {
        mayBeUpOn.update { it - capabilities.vehicleAddress }
        forgetShown()
        setVisible(false)
    }

    /** Brings the cluster to what it should show. On return it has, or has failed [ATTEMPTS] times. */
    suspend fun settle() = writing.withLock {
        repeat(ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_AFTER)
            pageWritten()
            if (write(wanted())) return@withLock
        }
    }

    private suspend fun write(next: ProjectionFrame.PopUp?): Boolean {
        val vehicle = capabilities.vehicleAddress
        if (next == null) {
            if (vehicle !in mayBeUpOn.value || !capabilities.state.value.supportsModals) return true
            shown = null
            return screenProjector.clearBottomStrip()
                .onSuccess { mayBeUpOn.update { it - vehicle } }
                .onFailure { Log.w(it, "Could not clear the navigation strip") }
                .isSuccess
        }
        if (next == shown) return true
        val epoch = stage.value.epoch
        mayBeUpOn.update { it + vehicle }
        // Sent before it is confirmed: if the Receipt never comes, either of the two may be up.
        shown = null
        return screenProjector.showBottomStrip(next.copy(requestId = requestIdGenerator.nextId()))
            .onSuccess { if (epoch == stage.value.epoch) shown = next }
            .onFailure { Log.w(it, "Could not project the navigation strip") }
            .isSuccess
    }

    private fun wanted(): ProjectionFrame.PopUp? {
        if (!stage.value.visible || !capabilities.state.value.supportsModals) return null
        val turn = instruction.value ?: return null
        // The distance first: the band cuts the text off at some 28 characters.
        val text = listOf(turn.distanceFormatted.ifBlank { turn.title }, turn.streetName)
            .filter { it.isNotBlank() }
            .joinToString(" - ")
        // The cluster accepts an arrow with no text and draws nothing.
        if (text.isEmpty()) return null
        return LiveScreenPresets.navigationStrip(UNNUMBERED, text, turn.maneuver.toProjectionIconId())
    }

    private companion object {
        const val ATTEMPTS = 3
        val RETRY_AFTER = 1.seconds

        /** Two strips are compared without their requestId, which is only given to the one written. */
        const val UNNUMBERED = 0
    }
}
