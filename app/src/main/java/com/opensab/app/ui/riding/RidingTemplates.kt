package com.opensab.app.ui.riding

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.TouchInstant
import com.opensab.app.ui.common.touchInstant
import com.opensab.app.ui.dashboard.mirror.toComposeColor
import com.opensab.app.ui.motion.SlidingText
import com.opensab.app.ui.motion.isMotionReduced
import com.opensab.app.ui.motion.motionOf
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorForecastHour
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.domain.call.CallStatus
import java.util.Date

/** One template per kind of content. A page that only has its lines still gets them in full size. */
@Composable
internal fun RidingPage(
    page: MirrorPage,
    turned: IntRange?,
    onTurn: (IntRange?) -> Unit,
    canTapEntry: (Int) -> Boolean,
    onTapEntry: (index: Int, pressedAt: Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = page.accent.toComposeColor()
    when (val content = page.content) {
        is MirrorContent.Items -> EntryList(content, turned, onTurn, canTapEntry, onTapEntry, modifier)

        is MirrorContent.Music -> Template(Icons.Filled.MusicNote, accent, modifier) {
            HeadlineRow(content.title.ifBlank { page.title.orEmpty() })
            DetailRow(content.artist)
            DetailRow(content.album.orEmpty(), faded = true)
        }

        is MirrorContent.Navigation -> Template(content.maneuver.ridingIcon(), accent, modifier) {
            Figure(content.distance.ifBlank { content.instruction })
            if (content.distance.isNotBlank()) Headline(content.instruction)
            Detail(content.street)
            content.eta?.let { Detail(stringResource(R.string.riding_arrival, it), faded = true) }
        }

        is MirrorContent.Weather -> Template(content.type.ridingIcon(), accent, modifier) {
            Figure("${content.temperature}${content.unit}")
            Headline(content.caption)
            Detail(content.location, faded = true)
            Hours(content.hours, content.unit)
        }

        is MirrorContent.Call -> Template(Icons.Filled.Call, accent, modifier) {
            HeadlineRow(content.name.ifBlank { content.number.ifBlank { stringResource(R.string.cluster_call_unknown_number) } })
            if (content.name.isNotBlank()) DetailRow(content.number)
            when {
                content.endFailed -> DetailRow(stringResource(R.string.riding_call_end_failed))
                content.answerFailed -> DetailRow(stringResource(R.string.riding_call_answer_failed))
                else -> content.status.labelRes()?.let { DetailRow(stringResource(it), faded = true) }
            }
        }

        is MirrorContent.Message -> Template(Icons.AutoMirrored.Filled.Chat, accent, modifier) {
            HeadlineRow(content.sender.ifBlank { page.title.orEmpty() })
            DetailRow(content.appName.orEmpty(), faded = true)
            content.body?.let { Body(it) }
        }

        is MirrorContent.Volume -> Template(
            if (content.muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
            accent,
            modifier
        ) {
            Figure(if (content.muted) stringResource(R.string.riding_muted) else "${content.percent}%")
            LinearProgressIndicator(
                progress = { if (content.muted) 0f else content.percent / 100f },
                modifier = Modifier.fillMaxWidth().heightIn(min = 12.dp)
            )
        }

        MirrorContent.Listening -> Template(Icons.Filled.Mic, accent, modifier) { Lines(page) }

        MirrorContent.Busy -> Template(Icons.Filled.HourglassEmpty, accent, modifier) { Lines(page) }

        MirrorContent.Lines -> Template(icon = null, accent = accent, modifier = modifier) { Lines(page) }
    }
}

/**
 * The list of the page, with the entry under the cursor opened up. The cursor is the engine's: a
 * touch asks for it to move and the list follows whatever comes back, as it does for the handlebar.
 *
 * It shows whole rows and turns by pages instead of scrolling: a list that slides under a glove is a
 * list that opens the wrong thing. Turning only looks; the next move of the cursor brings it back.
 * [turned] is the rows it was turned to, and belongs to whoever draws the buttons that act on the
 * cursor.
 */
@Composable
private fun EntryList(
    items: MirrorContent.Items,
    turned: IntRange?,
    onTurn: (IntRange?) -> Unit,
    canTap: (Int) -> Boolean,
    onTap: (index: Int, pressedAt: Long) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val height = maxHeight
        val size = items.entries.size
        val scale = LocalDensity.current.fontScale.coerceIn(1f, 1.6f)
        val roomy = RowMetrics(folded = 74.dp * scale.coerceAtMost(1.2f), focused = 116.dp * scale, gap = 10.dp)
        val compact = height < roomy.focused + (roomy.folded + roomy.gap) * 2
        val rows = if (compact) RowMetrics(folded = 64.dp, focused = 92.dp * scale, gap = 10.dp) else roomy

        // In another height other rows fit.
        LaunchedEffect(height) { onTurn(null) }
        val window = turned ?: rows.windowOn(size, items.selectedIndex, height)

        Row(horizontalArrangement = Arrangement.spacedBy(PadGap)) {
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(rows.gap, Alignment.CenterVertically)
            ) {
                for (index in window) {
                    val entry = items.entries[index]
                    val active = index == items.selectedIndex
                    // Out of what is thrown away with the focus, so that the colour can go from one to the other.
                    val border = key(index, entry.subject) { entryBorder(active) }
                    // A touch that began on this entry dies with it instead of acting on what replaced it.
                    key(index, entry.subject, active) {
                        Entry(
                            entry = entry,
                            active = active,
                            border = border,
                            enabled = canTap(index),
                            height = if (active) rows.focused else rows.folded,
                            maxLines = if (compact) 1 else 2,
                            onTap = { pressedAt -> onTap(index, pressedAt) }
                        )
                    }
                }
            }
            if (window.count() < size) {
                Column(Modifier.width(MinTouch).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(PadGap)) {
                    TurnList(Icons.Filled.KeyboardArrowUp, R.string.riding_list_previous, window.first > 0, Modifier.weight(1f)) {
                        onTurn(rows.windowUpTo(window.first - 1, size, items.selectedIndex, height))
                    }
                    TurnList(Icons.Filled.KeyboardArrowDown, R.string.riding_list_next, window.last < size - 1, Modifier.weight(1f)) {
                        onTurn(rows.windowFrom(window.last + 1, size, items.selectedIndex, height))
                    }
                }
            }
        }
    }
}

