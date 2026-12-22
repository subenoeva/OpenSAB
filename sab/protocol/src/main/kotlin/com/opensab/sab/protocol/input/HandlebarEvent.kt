package com.opensab.sab.protocol.input

import com.opensab.sab.protocol.assignment.FunctionId
import java.util.concurrent.atomic.AtomicLong

/** Display mode of the instrument cluster. */
enum class DashboardMode {
    /** The cluster's own screens; it boots here and discards every projection. */
    HU_MODE,

    /** The cluster renders projected frames and reports handlebar presses. */
    SAB_MODE
}

/**
 * Where a press came from. `BaseStateManager` reads it for one thing only: to refuse a touch that
 * would cancel a crash alert or open a door. **It never picks a different effect by source**: if it
 * did there would be two dispatch paths, and the app and the cluster could disagree.
 */
enum class InputSource { HANDLEBAR, MIRROR }

sealed interface HandlebarEvent {

    val timestamp: Long

    /**
     * Handlebar button press (codes 1..8), or the synthetic twin of one emitted by the in-app
     * mirror.
     */
    data class ButtonPressed(
        val functionId: FunctionId,
        val source: InputSource = InputSource.HANDLEBAR,
        override val timestamp: Long = System.currentTimeMillis(),
        val renderToken: Long? = null
    ) : HandlebarEvent {
        val sequence = nextSequence()

        companion object {
            /** Orders button creation and page mounts before either can queue asynchronous work. */
            private val sequenceCounter = AtomicLong()
            fun nextSequence(): Long = sequenceCounter.incrementAndGet()
        }
    }

    /**
     * The rider touched entry [index] of the list the in-app mirror was showing. The handlebar never
     * emits it: it only knows previous and next.
     *
     * [renderToken] is not optional as it is on a press. An index means nothing without the list it
     * was read from, and the token names the frame that carried that list.
     */
    data class ItemSelected(
        val index: Int,
        val renderToken: Long,
        override val timestamp: Long = System.currentTimeMillis()
    ) : HandlebarEvent {
        val sequence = ButtonPressed.nextSequence()
    }

    /** The cluster switched display mode (codes 9 and 10). */
    data class ModeChanged(
        val mode: DashboardMode,
        override val timestamp: Long = System.currentTimeMillis()
    ) : HandlebarEvent
}
