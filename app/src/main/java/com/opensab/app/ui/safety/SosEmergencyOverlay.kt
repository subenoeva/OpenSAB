package com.opensab.app.ui.safety

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.isOutOfBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventHandler
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.opensab.app.R
import com.opensab.app.source.safety.CrashAlertText
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.LightSystemBarIcons
import com.opensab.app.ui.common.LocalSosShown
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.cluster.safety.AlertRunId
import com.opensab.cluster.safety.AlertSnapshot
import com.opensab.cluster.safety.CrashAlertState

/**
 * [content], and a crash alert over all of it while there is one.
 *
 * The app under it is out of reach and still there: its screens, their ViewModels and the navigation
 * stay as they were, so it comes back where it was. Its dialogs step aside through [LocalSosShown].
 */
@Composable
internal fun SosHost(
    alert: AlertSnapshot,
    handlebarHeard: Boolean,
    onCancel: (runId: AlertRunId, isSimulation: Boolean) -> Unit,
    onDismiss: (AlertRunId) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val sosShown = alert.state !is CrashAlertState.Idle
    CompositionLocalProvider(LocalSosShown provides sosShown) {
        Box(modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().outOfReachWhile(sosShown)) { content() }
            if (sosShown) {
                PutKeyboardAway()
                SwallowBack()
                SosEmergencyOverlay(alert, handlebarHeard, onCancel, onDismiss)
            }
        }
    }
}

/**
 * The one screen of a crash alert, in the app and over the lock screen. It shows what the controller
 * says and has no clock of its own, so a rotation changes nothing.
 *
 * There is one button at most, and it belongs to the run and to the purpose it was drawn for. The
 * seconds do not disturb a press in progress; another alert, or the SMS leaving, ends it.
 */