@Composable
private fun TurnList(icon: ImageVector, @StringRes label: Int, enabled: Boolean, modifier: Modifier, onTurn: () -> Unit) {
    FilledTonalButton(
        onClick = onTurn,
        enabled = enabled,
        shape = OpenSabShapes.Card,
        contentPadding = PaddingValues(0.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        Icon(icon, contentDescription = stringResource(label), modifier = Modifier.size(40.dp))
    }
}

/** The focus is seen at once, by its width. Only the colour takes its time. */
@Composable
private fun entryBorder(active: Boolean): BorderStroke {
    val colors = MaterialTheme.colorScheme
    val color by animateColorAsState(
        targetValue = if (active) colors.primary else colors.outlineVariant.copy(alpha = 0.30f),
        animationSpec = motionOf(isMotionReduced(), tween(120, easing = FastOutSlowInEasing)),
        label = "entry border",
    )
    return BorderStroke(if (active) 3.dp else 1.dp, color)
}

@Composable
private fun Entry(
    entry: MirrorItem,
    active: Boolean,
    border: BorderStroke,
    enabled: Boolean,
    height: Dp,
    maxLines: Int,
    onTap: (pressedAt: Long) -> Unit
) {
    val touch = remember { TouchInstant() }
    val accent = entry.accent.toComposeColor()
    Surface(
        onClick = { onTap(touch.ofThisClick()) },
        enabled = enabled,
        shape = OpenSabShapes.Card,
        color = if (active) accent.copy(alpha = 0.35f) else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = border,
        modifier = Modifier.fillMaxWidth().height(height).touchInstant(touch).semantics { selected = active }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            entry.icon.ridingIcon()?.let { AccentIcon(it, accent, size = if (active) 64 else 44) }
            Column {
                val style = if (active) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge
                if (active && entry.lines.isEmpty()) {
                    // A phrase about to be sent has nothing under it, and gets that room to be read.
                    Text(entry.title, style = style, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                } else {
                    SlidingText(entry.title, style = style, fontWeight = FontWeight.Bold)
                }
                if (active) {
                    entry.lines.take(maxLines).forEach { line ->
                        SlidingText(line, style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun Template(
    icon: ImageVector?,
    accent: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.Start
    ) {
        icon?.let { AccentIcon(it, accent, size = 96) }
        content()
    }
}

@Composable
private fun AccentIcon(icon: ImageVector, accent: Color, size: Int) {
    Box(
        modifier = Modifier.size(size.dp).background(accent, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size((size * 0.6f).dp)
        )
    }
}

/** The one value of the page the rider came for. */
@Composable
private fun Figure(text: String) {
    if (text.isBlank()) return
    Text(text, style = MaterialTheme.typography.displayLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Headline(text: String, maxLines: Int = 3) {
    if (text.isBlank()) return
    Text(text, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Detail(text: String, faded: Boolean = false) {
    if (text.isBlank()) return
    Text(
        text = text,
        style = MaterialTheme.typography.headlineSmall,
        color = if (faded) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}

/** A name, which is one line however long it is. */
@Composable
private fun HeadlineRow(text: String) {
    if (text.isNotBlank()) SlidingText(text, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
}

@Composable
private fun DetailRow(text: String, faded: Boolean = false) {
    if (text.isBlank()) return
    SlidingText(
        text = text,
        style = MaterialTheme.typography.headlineSmall,
        color = if (faded) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
    )
}

/** Whole, however long: the page scrolls. */
@Composable
private fun Body(text: String) {
    Text(text, style = MaterialTheme.typography.headlineSmall)
}

/** Whole too: one of them can be the reply the button next to it sends. */
@Composable
private fun Lines(page: MirrorPage) {
    if (page.lines.isEmpty()) Headline(page.title.orEmpty()) else Detail(page.title.orEmpty(), faded = true)
    page.lines.forEach { Headline(it, maxLines = Int.MAX_VALUE) }
}

@Composable
private fun Hours(hours: List<MirrorForecastHour>, unit: String) {
    if (hours.isEmpty()) return
    val format = DateFormat.getTimeFormat(LocalContext.current)
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        hours.forEach { hour ->
            Surface(
                shape = OpenSabShapes.Control,
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier.weight(1f)
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(format.format(Date(hour.timestamp)), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Icon(hour.type.ridingIcon(), contentDescription = hour.caption, modifier = Modifier.size(32.dp))
                    Text("${hour.temperature}$unit", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
    }
}

@StringRes
internal fun CallStatus.labelRes(): Int? = when (this) {
    CallStatus.RINGING -> R.string.riding_call_ringing
    CallStatus.ACTIVE -> R.string.riding_call_active
    CallStatus.DISCONNECTED -> R.string.riding_call_ended
    CallStatus.IDLE -> null
}
