package com.opensab.app.ui.riding

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.MirrorStrip
import com.opensab.sab.session.projection.PopUpFunction

/**
 * The strip to draw over the page mounted as [drawn], or null where it would be in the way. The receiver is
 * what is projected now, so a page on its way out has none. Pure.
 */
internal fun MirrorState.Projecting.stripInSight(drawn: Any, short: Boolean): MirrorStrip? = strip?.takeIf {
    drawn == mount && !short && popUp == null && page.alertRun == null && RidingStage.Live(this).garagePurpose == null
}

/**
 * What the cluster says under the page. It is drawn over the page and hears no touch: what is under it is
 * still there to be pressed. Not a Surface, which would keep the touches to itself.
 */
@Composable
internal fun RidingStrip(strip: MirrorStrip, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, OpenSabShapes.Control)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = when (strip.function) {
                PopUpFunction.MESSAGE_PREVIEW -> Icons.AutoMirrored.Filled.Chat
                PopUpFunction.NOW_PLAYING -> Icons.Default.MusicNote
                else -> Icons.Default.Route
            },
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = strip.message,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
