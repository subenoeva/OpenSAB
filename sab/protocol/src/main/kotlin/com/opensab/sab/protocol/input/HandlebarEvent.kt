// SPDX-License-Identifier: GPL-3.0-or-later
// With an additional permission under section 7 for the Apple App Store: see APP-STORE-PERMISSION.md

package com.opensab.sab.protocol.input

import com.opensab.sab.protocol.assignment.FunctionId

/** Display mode of the instrument cluster. */
enum class DashboardMode {
    /** The cluster's own screens; it boots here and discards every projection. */
    HU_MODE,

    /** The cluster renders projected frames and reports handlebar presses. */
    SAB_MODE
}

/**
 * Where a press came from. `BaseStateManager` reads it for one thing only: to refuse a touch made on
 * something that is no longer there, or one that would cancel a crash alert or open a door. **It never
 * picks a different effect by source**: if it did there would be two dispatch paths, and the app and the
 * cluster could disagree.
 */
enum class InputSource { HANDLEBAR, MIRROR }

sealed interface HandlebarEvent {

    val timestamp: Long

    /**
     * Handlebar button press (codes 1..8), or the synthetic twin of one emitted by the in-app
     * mirror.
     *
     * @property pressedAt when the rider made it, on the clock of [System.nanoTime]. It decides what
     *   they were looking at, so a press that waits anywhere before getting here must carry the
     *   moment of the finger and not the one of its delivery. A handlebar press is made when its
     *   notification is read: the session reads those in order, ahead of any answer that came later.
     */
    data class ButtonPressed(
        val functionId: FunctionId,
        val source: InputSource = InputSource.HANDLEBAR,
        override val timestamp: Long = System.currentTimeMillis(),
        val renderToken: Long? = null,
        val pressedAt: Long = System.nanoTime()
    ) : HandlebarEvent

    /**
     * The rider touched entry [index] of the list the in-app mirror was showing. The handlebar never
     * emits it: it only knows previous and next.
     *
     * [renderToken] is not optional as it is on a press. An index means nothing without the list it
     * was read from, and the token names the frame that carried that list.
     *
     * [pressedAt] is when the finger touched the entry, as in [ButtonPressed.pressedAt]. It has no
     * default: the moment this is built is the wrong answer.
     */
    data class ItemSelected(
        val index: Int,
        val renderToken: Long,
        val pressedAt: Long,
        override val timestamp: Long = System.currentTimeMillis()
    ) : HandlebarEvent

    /** The cluster switched display mode (codes 9 and 10). */
    data class ModeChanged(
        val mode: DashboardMode,
        override val timestamp: Long = System.currentTimeMillis()
    ) : HandlebarEvent
}
