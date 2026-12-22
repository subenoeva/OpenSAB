package com.opensab.app.ui.common

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/**
 * When the rider started the click that is being handled, on the clock of [System.nanoTime], and what
 * the button was drawing then.
 *
 * `onClick` runs when the finger lifts and the main thread gets to it, and by then the screen may
 * say something else. Remember one per button, put [touchInstant] on it and call [ofThisClick] in
 * the `onClick`. If what the button is about can change under the finger, keep [drawing] up to date
 * too and ask [drawingOfThisClick] before [ofThisClick].
 *
 * A click says nothing about where it came from, so it is told by when it runs. A finger clicks
 * while its own event is being dispatched and at no other time. That way one that TalkBack or a
 * keyboard makes meanwhile neither takes the instant of a finger still resting on the button nor
 * leaves the finger without it.
 */
class TouchInstant(private val now: () -> Long = System::nanoTime) {

    /** Names what the button shows now. The button writes it each time it is drawn. */
    var drawing: Long = 0L

    private var finger: Long? = null
    private var key: Long? = null
    private var underFinger = 0L
    private var underKey = 0L

    /** The finger that will be dated by [fingerEvent] has just gone down. */
    fun fingerDown() {
        underFinger = drawing
    }

    /** A key that clicks when released has just gone down. */
    fun keyPressed() {
        underKey = drawing
    }

    /** An event of the finger that went down at [downUptimeMillis] is about to reach the button. */
    fun fingerEvent(downUptimeMillis: Long) {
        finger = downUptimeMillis * NANOS_PER_MILLI
    }

    /** The button is done with that event. */
    fun fingerEventHandled() {
        finger = null
    }

    /** A key that clicks was released, and went down at [downUptimeMillis]. */
    fun keyReleased(downUptimeMillis: Long) {
        key = downUptimeMillis * NANOS_PER_MILLI
    }

    /** With neither a finger nor a key behind it, the click is an accessibility action made now. */
    fun ofThisClick(): Long = finger ?: key?.also { key = null } ?: now()

    fun drawingOfThisClick(): Long = when {
        finger != null -> underFinger
        key != null -> underKey
        else -> drawing
    }

    private companion object {
        /** Input events are dated in uptime, which counts from the same origin as nanoTime. */
        const val NANOS_PER_MILLI = 1_000_000L
    }
}

private val CLICK_KEYS = setOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar)

/**
 * Follows the touches and keys of a button into [instant], consuming none.
 *
 * With several fingers down the click is dated by the first of them. Which one made it cannot be
 * told, and the earliest moment is the one that never passes for a later one.
 */
fun Modifier.touchInstant(instant: TouchInstant): Modifier = this
    .onPreviewKeyEvent { event ->
        if (event.key in CLICK_KEYS) {
            val native = event.nativeKeyEvent
            when (event.type) {
                KeyEventType.KeyDown -> if (native.repeatCount == 0) instant.keyPressed()
                KeyEventType.KeyUp -> instant.keyReleased(native.downTime)
            }
        }
        false
    }
    .pointerInput(instant) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).uptimeMillis
            instant.fingerDown()
            try {
                do {
                    // The button clicks in the main pass, which runs between these two.
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    instant.fingerEvent(down)
                    awaitPointerEvent(PointerEventPass.Final)
                    instant.fingerEventHandled()
                } while (event.changes.any { it.pressed })
            } finally {
                instant.fingerEventHandled()
            }
        }
    }
