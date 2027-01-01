package com.opensab.app.ui.setup

import android.content.Context
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.VoiceOverOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.source.nav.ResourceRouteTextResolver
import com.opensab.app.source.speech.HandlebarNames
import com.opensab.app.source.speech.helpString
import com.opensab.app.source.speech.phrases
import com.opensab.app.source.text.ClusterContext
import com.opensab.app.source.text.ResourceClusterTextResolver
import com.opensab.app.theme.Graphite0
import com.opensab.app.theme.Graphite40
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.HandlebarDpad
import com.opensab.app.ui.dashboard.mirror.MirrorIndicators
import com.opensab.app.ui.dashboard.mirror.toComposeColor
import com.opensab.app.ui.motion.isMotionReduced
import com.opensab.app.ui.motion.motionOf
import com.opensab.app.ui.riding.ridingIcon
import com.opensab.domain.nav.route.RouteInstructionWriter
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechRequest
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The screen of the motorcycle with [scene] on it. What it says, its colours and its icons are those of
 * the frame the engine would send; where they sit is an approximation, because each dash lays them out by itself.
 * [languageTag] is the language chosen for the motorcycle, or null for the one of the app.
 */
@Composable
internal fun DashView(scene: DashScene, countdownSeconds: Int, languageTag: String?, modifier: Modifier = Modifier) {
    val cluster = rememberClusterContext(languageTag)
    val texts = remember(cluster) { ResourceClusterTextResolver(cluster) }
    val routeWriter = remember(cluster) { RouteInstructionWriter(ResourceRouteTextResolver(cluster::current)) }
    val samples = DashSamples(
        message = stringResource(R.string.setup_sample_message),
        street = stringResource(R.string.setup_sample_street),
    )
    // Not keyed by the words: a new language brings a new activity.
    val frame = remember(scene.page, countdownSeconds, texts) { frameOf(scene.page, countdownSeconds, samples, texts, texts, routeWriter) }
    val description = stringResource(R.string.setup_dash_description, frame.words.joinToString(", "))
    Column(
        modifier
            .fillMaxWidth()
            .aspectRatio(2f)
            .background(Graphite40, RoundedCornerShape(16.dp))
            .padding(4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Graphite0)
            .clearAndSetSemantics {
                contentDescription = description
                liveRegion = LiveRegionMode.Polite
            }
    ) {
        Box(Modifier.height(24.dp).fillMaxWidth().padding(horizontal = 12.dp), contentAlignment = Alignment.CenterEnd) {
            // The screen of the motorcycle is dark whatever the theme of the phone.
            OpenSABTheme(darkTheme = true) { MirrorIndicators(scene.indicators) }
        }
        Crossfade(
            targetState = frame,
            animationSpec = motionOf(isMotionReduced(), tween(200)),
            label = "dash",
            modifier = Modifier.weight(1f).alpha(if (scene.isReachable) 1f else 0.3f),
        ) {
            when (it) {
                is ProjectionFrame.LiveScreen -> Live(it)
                is ProjectionFrame.MenuScreen -> Menu(it)
                else -> Unit
            }
        }
    }
}

@Composable
private fun rememberClusterContext(languageTag: String?): ClusterContext {
    val context = LocalContext.current
    return remember(context, languageTag) { ClusterContext(context, MutableStateFlow(languageTag)) }
}

private val ProjectionFrame.words: List<String>
    get() = when (this) {
        is ProjectionFrame.LiveScreen -> listOf(headerText, contentTextLine1, contentTextLine2)
        is ProjectionFrame.MenuScreen -> listOf(headerText, contentTextLine1, contentTextLine2)
        else -> emptyList()
    }.filterNot { it.isNullOrEmpty() }.map { it!! }

@Composable
private fun Live(frame: ProjectionFrame.LiveScreen) {
    Column(Modifier.fillMaxSize().background(frame.bodyBgColorId.toComposeColor())) {
        Header(frame.headerText, frame.headerBgColorId, frame.headerTextColorId)
        Row(Modifier.weight(1f).padding(start = 8.dp, end = 8.dp, bottom = 8.dp), Arrangement.spacedBy(4.dp)) {
            Action(frame.leftActionIconId, frame.leftActionIconTintColorId, frame.leftActionContentIconId, frame.leftActionContentIconTintColorId, frame.leftActionBgColorId)
            Lines(
                frame.contentIconId, frame.contentIconTintColorId,
                frame.contentTextLine1, frame.contentTextColorIdLine1,
                frame.contentTextLine2, frame.contentTextColorIdLine2,
                Modifier.weight(1f).fillMaxHeight().background(frame.contentBgColorId.toComposeColor(), RoundedCornerShape(4.dp)),
            )
            Action(frame.rightActionIconId, frame.rightActionIconTintColorId, frame.rightActionContentIconId, frame.rightActionContentIconTintColorId, frame.rightActionBgColorId)
        }
    }
}

@Composable
private fun Menu(frame: ProjectionFrame.MenuScreen) {
    Column(Modifier.fillMaxSize().background(frame.bodyBgColorId.toComposeColor())) {
        Header(frame.headerText, frame.headerBgColorId, frame.headerTextColorId)
        Box(Modifier.weight(1f).fillMaxWidth().padding(4.dp)) {
            Drawing(frame.upActionIconId, frame.upActionIconTintColorId, 28.dp, Modifier.align(Alignment.TopCenter))
            Drawing(frame.downActionIconId, frame.downActionIconTintColorId, 28.dp, Modifier.align(Alignment.BottomCenter))
            Drawing(frame.leftActionIconId, frame.leftActionIconTintColorId, 28.dp, Modifier.align(Alignment.CenterStart))
            Drawing(frame.rightActionIconId, frame.rightActionIconTintColorId, 28.dp, Modifier.align(Alignment.CenterEnd))
            Lines(
                frame.contentIconId, frame.contentIconTintColorId,
                frame.contentTextLine1, frame.contentTextColorIdLine1,
                frame.contentTextLine2, frame.contentTextColorIdLine2,
                Modifier.fillMaxSize().padding(horizontal = 32.dp),
            )
        }
    }
}

