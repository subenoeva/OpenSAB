package com.opensab.app.ui.common

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/**
 * When the finger behind a click went down, on the clock of [System.nanoTime].
 *
 * `onClick` runs when the finger lifts and the main thread gets to it, and by then the screen may
 * say something else. Remember one per button, put [touchInstant] on it and call [take] in the
 * `onClick`.
 */
class TouchInstant(private val now: () -> Long = System::nanoTime) {

    private var downAt: Long? = null

    /** [uptimeMillis] is the time of the touch event, which counts from the same origin as [now]. */
    fun down(uptimeMillis: Long) {
        downAt = uptimeMillis * NANOS_PER_MILLI
    }

    fun released() {
        downAt = null
    }

    /** The touch behind this click. TalkBack and keyboards click without one: that is made now. */
    fun take(): Long = (downAt ?: now()).also { downAt = null }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

/** Follows the touches of a button into [instant], consuming none. */
fun Modifier.touchInstant(instant: TouchInstant): Modifier = pointerInput(instant) {
    awaitEachGesture {
        try {
            instant.down(awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).uptimeMillis)
            // The final pass comes after the button's own, which is where it calls onClick.
            do {
                val event = awaitPointerEvent(PointerEventPass.Final)
            } while (event.changes.any { it.pressed })
        } finally {
            instant.released()
        }
    }
}
