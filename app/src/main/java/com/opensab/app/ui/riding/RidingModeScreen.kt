package com.opensab.app.ui.riding

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.dashboard.mirror.toComposeColor
import com.opensab.app.ui.dashboard.mirror.ui
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId

/**
 * OpenSAB's own menu at arm's length, for a phone on the handlebar. It is always dark, whatever the
 * theme of the app, and it says whose menu it is: the dash shows the same page in its own way.
 */
@Composable
fun RidingModeScreen(
    state: RidingModeUiState,
    onIntent: (RidingModeUiIntent) -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler { onIntent(RidingModeUiIntent.Back) }

    OpenSABTheme(darkTheme = true) {
        LightSystemBarIcons()
        Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                val live = (state.stage as? RidingStage.Live)?.mirror
                // An alert leaves one thing to do: nothing else may be within reach of a glove.
                val alerting = live?.crashAction() != null
                TopRow(
                    menu = live?.takeUnless { alerting }?.menuAction(),
                    onMenu = { action -> live?.let { onIntent(RidingModeUiIntent.Press(action.functionId, it.renderToken)) } },
                    onClose = { onIntent(RidingModeUiIntent.Close) }.takeUnless { alerting }
                )
                Spacer(Modifier.height(8.dp))
                when (val stage = state.stage) {
                    RidingStage.Disconnected ->
                        Notice(R.string.riding_disconnected_title, R.string.riding_disconnected_body)

                    RidingStage.Connecting ->
                        Notice(R.string.riding_connecting_title, R.string.riding_connecting_body, busy = true)

                    is RidingStage.DashKeepsScreen -> Notice(
                        title = R.string.riding_dash_screen_title,
                        body = if (stage.overdue) R.string.mirror_state_grant_overdue_body else R.string.riding_dash_screen_body,
                        action = R.string.mirror_state_request_handover,
                        onAction = { onIntent(RidingModeUiIntent.RequestHandover) }
                    )

                    RidingStage.WaitingForDash ->
                        Notice(R.string.mirror_state_handover_pending, R.string.riding_waiting_body, busy = true)

                    is RidingStage.Live ->
                        if (alerting) AlertPage(stage.mirror, state.alert, onIntent) else LivePage(stage.mirror, onIntent)
                }
            }
        }
    }
}