@Composable
private fun Header(text: String?, background: ColorId, color: ColorId?) {
    Box(Modifier.fillMaxWidth().height(32.dp).background(background.toComposeColor()), contentAlignment = Alignment.Center) {
        Line(text, color, 16.dp)
    }
}

@Composable
private fun Action(arrow: IconId, arrowTint: ColorId?, icon: IconId?, iconTint: ColorId?, background: ColorId?) {
    if (background == null) return
    Column(
        Modifier.width(52.dp).fillMaxHeight().background(background.toComposeColor(), RoundedCornerShape(4.dp)),
        Arrangement.Center,
        Alignment.CenterHorizontally,
    ) {
        Drawing(icon ?: IconId.IC_NONE, iconTint, 28.dp)
        Drawing(arrow, arrowTint, 24.dp)
    }
}

@Composable
private fun Lines(icon: IconId, tint: ColorId?, line1: String?, color1: ColorId?, line2: String?, color2: ColorId?, modifier: Modifier) {
    Column(modifier.padding(horizontal = 8.dp), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Drawing(icon, tint, 32.dp)
        Line(line1, color1, 20.dp)
        Line(line2, color2, 16.dp)
    }
}

/** Sized in dp: it is a picture of another screen, and its words are read out whole. */
@Composable
private fun Line(text: String?, color: ColorId?, size: Dp) {
    if (text.isNullOrEmpty() || color == null) return
    val fontSize = with(LocalDensity.current) { size.toSp() }
    Text(
        text = text,
        color = color.toComposeColor(),
        fontSize = fontSize,
        lineHeight = fontSize * 1.2f,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Drawing(icon: IconId, tint: ColorId?, size: Dp, modifier: Modifier = Modifier) {
    val image = icon.drawing() ?: return
    Icon(image, contentDescription = null, tint = tint?.toComposeColor() ?: Color.White, modifier = modifier.size(size))
}

private fun IconId.drawing(): ImageVector? = when (this) {
    IconId.MENU_ARROW_LEFT, IconId.LIVE_ARROW_LEFT -> Icons.AutoMirrored.Filled.KeyboardArrowLeft
    IconId.MENU_ARROW_RIGHT, IconId.LIVE_ARROW_RIGHT -> Icons.AutoMirrored.Filled.KeyboardArrowRight
    IconId.MENU_ARROW_UP, IconId.LIVE_ARROW_UP -> Icons.Default.KeyboardArrowUp
    IconId.MENU_ARROW_DOWN, IconId.LIVE_ARROW_DOWN -> Icons.Default.KeyboardArrowDown
    IconId.LIVE_CANCEL_ONE_BUTTON, IconId.LIVE_CANCEL_TWO_BUTTONS -> Icons.Default.Close
    IconId.LIVE_HANG_UP_ONE_BUTTON, IconId.LIVE_HANG_UP_TWO_BUTTONS -> Icons.Default.CallEnd
    IconId.LIVE_CALL -> Icons.Default.Call
    IconId.LIVE_PLAY -> Icons.Default.PlayArrow
    IconId.LIVE_PAUSE -> Icons.Default.Pause
    IconId.LIVE_NEXT -> Icons.Default.SkipNext
    IconId.LIVE_RETRY -> Icons.Default.Refresh
    IconId.LIVE_REPLY -> Icons.AutoMirrored.Filled.Reply
    else -> ridingIcon()
}

/** What happens on that page, beside a picture of the press that does it. */
@Composable
internal fun CaptionLine(scene: DashScene) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        scene.key?.let { HandlebarDpad(it, scene.gesture, Modifier.size(56.dp)) }
        Text(stringResource(scene.caption), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    }
}

/** What is heard in the helmet with that page, in the words the voice uses. [languageTag] is the language it speaks, or null for the one of the app. */
@Composable
internal fun SpokenLine(request: SpeechRequest, verbosity: VoiceVerbosity, languageTag: String?) {
    val cluster = rememberClusterContext(languageTag)
    val isSilent = verbosity == VoiceVerbosity.NONE
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), Arrangement.spacedBy(12.dp)) {
        Icon(
            if (isSilent) Icons.Default.VoiceOverOff else Icons.Default.RecordVoiceOver,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = if (isSilent) stringResource(R.string.setup_heard_nothing)
            else stringResource(R.string.setup_heard, request.words(cluster.current(), withHelp = verbosity == VoiceVerbosity.ADVANCED)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun SpeechRequest.words(context: Context, withHelp: Boolean): String {
    val args = args.map { (it as SpeechArg.Text).value }.toTypedArray()
    val said = context.getString(token.phrases().tft, *args)
    val help = helpString()?.takeIf { withHelp } ?: return said
    val buttons = HandlebarNames.FOUR_WAY_PAD.inOrder.map { context.getString(it) }.toTypedArray()
    return "${said.trimEnd('.')}${if (said.last() in "?!") "" else "."} ${context.getString(help, *buttons)}"
}
