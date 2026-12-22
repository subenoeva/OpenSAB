package com.opensab.app.ui.dashboard

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.dashboard.mirror.MirrorIndicators
import com.opensab.app.ui.riding.labelRes
import com.opensab.app.ui.riding.ridingIcon
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.projection.PopUpPriority

/** What the motorcycle has on its screen, to be read. Driving it is what riding mode is for. */
internal sealed interface MirrorSummary {

    data object Preparing : MirrorSummary

    data class DashScreen(val state: MirrorState.ClusterOwnsScreen) : MirrorSummary

    data class Page(
        val icon: ImageVector,
        val title: SummaryText,
        val detail: SummaryText? = null,
        val indicators: Set<ActiveIndicator> = emptySet()
    ) : MirrorSummary
}

/** Words of the app, or of the source it is showing. */
internal sealed interface SummaryText {
    data class App(@param:StringRes val id: Int) : SummaryText
    data class Source(val text: String) : SummaryText
}

/** Null without a link: the last page of one that dropped is not what the motorcycle is showing. */
internal fun mirrorSummaryOf(session: SabSessionState, mirror: MirrorState): MirrorSummary? {
    if (session !is SabSessionState.Connected) return null
    return when (mirror) {
        MirrorState.Idle -> MirrorSummary.Preparing
        is MirrorState.ClusterOwnsScreen -> MirrorSummary.DashScreen(mirror)
        is MirrorState.Projecting -> mirror.summary()
    }
}

/**
 * Calls, messages and notices are named by what they are. Who calls and what a message says is
 * nobody's business on a screen left open on a table.
 */
private fun MirrorState.Projecting.summary(): MirrorSummary.Page {
    popUp?.let { return it.priority.summary() }
    val page = when (val content = page.content) {
        is MirrorContent.Music -> MirrorSummary.Page(
            Icons.Default.MusicNote,
            source(content.title) ?: SummaryText.App(R.string.cluster_header_music),
            source(content.artist)
        )
        is MirrorContent.Navigation -> MirrorSummary.Page(
            content.maneuver.ridingIcon(),
            source(listOf(content.distance, content.instruction).filter { it.isNotBlank() }.joinToString(" · "))
                ?: SummaryText.App(R.string.cluster_header_navigation),
            source(content.street)
        )
        is MirrorContent.Weather -> MirrorSummary.Page(
            content.type.ridingIcon(),
            SummaryText.Source("${content.temperature}${content.unit}"),
            source(content.caption)
        )
        is MirrorContent.Volume -> MirrorSummary.Page(
            Icons.AutoMirrored.Default.VolumeUp,
            SummaryText.App(R.string.cluster_header_volume),
            if (content.muted) SummaryText.App(R.string.riding_muted) else SummaryText.Source("${content.percent}%")
        )
        is MirrorContent.Call -> MirrorSummary.Page(
            Icons.Default.Phone, SummaryText.App(content.status.labelRes() ?: R.string.cluster_header_phone)
        )
        is MirrorContent.Message ->
            MirrorSummary.Page(Icons.AutoMirrored.Default.Message, SummaryText.App(R.string.cluster_header_messages))
        // The entries of the other lists are people and messages.
        is MirrorContent.Items -> named(content.takeIf { page.pageName == ROOT }?.run { entries.getOrNull(selectedIndex)?.title })
        MirrorContent.Listening, MirrorContent.Busy, MirrorContent.Lines -> named(detail = null)
    }
    return page.copy(indicators = indicators)
}

private fun MirrorState.Projecting.named(detail: String?) = MirrorSummary.Page(
    icon = Icons.Default.Menu,
    title = sectionLabelOf(page.pageName)?.let(SummaryText::App) ?: SummaryText.Source(page.title.orEmpty()),
    detail = source(detail.orEmpty())
)

private fun PopUpPriority.summary() = when (this) {
    PopUpPriority.INCOMING_CALL -> MirrorSummary.Page(Icons.Default.Phone, SummaryText.App(R.string.riding_call_ringing))
    PopUpPriority.NAVIGATION_ALERT, PopUpPriority.SYSTEM_NOTIFICATION ->
        MirrorSummary.Page(Icons.Default.Notifications, SummaryText.App(R.string.dashboard_notice))
}

private fun source(text: String): SummaryText? = text.takeIf { it.isNotBlank() }?.let(SummaryText::Source)

private const val ROOT = "RootMenu"

@Composable
internal fun MirrorSummaryCard(summary: MirrorSummary, onRequestHandover: () -> Unit, modifier: Modifier = Modifier) {
    OpenSabCard(modifier) {
        when (summary) {
            MirrorSummary.Preparing -> Text(
                text = stringResource(R.string.dashboard_preparing),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(16.dp)
            )
            is MirrorSummary.DashScreen -> DashScreen(summary.state, onRequestHandover)
            is MirrorSummary.Page -> Page(summary)
        }
    }
}

@Composable
private fun DashScreen(state: MirrorState.ClusterOwnsScreen, onRequestHandover: () -> Unit) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.riding_dash_screen_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = stringResource(state.bodyRes()),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // An explicit button: taking the screen changes what a moving rider has in front of them.
        Button(
            onClick = onRequestHandover,
            enabled = !state.handoverPending,
            shape = OpenSabShapes.Control,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
        ) {
            Text(stringResource(state.handoverLabelRes()))
        }
    }
}

@Composable
private fun Page(page: MirrorSummary.Page) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(page.icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = page.title.resolve(),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            page.detail?.let {
                Text(
                    text = it.resolve(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            MirrorIndicators(page.indicators, Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun SummaryText.resolve(): String = when (this) {
    is SummaryText.App -> stringResource(id)
    is SummaryText.Source -> text
}
