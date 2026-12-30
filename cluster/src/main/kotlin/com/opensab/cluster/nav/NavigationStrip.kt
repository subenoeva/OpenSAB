package com.opensab.cluster.nav

import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.icons.toProjectionIconId
import com.opensab.domain.nav.NavInstruction
import com.opensab.logging.Log
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.projection.ProjectionRejectedException
import com.opensab.sab.session.projection.ProjectionSupersededException
import com.opensab.sab.session.projection.ProjectionTimeoutException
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

    /** What is being written, without its requestId. A clearing is one with no [strip]. */
    private class InFlight(val strip: ProjectionFrame.PopUp?)

    private var inFlight: InFlight? = null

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
            // Apart from the writer, which hears of a new turn only once it is done with the old one.
            launch { instruction.collect { supersedeOldTurn() } }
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

    /** Whether the cluster of the motorcycle at [address] may still have a strip up. */
    fun mayBeUpOn(address: String): Boolean = address in mayBeUpOn.value

    /** Someone else took the strip down on that motorcycle, so its next session has nothing to clear. */
    fun onCleared(address: String) = mayBeUpOn.update { it - address }

    /** A popup is taking the band, and clearing the strip now would take the popup down. */
    fun giveWay() {
        mayBeUpOn.update { it - capabilities.vehicleAddress }
        forgetShown()
        setVisible(false)
    }

    /**
     * By content and not by the mere change, because the writer may have picked the new turn already. A
     * strip that has to go says nothing: what hides it may be a popup, which is the same command and is
     * waiting right behind.
     */
    private fun supersedeOldTurn() {
        val current = inFlight ?: return
        if (stage.value.visible && wanted() != current.strip) screenProjector.supersedePopUp()
    }

    /**
     * Brings the cluster to what it should show. On return it has, or it did not take it, or the write has
     * failed [ATTEMPTS] times.
     */
    suspend fun settle() = writing.withLock {
        repeat(ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_AFTER)
            pageWritten()
            if (write(wanted())) return@withLock
        }
    }

    /** Returns whether there is no point in trying again until something changes. */
    private suspend fun write(next: ProjectionFrame.PopUp?): Boolean {
        val vehicle = capabilities.vehicleAddress
        if (next == null) {
            if (vehicle !in mayBeUpOn.value || !capabilities.state.value.supportsModals) return true
            shown = null
            return inFlight(next) { screenProjector.clearBottomStrip() }
                .onSuccess { mayBeUpOn.update { it - vehicle } }
                .onFailure { Log.w(it, "Could not clear the navigation strip") }
                .isSettled()
        }
        if (next == shown) return true
        val epoch = stage.value.epoch
        mayBeUpOn.update { it + vehicle }
        // Sent before it is confirmed: if the Receipt never comes, either of the two may be up.
        shown = null
        return inFlight(next) { screenProjector.showBottomStrip(next.copy(requestId = requestIdGenerator.nextId())) }
            .onSuccess { if (epoch == stage.value.epoch) shown = next }
            .onFailure { Log.w(it, "Could not project the navigation strip") }
            .isSettled()
    }

    private suspend fun inFlight(strip: ProjectionFrame.PopUp?, write: suspend () -> Result<Receipt>): Result<Receipt> {
        inFlight = InFlight(strip)
        return try {
            write()
        } finally {
            inFlight = null
        }
    }

    /** The gateway has asked again for what the cluster did not answer, and a refusal would be repeated. */
    private fun Result<Receipt>.isSettled(): Boolean = when (exceptionOrNull()) {
        null, is ProjectionRejectedException, is ProjectionTimeoutException, is ProjectionSupersededException -> true
        else -> false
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
