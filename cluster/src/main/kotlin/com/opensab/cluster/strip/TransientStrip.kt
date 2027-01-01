package com.opensab.cluster.strip

import com.opensab.cluster.PopUpBand
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlin.time.Duration

/**
 * What was in force when a strip was asked for.
 *
 * @property turn the [StripStage.turn].
 * @property choice the version of the rider's setting.
 * @property binding the player it comes from, or 0 for what comes from none.
 */
internal data class StripSeal(val turn: Long, val choice: Long, val binding: Long = 0)

/** For as long as [seal] is in force, and no longer. */
internal class StripOrder(val content: PopUpContent, val seal: StripSeal)

/**
 * A strip that is there for a moment. Between asking for it and showing it there is a wait, in which the
 * screen may go and come back or the rider may think again: what was asked before that is not shown after.
 */
internal class TransientStrip(
    private val function: PopUpFunction,
    private val band: PopUpBand,
    private val stage: StateFlow<StripStage>,
    private val capabilities: StateFlow<VehicleCapabilities>,
    /** The version of the setting right now. */
    private val choice: () -> Long,
    /** The player bound right now, or null without one. */
    private val binding: () -> Long? = { 0 }
) {
    private var isUp = false

    /**
     * What to ask with, or null when there is no room or no player. Room and turn come from one reading.
     *
     * Read it before the setting and whatever the text is written from: if any of it changes in between, the
     * seal is the old one and the order is dropped.
     */
    fun seal(): StripSeal? {
        val now = stage.value
        if (function !in now.room || !capabilities.value.supportsModals) return null
        return StripSeal(now.turn, choice(), binding() ?: return null)
    }

    /** Called from a `collectLatest`: whoever cancels it has to show something else or [drop] it. */
    suspend fun show(order: StripOrder, duration: Duration) {
        // Nothing may suspend between this line and the band: the engine could shut the room in there.
        if (order.seal != seal()) return drop()
        isUp = true
        band.show(function, order.content)
        delay(duration)
        drop()
    }

    fun drop() {
        if (!isUp) return
        isUp = false
        band.withdraw(function)
    }
}