@Composable
internal fun SosEmergencyOverlay(
    alert: AlertSnapshot,
    handlebarHeard: Boolean,
    onCancel: (runId: AlertRunId, isSimulation: Boolean) -> Unit,
    onDismiss: (AlertRunId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shown = alert.presentation(handlebarHeard) ?: return
    val title = stringResource(shown.title)
    LightSystemBarIcons()
    KeepScreenOn()
    Surface(
        modifier = modifier.fillMaxSize().semantics { paneTitle = title },
        color = SosBackground,
        contentColor = Color.White,
    ) {
        BoxWithConstraints(Modifier.border(4.dp, SosFrame).safeDrawingPadding()) {
            val wide = maxWidth > maxHeight
            val short = maxHeight < if (wide) 300.dp else 480.dp
            val buttonHeight = when {
                maxHeight >= 220.dp && !(short && !wide) -> 120.dp
                maxHeight >= 220.dp -> 96.dp
                else -> 64.dp
            }
            val words = @Composable { place: Modifier -> AlertWords(alert.state, shown, title, short, place) }
            val button = @Composable { place: Modifier ->
                AlertButton(shown, place.heightIn(min = buttonHeight)) {
                    when (shown.button) {
                        AlertButton.CANCEL_SOS -> onCancel(shown.runId, false)
                        AlertButton.CANCEL_TEST -> onCancel(shown.runId, true)
                        AlertButton.DISMISS -> onDismiss(shown.runId)
                        null -> Unit
                    }
                }
            }
            val margin = if (short) 12.dp else 24.dp
            if (wide) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(margin),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    words(Modifier.weight(1f).fillMaxHeight())
                    if (shown.button != null) button(Modifier.weight(1f))
                }
            } else {
                Column(Modifier.fillMaxSize().padding(margin), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    words(Modifier.weight(1f).fillMaxWidth())
                    button(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/** It gives way to the button: what does not fit scrolls. */
@Composable
private fun AlertWords(
    state: CrashAlertState,
    shown: AlertPresentation,
    title: String,
    short: Boolean,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val titleFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { titleFocus.requestFocus() }
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(if (short) 4.dp else 12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.focusRequester(titleFocus).focusable().semantics { heading() },
        )
        if (shown.seconds != null) {
            Text(
                text = "${shown.seconds}",
                style = MaterialTheme.typography.displayLarge.copy(
                    fontSize = if (short) 48.sp else 72.sp,
                    lineHeight = if (short) 52.sp else 80.sp,
                    fontFeatureSettings = "tnum",
                ),
                fontWeight = FontWeight.Bold,
            )
        }
        Text(
            text = CrashAlertText.body(context, state),
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            // Read out when it changes, except for the seconds: one a second would talk over everything.
            modifier = if (shown.seconds != null) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
        )
        if (shown.offersHandlebar) {
            Text(
                text = stringResource(R.string.crash_alert_handlebar),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun AlertButton(shown: AlertPresentation, modifier: Modifier, onTap: () -> Unit) {
    val button = shown.button ?: return
    val cancels = button != AlertButton.DISMISS
    key(shown.runId, button) {
        Button(
            onClick = onTap,
            shape = OpenSabShapes.Card,
            border = BorderStroke(2.dp, Color.White),
            colors = ButtonDefaults.buttonColors(
                containerColor = if (cancels) Color.White else SosBackground,
                contentColor = if (cancels) SosBackground else Color.White,
            ),
            modifier = modifier.onlyDeliberateTaps(),
        ) {
            Text(
                text = stringResource(button.label),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/**
 * Spoils a touch that drags, that leaves the button or that a second finger joins, before the button
 * under it can take it for a tap. The hand shakes on a motorcycle, so what counts as dragging is far
 * more than usual. The up counts too: it may be the first news of a finger that is already outside,
 * and the button would take it for a tap without looking at where it is.
 */
private fun Modifier.onlyDeliberateTaps(): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var event = currentEvent
        var spoilt = false
        while (true) {
            spoilt = spoilt || event.changes.size > 1 ||
                event.changes.any {
                    it.isOutOfBounds(size, Size.Zero) ||
                        (it.position - down.position).getDistance() > MaxDrift.toPx()
                }
            if (spoilt) event.changes.forEach { it.consume() }
            if (event.changes.none { it.pressed }) break
            event = awaitPointerEvent(PointerEventPass.Initial)
        }
    }
}

/**
 * Nothing under the alert hears a touch, a key or a screen reader. A finger that was already down when
 * the alert came up lifts on nothing.
 */
private fun Modifier.outOfReachWhile(sosShown: Boolean): Modifier = this
    .focusProperties { onEnter = { if (sosShown) cancelFocusChange() } }
    .focusGroup()
    .onPreviewKeyEvent { sosShown && it.key != Key.VolumeUp && it.key != Key.VolumeDown }
    .pointerInput(sosShown) {
        if (sosShown) awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
    .then(if (sosShown) Modifier.clearAndSetSemantics {} else Modifier)

@Composable
private fun PutKeyboardAway() {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        focus.clearFocus(force = true)
        keyboard?.hide()
    }
}

/**
 * Back does nothing on an alert. Above every other handler and not only the last to arrive: a screen
 * that changes underneath, as when the motorcycle is lost, would register its own after this one.
 */
@Composable
private fun SwallowBack() {
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher ?: return
    DisposableEffect(dispatcher) {
        val handler = object : NavigationEventHandler<NavigationEventInfo>(NavigationEventInfo.None, isBackEnabled = true) {
            override fun onBackCompleted() = Unit
        }
        dispatcher.addHandler(handler, NavigationEventDispatcher.PRIORITY_OVERLAY)
        onDispose { handler.remove() }
    }
}

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

internal val SosBackground = Color(0xFF1C0608)
private val SosFrame = Color(0xFFDC2626)
private val MaxDrift = 48.dp

@Preview(name = "Portrait", widthDp = 412, heightDp = 892)
@Preview(name = "Landscape", widthDp = 892, heightDp = 412)
@Preview(name = "Short", widthDp = 720, heightDp = 270)
@Preview(name = "Large font", widthDp = 360, heightDp = 640, fontScale = 2f)
@Composable
private fun SosEmergencyOverlayPreview() {
    OpenSABTheme {
        SosEmergencyOverlay(AlertSnapshot(AlertRunId("preview"), CrashAlertState.Countdown(12)), true, { _, _ -> }, {})
    }
}
