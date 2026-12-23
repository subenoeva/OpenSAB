package com.opensab.app.ui.motion

import androidx.compose.foundation.MarqueeSpacing
import androidx.compose.foundation.basicMarquee
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onVisibilityChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opensab.app.ui.common.LocalSosShown

/**
 * One line of the menu. One that does not fit waits to be read from its start and then goes by, slowly
 * and at the same speed everywhere; one that fits never moves, and with the animations of the system
 * off none does. Nor does one out of sight, which starts over when it is back. It takes the same room either way, and is whole for a screen reader.
 */
@Composable
internal fun SlidingText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    fontWeight: FontWeight? = null,
    color: Color = Color.Unspecified,
) {
    val reduced = isMotionReduced()
    var inSight by remember { mutableStateOf(false) }
    val slides = inSight && !LocalSosShown.current
    Text(
        text = text,
        style = style,
        fontWeight = fontWeight,
        color = color,
        maxLines = 1,
        // What moves is drawn whole and cut at the edge.
        overflow = if (reduced) TextOverflow.Ellipsis else TextOverflow.Clip,
        modifier = if (reduced) modifier else modifier
            // Any part of it that shows is being read.
            .onVisibilityChanged(minDurationMs = 0, minFractionVisible = 0.01f) { inSight = it }
            .then(if (slides) Sliding else Modifier),
    )
}

internal const val SLIDE_PAUSE_MILLIS = 2_000

/** One for every text, and the same one at every frame: another would start the text over. */
private val Sliding = Modifier.basicMarquee(
    iterations = Int.MAX_VALUE,
    initialDelayMillis = SLIDE_PAUSE_MILLIS,
    repeatDelayMillis = SLIDE_PAUSE_MILLIS,
    spacing = MarqueeSpacing(48.dp),
    velocity = 30.dp,
)
