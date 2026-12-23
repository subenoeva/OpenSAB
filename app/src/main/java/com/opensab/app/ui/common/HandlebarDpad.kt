package com.opensab.app.ui.common

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.opensab.app.theme.Graphite0
import com.opensab.app.theme.Graphite10
import com.opensab.app.theme.Graphite40
import com.opensab.app.theme.SignalBlueDark
import com.opensab.app.theme.SignalBlueLight
import com.opensab.app.ui.motion.isMotionReduced

/** The keys of the switch on the handlebar, where they are on it in any language. */
enum class DpadDirection(internal val degrees: Float) { RIGHT(0f), DOWN(90f), LEFT(180f), UP(270f) }

enum class DpadGesture { TAP, HOLD }

/**
 * The switch on the handlebar, showing over and over which key to press and how; with no [direction], at
 * rest. It only illustrates the words next to it: it hears no touch and says nothing to a screen reader.
 *
 * It moves only while it is in sight, and each frame is drawn again without composing anything. With the
 * animations of the system off it is a still picture of the gesture halfway.
 */
@Composable
fun HandlebarDpad(direction: DpadDirection?, gesture: DpadGesture, modifier: Modifier = Modifier) {
    var inSight by remember { mutableStateOf(false) }
    val still = direction == null || !inSight || LocalSosShown.current || isMotionReduced()
    val millis = if (still) null else rememberInfiniteTransition("dpad").animateFloat(
        initialValue = 0f,
        targetValue = DpadFrame.CYCLE_MILLIS.toFloat(),
        animationSpec = infiniteRepeatable(tween(DpadFrame.CYCLE_MILLIS, easing = LinearEasing)),
        label = "dpad",
    )
    Canvas(modifier.aspectRatio(1f).onVisibilityChanged(minDurationMs = 0) { inSight = it }) {
        val frame = when {
            direction == null -> DpadFrame.Rest
            millis == null -> DpadFrame.halfway(gesture)
            else -> DpadFrame.at(gesture, millis.value)
        }
        // Everything is laid out on a square of a hundred.
        scale(size.minDimension / SIDE, pivot = Offset.Zero) { drawDpad(direction, frame) }
    }
}

/**
 * One moment of the gesture, from 0 to 1. [pressed] is how far down the key is and how lit. A hold has its
 * [ring] fill around the key; a tap has it open up and fade, which is [spread].
 */
internal data class DpadFrame(val pressed: Float, val ring: Float = 0f, val spread: Float = 0f) {

    companion object {
        const val CYCLE_MILLIS = 4_200
        val Rest = DpadFrame(pressed = 0f)

        /** What tells one gesture from the other without moving. */
        fun halfway(gesture: DpadGesture): DpadFrame = when (gesture) {
            DpadGesture.TAP -> DpadFrame(pressed = 1f, spread = 0.4f)
            DpadGesture.HOLD -> DpadFrame(pressed = 1f, ring = 0.5f)
        }

        fun at(gesture: DpadGesture, millis: Float): DpadFrame = when (gesture) {
            DpadGesture.TAP -> DpadFrame(
                pressed = eased(millis, 600f, 750f) - eased(millis, 900f, 1_200f),
                spread = eased(millis, 700f, 1_400f) % 1f,
            )
            DpadGesture.HOLD -> DpadFrame(
                pressed = eased(millis, 500f, 750f) - eased(millis, 3_250f, 3_600f),
                ring = ((millis - 750f) / 2_000f).coerceIn(0f, 1f),
            )
        }

        private fun eased(millis: Float, from: Float, to: Float): Float =
            ((millis - from) / (to - from)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }
    }
}

private fun DrawScope.drawDpad(direction: DpadDirection?, frame: DpadFrame) {
    drawPath(Housing, Graphite0)
    drawPath(Housing, HousingLight, style = Stroke(RIM, join = StrokeJoin.Round))
    if (direction != null) rotate(direction.degrees, Middle) {
        // The side of the key shines, with a halo that stays inside the picture.
        drawPath(HousingSide, SignalBlueDark, alpha = 0.35f * frame.pressed, style = Stroke(RIM * 2f, join = StrokeJoin.Round))
        drawPath(HousingSide, SignalBlueDark, alpha = frame.pressed, style = Stroke(RIM, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    for (key in DpadDirection.entries) {
        val pressed = if (key == direction) frame.pressed else 0f
        rotate(key.degrees, Middle) {
            scale(1f - 0.08f * pressed, KeyMiddle) {
                drawPath(Key, lerp(Graphite40, SignalBlueLight, pressed))
                drawPath(Arrow, lerp(ArrowAtRest, Color.White, pressed))
            }
        }
    }
    drawRoundRect(HousingLight, topLeft = Offset(45f, 41f), size = Size(10f, 18f), cornerRadius = CornerRadius(2f))
    if (direction != null) rotate(direction.degrees, Middle) {
        if (frame.ring > 0f) {
            drawCircle(Graphite10, RING, KeyMiddle, alpha = frame.pressed, style = Stroke(RING_WIDTH + 1.5f))
            // From the top, whichever key it is.
            drawArc(
                color = SignalBlueDark,
                startAngle = -90f - direction.degrees,
                sweepAngle = 360f * frame.ring,
                useCenter = false,
                topLeft = KeyMiddle - Offset(RING, RING),
                size = Size(RING * 2, RING * 2),
                alpha = frame.pressed,
                style = Stroke(RING_WIDTH, cap = StrokeCap.Round),
            )
        }
        if (frame.spread > 0f) {
            drawCircle(SignalBlueDark, RING * (0.7f + 0.4f * frame.spread), KeyMiddle, alpha = 1f - frame.spread, style = Stroke(2f))
        }
    }
}

private const val SIDE = 100f
private const val RIM = 5f
private const val RING = 16.5f
private const val RING_WIDTH = 4f

private val Middle = Offset(50f, 50f)
private val KeyMiddle = Offset(72f, 50f)
private val ArrowAtRest = Color(0xFF9FB2C6)
private val HousingLight = Brush.verticalGradient(listOf(Color(0xFF9CC4EA), Color(0xFFE9F4FB), Color(0xFFC4ECF8)), startY = 0f, endY = SIDE)

private fun polygon(vararg points: Pair<Float, Float>, closed: Boolean = true) = Path().apply {
    points.forEachIndexed { index, (x, y) -> if (index == 0) moveTo(x, y) else lineTo(x, y) }
    if (closed) close()
}

private val Housing = polygon(36f to 5f, 64f to 5f, 95f to 36f, 95f to 64f, 64f to 95f, 36f to 95f, 5f to 64f, 5f to 36f)

/** The side of the right key, which the others turn. */
private val HousingSide = polygon(82f to 23f, 95f to 36f, 95f to 64f, 82f to 77f, closed = false)
private val Key = polygon(60f to 43f, 66f to 37f, 78f to 37f, 84f to 43f, 84f to 57f, 78f to 63f, 66f to 63f, 60f to 57f)
private val Arrow = polygon(66.5f to 42f, 78.5f to 50f, 66.5f to 58f)

@Preview(name = "Dark", showBackground = true, backgroundColor = 0xFF0E1319)
@Preview(name = "Light", showBackground = true)
@Composable
private fun HandlebarDpadPreview() {
    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (gesture in DpadGesture.entries) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (direction in DpadDirection.entries) HandlebarDpad(direction, gesture, Modifier.size(84.dp))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (side in listOf(32, 56, 120)) HandlebarDpad(null, DpadGesture.TAP, Modifier.size(side.dp))
        }
    }
}