@Composable
private fun TopRow(menu: MirrorAction?, onMenu: (MirrorAction) -> Unit, onClose: (() -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (menu != null) PadButton(menu, height = 64.dp, enabled = true, onPress = { onMenu(menu) })
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.riding_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = stringResource(R.string.riding_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (onClose != null) {
            FilledTonalIconButton(onClick = onClose, modifier = Modifier.size(64.dp)) {
                Icon(Icons.Filled.Close, stringResource(R.string.riding_close), Modifier.size(32.dp))
            }
        }
    }
}

/**
 * The page of a crash alert, with the one button that ends it. The button talks to the controller of
 * the alert and says what it cancels, so it survives the page being redrawn on every second.
 */
@Composable
private fun AlertPage(
    mirror: MirrorState.Projecting,
    alert: CrashAlertState,
    onIntent: (RidingModeUiIntent) -> Unit
) {
    Column {
        RidingPage(mirror.page, canTapEntry = { false }, onTapEntry = {}, modifier = Modifier.weight(1f))
        val label = alert.cancelLabelRes() ?: return@Column
        key(label) {
            Button(
                onClick = { onIntent(RidingModeUiIntent.CancelAlert(alert)) },
                shape = OpenSabShapes.Card,
                modifier = Modifier.padding(top = 24.dp).fillMaxWidth().heightIn(min = 120.dp)
            ) {
                Text(stringResource(label), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** Null when there is nothing left to cancel: once it is being sent, nobody can call it back. */
@StringRes
private fun CrashAlertState.cancelLabelRes(): Int? = when (this) {
    is CrashAlertState.Countdown -> if (isSimulation) R.string.riding_cancel_test else R.string.riding_cancel_sos
    is CrashAlertState.SosSent, CrashAlertState.SosFailed -> R.string.mirror_action_dismiss
    CrashAlertState.Idle, CrashAlertState.SosSending -> null
}

@Composable
private fun LivePage(mirror: MirrorState.Projecting, onIntent: (RidingModeUiIntent) -> Unit) {
    val press = { functionId: FunctionId -> onIntent(RidingModeUiIntent.Press(functionId, mirror.renderToken)) }
    val content = @Composable { contentModifier: Modifier ->
        Column(contentModifier) {
            DeliveryNotice(mirror.delivery)
            val popUp = mirror.popUp
            if (popUp != null) {
                PopUpText(popUp, Modifier.weight(1f))
            } else {
                RidingPage(
                    page = mirror.page,
                    canTapEntry = { index -> mirror.tapOn(index) != null },
                    onTapEntry = { index ->
                        when (val tap = mirror.tapOn(index)) {
                            is RidingTap.Select -> onIntent(RidingModeUiIntent.Select(tap.index, mirror.renderToken))
                            is RidingTap.Press -> press(tap.functionId)
                            null -> Unit
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
    val pad = @Composable { padModifier: Modifier ->
        // Under a notice the page hears nothing, so the only button left is the one that clears it.
        val shown = mirror.popUp?.let { RidingPad(it.actions.firstOrNull(), emptyList(), emptyList()) }
            ?: ridingPadOf(mirror.page)
        Pad(shown, mirror::targetOf, press, padModifier) {
            if (mirror.popUp == null && mirror.page.actions.any { it.purpose is MirrorPurpose.TriggerGarage }) {
                Text(stringResource(R.string.riding_garage_handlebar), style = MaterialTheme.typography.titleLarge)
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                content(Modifier.weight(1.3f).fillMaxHeight())
                pad(Modifier.weight(1f).align(Alignment.CenterVertically).verticalScroll(rememberScrollState()))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                content(Modifier.weight(1f).fillMaxWidth())
                pad(Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun PopUpText(popUp: MirrorPopUp, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.Center
    ) {
        Text(popUp.message, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
    }
}

/** Only when the dash may be showing something else: a rider does not need to hear that all is well. */
@Composable
private fun DeliveryNotice(delivery: MirrorDelivery) {
    val text = when (delivery) {
        MirrorDelivery.InFlight, MirrorDelivery.Confirmed -> return
        MirrorDelivery.HandoverUnconfirmed -> R.string.riding_dash_unconfirmed
        is MirrorDelivery.Rejected, MirrorDelivery.TimedOut -> R.string.riding_dash_behind
    }
    Surface(
        shape = OpenSabShapes.Control,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(stringResource(text), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(12.dp))
    }
}

@Composable
private fun Pad(
    pad: RidingPad,
    targetOf: (MirrorAction) -> RidingTarget,
    onPress: (FunctionId) -> Unit,
    modifier: Modifier = Modifier,
    hint: @Composable () -> Unit
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        hint()
        pad.primary?.let {
            // A finger that came down on one target must not act on the one that took its place.
            key(targetOf(it)) {
                PadButton(it, height = 96.dp, enabled = it.enabled, main = true, modifier = Modifier.fillMaxWidth()) { onPress(it.functionId) }
            }
        }
        PadRow(pad.side, targetOf, height = 80.dp, labelled = true, onPress = onPress)
        PadRow(pad.volume, targetOf, height = 72.dp, labelled = false, onPress = onPress)
    }
}

@Composable
private fun PadRow(
    actions: List<MirrorAction>,
    targetOf: (MirrorAction) -> RidingTarget,
    height: Dp,
    labelled: Boolean,
    onPress: (FunctionId) -> Unit
) {
    if (actions.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        actions.forEach { action ->
            key(targetOf(action)) {
                PadButton(action, height, enabled = action.enabled, labelled = labelled, modifier = Modifier.weight(1f)) {
                    onPress(action.functionId)
                }
            }
        }
    }
}

@Composable
private fun PadButton(
    action: MirrorAction,
    height: Dp,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    main: Boolean = false,
    labelled: Boolean = true,
    onPress: () -> Unit
) {
    val ui = action.token.ui()
    val label = stringResource(ui.labelRes)
    val description = stringResource(
        if (enabled) R.string.cd_mirror_action else R.string.cd_mirror_action_disabled,
        label
    )
    val content = @Composable {
        Icon(ui.icon, contentDescription = null, modifier = Modifier.size(if (main) 40.dp else 32.dp))
        if (labelled) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = label,
                style = if (main) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
    val sized = modifier.heightIn(min = height).semantics { contentDescription = description }
    val callColors = action.token.callColors()
    if (main || callColors != null) {
        Button(onPress, sized, enabled, OpenSabShapes.Card, callColors ?: ButtonDefaults.buttonColors()) { content() }
    } else {
        FilledTonalButton(onPress, sized, enabled, OpenSabShapes.Card) { content() }
    }
}

/** Answering is green and hanging up red, the one colour code nobody has to read. */
@Composable
private fun MirrorActionToken.callColors(): ButtonColors? = when (this) {
    MirrorActionToken.ACCEPT_CALL, MirrorActionToken.PLACE_CALL -> ColorId.POSITIVE
    MirrorActionToken.REJECT_CALL, MirrorActionToken.HANG_UP -> ColorId.NEGATIVE
    else -> null
}?.let { ButtonDefaults.buttonColors(containerColor = it.toComposeColor(), contentColor = Color.White) }

/** Every state without a page: what is happening, in one sentence, and the way on if there is one. */
@Composable
private fun Notice(
    @StringRes title: Int,
    @StringRes body: Int,
    busy: Boolean = false,
    @StringRes action: Int? = null,
    onAction: () -> Unit = {}
) {
    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(64.dp))
        Text(
            text = stringResource(title),
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(body),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (action != null) {
            Button(
                onClick = onAction,
                shape = OpenSabShapes.Card,
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp)
            ) {
                Text(stringResource(action), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** The screen is dark under a light theme too, so the clock and the battery have to turn white. */
@Composable
private fun LightSystemBarIcons() {
    val window = LocalActivity.current?.window ?: return
    val view = LocalView.current
    DisposableEffect(window, view) {
        val controller = WindowCompat.getInsetsController(window, view)
        val status = controller.isAppearanceLightStatusBars
        val navigation = controller.isAppearanceLightNavigationBars
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
        onDispose {
            controller.isAppearanceLightStatusBars = status
            controller.isAppearanceLightNavigationBars = navigation
        }
    }
}

@Preview(name = "Riding mode, portrait", widthDp = 400, heightDp = 860)
@Preview(name = "Riding mode, landscape", widthDp = 860, heightDp = 400)
@Composable
private fun RidingModeScreenPreview(
    @PreviewParameter(RidingModePreviewProvider::class) state: RidingModeUiState
) {
    RidingModeScreen(state = state, onIntent = {})
}
