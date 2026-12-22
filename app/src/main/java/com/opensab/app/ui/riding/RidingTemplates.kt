package com.opensab.app.ui.riding

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.openSabBorder
import com.opensab.app.ui.dashboard.mirror.toComposeColor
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
    canTapEntry: (Int) -> Boolean,
    onTapEntry: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = page.accent.toComposeColor()
    when (val content = page.content) {
        is MirrorContent.Items -> EntryList(content, canTapEntry, onTapEntry, modifier)

        is MirrorContent.Music -> Template(Icons.Filled.MusicNote, accent, modifier) {
            Headline(content.title.ifBlank { page.title.orEmpty() })
            Detail(content.artist)
            Detail(content.album.orEmpty(), faded = true)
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
            Headline(content.name.ifBlank { content.number.ifBlank { page.title.orEmpty() } })
            if (content.name.isNotBlank()) Detail(content.number)
            content.status.labelRes()?.let { Detail(stringResource(it), faded = true) }
        }

        is MirrorContent.Message -> Template(Icons.AutoMirrored.Filled.Chat, accent, modifier) {
            Headline(content.sender.ifBlank { page.title.orEmpty() })
            Detail(content.appName.orEmpty(), faded = true)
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

        MirrorContent.Busy -> Template(icon = null, accent = accent, modifier = modifier) {
            CircularProgressIndicator(modifier = Modifier.size(56.dp))
            Lines(page)
        }

        MirrorContent.Lines -> Template(icon = null, accent = accent, modifier = modifier) { Lines(page) }
    }
}

/**
 * The list of the page, with the entry under the cursor opened up. The cursor is the engine's: a
 * touch asks for it to move and the list follows whatever comes back, as it does for the handlebar.
 */
@Composable
private fun EntryList(
    items: MirrorContent.Items,
    canTap: (Int) -> Boolean,
    onTap: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    LaunchedEffect(items.selectedIndex, items.entries.size) {
        val visible = listState.layoutInfo.visibleItemsInfo
        val fully = visible.any {
            it.index == items.selectedIndex && it.offset >= 0 &&
                it.offset + it.size <= listState.layoutInfo.viewportEndOffset
        }
        // One entry above stays in sight, so the rider sees there is something to go back to.
        if (!fully) listState.animateScrollToItem((items.selectedIndex - 1).coerceAtLeast(0))
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        itemsIndexed(items.entries) { index, entry ->
            val active = index == items.selectedIndex
            // A touch that began on this entry dies with it instead of acting on what replaced it.
            key(entry.title, active) {
                Entry(entry, active, enabled = canTap(index), onTap = { onTap(index) })
            }
        }
    }
}

@Composable
private fun Entry(entry: MirrorItem, active: Boolean, enabled: Boolean, onTap: () -> Unit) {
    val accent = entry.accent.toComposeColor()
    Surface(
        onClick = onTap,
        enabled = enabled,
        shape = OpenSabShapes.Card,
        color = if (active) accent.copy(alpha = 0.35f) else MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = if (active) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else openSabBorder(),
        modifier = Modifier.fillMaxWidth().semantics { selected = active }
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = if (active) 128.dp else 72.dp)
                .padding(horizontal = 18.dp, vertical = 12.dp)
                .animateContentSize()
                .alpha(if (entry.enabled) 1f else 0.5f),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            entry.icon.ridingIcon()?.let { AccentIcon(it, accent, size = if (active) 64 else 44) }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = entry.title,
                    style = if (active) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = if (active) 3 else 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (active) {
                    entry.lines.forEach { line ->
                        Text(
                            text = line,
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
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
private fun Headline(text: String) {
    if (text.isBlank()) return
    Text(text, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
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

/** Whole, however long: the page scrolls. */
@Composable
private fun Body(text: String) {
    Text(text, style = MaterialTheme.typography.headlineSmall)
}

@Composable
private fun Lines(page: MirrorPage) {
    if (page.lines.isEmpty()) Headline(page.title.orEmpty()) else Detail(page.title.orEmpty(), faded = true)
    page.lines.forEach { Headline(it) }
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
private fun CallStatus.labelRes(): Int? = when (this) {
    CallStatus.RINGING -> R.string.riding_call_ringing
    CallStatus.ACTIVE -> R.string.riding_call_active
    CallStatus.DISCONNECTED -> R.string.riding_call_ended
    CallStatus.IDLE -> null
}
