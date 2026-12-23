package com.opensab.app.ui.riding

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.TouchInstant
import com.opensab.app.ui.motion.isMotionReducedNow
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal const val HOLD_MILLIS = 600L

/** How long a finger down since [downAt] still has to stay. Zero once the hold is complete. */
internal fun holdRemaining(downAt: Long, now: Long, holdMillis: Long = HOLD_MILLIS): Long =
    (holdMillis - (now - downAt)).coerceAtLeast(0L)

/**
 * A button that has to be held, for what a brush of the glove must not do. One finger, from start to
 * end and without leaving the button: lifting it, sliding off or [interrupted] turning true, which is
 * how a second finger elsewhere is told, starts all over. It acts once per touch.
 *
 * A screen reader cannot hold, so there it is activated twice: the first time it says what the second
 * one will do.
 *
 * [onHeld] gets when the finger went down and what [drawing] was then, like a click told by
 * [TouchInstant]. [about] is what the button acts on: the second step of a screen reader has to be for
 * the same thing as the first.
 */
@Composable
internal fun SafeHoldButton(
    label: String,
    confirmLabel: String,
    icon: ImageVector,
    color: Color,
    onHeld: (drawing: Long, pressedAt: Long) -> Unit,
    modifier: Modifier = Modifier,
    drawing: Long = 0L,
    about: Any? = null,
    showIcon: Boolean = true,
    stacked: Boolean = false,
    holdMillis: Long = HOLD_MILLIS,
    interrupted: () -> Boolean = { false },
    clock: () -> Long = SystemClock::elapsedRealtime
) {
    val currentOnHeld by rememberUpdatedState(onHeld)
    val currentInterrupted by rememberUpdatedState(interrupted)
    val currentClock by rememberUpdatedState(clock)
    val touch = remember { TouchInstant() }
    SideEffect { touch.drawing = drawing }
    var holding by remember { mutableStateOf(false) }
    var asked by remember(about, confirmLabel) { mutableStateOf(false) }

    val progress = remember { Animatable(0f) }
    LaunchedEffect(holding) {
        // It measures the hold, so whatever the speed of the animations it takes as long, or is not there.
        if (holding && !isMotionReducedNow()) {
            withContext(RealTime) { progress.animateTo(1f, tween(holdMillis.toInt(), easing = LinearEasing)) }
        } else {
            progress.snapTo(0f)
        }
    }
    LaunchedEffect(asked) {
        if (asked) {
            delay(CONFIRM_WINDOW_MILLIS)
            asked = false
        }
    }

    Surface(
        shape = OpenSabShapes.Card,
        color = color,
        contentColor = Color.White,
        modifier = modifier
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = if (asked) confirmLabel else label
                if (asked) liveRegion = LiveRegionMode.Assertive
                onClick {
                    if (asked) currentOnHeld(touch.drawingOfThisClick(), touch.ofThisClick())
                    asked = !asked
                    true
                }
            }
            .pointerInput(holdMillis) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    touch.fingerDown()
                    val downAt = currentClock()
                    holding = true
                    try {
                        while (!currentInterrupted()) {
                            val remaining = holdRemaining(downAt, currentClock(), holdMillis)
                            if (remaining == 0L) {
                                // The hold ends on a timer and not on an event of the finger.
                                touch.fingerEvent(down.uptimeMillis)
                                currentOnHeld(touch.drawingOfThisClick(), touch.ofThisClick())
                                touch.fingerEventHandled()
                                break
                            }
                            val lost = withTimeoutOrNull(remaining.coerceAtMost(CHECK_MILLIS)) { awaitLoss(down.id) }
                            if (lost != null) break
                        }
                    } finally {
                        holding = false
                    }
                }
            }
    ) {
        val words = @Composable { modifier: Modifier ->
            Text(
                text = if (asked) confirmLabel else label,
                style = if (showIcon && !stacked) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = modifier
            )
        }
        Row(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black.copy(alpha = 0.35f), size = Size(size.width * progress.value, size.height)) }
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showIcon && stacked) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
                    words(Modifier)
                }
            } else {
                if (showIcon) Icon(icon, contentDescription = null, modifier = Modifier.size(36.dp))
                words(Modifier.weight(1f, fill = false))
            }
        }
    }
}

/** Returns when the finger lifts, slides off, is taken by somebody else or gets company. */
private suspend fun AwaitPointerEventScope.awaitLoss(finger: PointerId) {
    while (true) {
        // Last of all, when a list that scrolls has already said whether the finger is its own.
        val event = awaitPointerEvent(PointerEventPass.Final)
        val change = event.changes.firstOrNull { it.id == finger } ?: return
        val inside = change.position.x in 0f..size.width.toFloat() && change.position.y in 0f..size.height.toFloat()
        if (!change.pressed || change.isConsumed || !inside || event.changes.count { it.pressed } > 1) return
    }
}

private object RealTime : MotionDurationScale {
    override val scaleFactor = 1f
}

/** Short enough for a second finger to be noticed long before the hold is over. */
private const val CHECK_MILLIS = 50L

private const val CONFIRM_WINDOW_MILLIS = 5_000L
