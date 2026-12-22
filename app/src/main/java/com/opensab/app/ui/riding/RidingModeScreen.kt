package com.opensab.app.ui.riding

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import com.opensab.app.source.safety.CrashAlertText
import com.opensab.app.theme.Graphite30
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.TouchInstant
import com.opensab.app.ui.common.touchInstant
import com.opensab.app.ui.dashboard.mirror.answersCall
import com.opensab.app.ui.dashboard.mirror.drawingFor
import com.opensab.app.ui.dashboard.mirror.toComposeColor
import com.opensab.app.ui.dashboard.mirror.ui
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.AlertSnapshot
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
    // Settled here, on what is drawn as the gesture is made: whatever comes up later is not what the
    // rider wanted to leave.
    BackHandler {
        when (val back = state.stage.back(alertUp = state.alert.state !is CrashAlertState.Idle)) {
            is RidingBack.Press -> onIntent(RidingModeUiIntent.Press(back.functionId, back.renderToken, System.nanoTime()))
            RidingBack.Close -> onIntent(RidingModeUiIntent.Close)
            RidingBack.Stay -> Unit
        }
    }

    OpenSABTheme(darkTheme = true) {
        LightSystemBarIcons()
        val fingers = remember { mutableIntStateOf(0) }
        Surface(modifier = modifier.fillMaxSize().countingFingers(fingers), color = MaterialTheme.colorScheme.background) {
            BoxWithConstraints(Modifier.safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                val live = (state.stage as? RidingStage.Live)?.mirror
                // An alert leaves one thing to do: nothing else may be within reach of a glove. It does
                // not wait for the cluster to show it, nor does it go when the motorcycle is lost.
                if (state.alert.state !is CrashAlertState.Idle) {
                    AlertPage(state.alert, wide = maxWidth > maxHeight, onIntent)
                } else if (live != null && live.page.alertRun == null) {
                    LivePage(live, maxWidth, maxHeight, severalFingers = { fingers.intValue > 1 }, onIntent)
                } else {
                    Column {
                        Header(menu = null, exit = Exit.Close, onIntent = onIntent)
                        Spacer(Modifier.height(HeaderGap))
                        when (val stage = state.stage) {
                            RidingStage.Disconnected ->
                                Notice(R.string.riding_disconnected_title, R.string.riding_disconnected_body)

                            RidingStage.Connecting ->
                                Notice(R.string.riding_connecting_title, R.string.riding_connecting_body)

                            is RidingStage.DashKeepsScreen -> Notice(
                                title = R.string.riding_dash_screen_title,
                                body = if (stage.overdue) R.string.mirror_state_grant_overdue_body else R.string.riding_dash_screen_body,
                                action = R.string.mirror_state_request_handover,
                                onAction = { onIntent(RidingModeUiIntent.RequestHandover) }
                            )

                            RidingStage.WaitingForDash ->
                                Notice(R.string.mirror_state_handover_pending, R.string.riding_waiting_body)

                            // The page of an alert that is over, until the cluster gets the next one.
                            is RidingStage.Live -> Unit
                        }
                    }
                }
            }
        }
    }
}

/** How many fingers are on the glass, wherever they are: a held button gives up at the second. */
private fun Modifier.countingFingers(fingers: MutableIntState): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            fingers.intValue = awaitPointerEvent(PointerEventPass.Initial).changes.count { it.pressed }
        }
    }
}

/** Out of riding mode. Neither of them touches the session or the call. */
private enum class Exit { Close, BackToPhone }

/**
 * [menu] is what pressing the menu button does, when there is a menu to go to. [narrow] when the
 * buttons leave the title no room to be read, and then it is not there at all.
 */
@Composable
private fun Header(
    menu: ((pressedAt: Long) -> Unit)?,
    exit: Exit?,
    narrow: Boolean = false,
    onIntent: (RidingModeUiIntent) -> Unit
) {
    val largeFont = LocalDensity.current.fontScale > LargeFont
    val titled = !(narrow || largeFont) || (menu == null && exit != Exit.BackToPhone)
    Row(
        modifier = Modifier.height(HeaderHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PadGap)
    ) {
        if (menu != null) {
            val ui = MirrorActionToken.OPEN_ROOT_MENU.ui()
            PadButton(
                label = stringResource(ui.labelRes),
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                modifier = Modifier.widthIn(min = 132.dp).fillMaxHeight(),
                colors = ButtonDefaults.buttonColors(containerColor = Graphite30, contentColor = Color.White),
                onPress = { _, pressedAt -> menu(pressedAt) }
            )
        }
        if (!titled) Spacer(Modifier.weight(1f)) else Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.riding_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            // The bar does not grow with the font, so with a large one the title has it to itself.
            if (!largeFont) {
                Text(
                    text = stringResource(R.string.riding_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        when (exit) {
            Exit.Close -> FilledTonalIconButton(
                onClick = { onIntent(RidingModeUiIntent.Close) },
                modifier = Modifier.size(HeaderHeight)
            ) {
                Icon(Icons.Filled.Close, stringResource(R.string.riding_close), Modifier.size(32.dp))
            }

            Exit.BackToPhone -> PadButton(
                label = stringResource(R.string.riding_back_to_phone),
                icon = null,
                modifier = Modifier.widthIn(min = 132.dp).fillMaxHeight(),
                colors = ButtonDefaults.buttonColors(containerColor = Graphite30, contentColor = Color.White),
                onPress = { _, _ -> onIntent(RidingModeUiIntent.Close) }
            )

            null -> Unit
        }
    }
}

/**
 * A crash alert, in the words of its notification, and the one button that ends it. The button is
 * there only while cancelling prevents something, and belongs to the run it was drawn for: the
 * seconds passing keep it, and a finger that came down on one alert lifts on nothing in the next.
 */
@Composable
private fun AlertPage(alert: AlertSnapshot, wide: Boolean, onIntent: (RidingModeUiIntent) -> Unit) {
    val words = @Composable { modifier: Modifier -> AlertText(alert.state, modifier) }
    val runId = alert.runId?.takeIf { alert.state.isCancellable }
    val cancel = @Composable { modifier: Modifier ->
        if (runId != null) key(runId) {
            Button(
                onClick = { onIntent(RidingModeUiIntent.CancelAlert(runId)) },
                shape = OpenSabShapes.Card,
                modifier = modifier.heightIn(min = 120.dp)
            ) {
                Text(
                    text = stringResource(
                        if (alert.state.isSimulationState()) R.string.riding_cancel_test else R.string.riding_cancel_sos
                    ),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
    if (wide) {
        Row(horizontalArrangement = Arrangement.spacedBy(PaneGap), verticalAlignment = Alignment.CenterVertically) {
            words(Modifier.weight(1f).fillMaxHeight())
            cancel(Modifier.weight(1f))
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(PaneGap)) {
            words(Modifier.weight(1f).fillMaxWidth())
            cancel(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun AlertText(state: CrashAlertState, modifier: Modifier) {
    val context = LocalContext.current
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = CrashAlertText.title(context, state),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        if (state is CrashAlertState.Countdown) {
            Text("${state.secondsRemaining}", style = MaterialTheme.typography.displayLarge, fontWeight = FontWeight.Bold)
        }
        Text(CrashAlertText.body(context, state), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
    }
}

/**
 * Header, page and pad. On its side the page and the pad share the width, and when there is little
 * height the header moves over the page so that the pad keeps all of it.
 */
@Composable
private fun LivePage(
    mirror: MirrorState.Projecting,
    width: Dp,
    height: Dp,
    severalFingers: () -> Boolean,
    onIntent: (RidingModeUiIntent) -> Unit
) {
    // Where the rider has turned the list to, until the cursor or the list itself changes. The names tell
    // that and not the subjects: an entry may open something else without having moved.
    val items = mirror.page.content as? MirrorContent.Items
    var turned by remember(mirror.mount, items?.selectedIndex, items?.entries?.map { it.title }) {
        mutableStateOf<IntRange?>(null)
    }
    val focusInSight = turned?.let { rows -> items != null && items.selectedIndex in rows } ?: true
    // Under a notice the page hears nothing, so the only button left is the one that clears it.
    val pad = mirror.popUp?.let { RidingPad(it.actions.firstOrNull(), emptyList(), emptyList()) }
        ?: ridingPadOf(mirror.page, focusInSight)
    val wide = width > height
    val short = wide && height < ShortHeight
    val belowHeader = height - HeaderHeight - HeaderGap
    val padWidth = if (wide) (width - PaneGap) * 0.52f else width
    val padHeight = if (short) height else if (wide) belowHeader else belowHeader - PadGap - LeastContent
    val layout = ridingPadLayoutOf(pad, padWidth, padHeight, LocalDensity.current.fontScale)

    val header = @Composable {
        val menu = mirror.menuAction()?.takeUnless { mirror.page.content.isLiveCall }
        key(menu?.let(mirror::targetOf)) {
            Header(
                menu = menu?.let { { at -> onIntent(RidingModeUiIntent.Press(it.functionId, mirror.renderToken, at)) } },
                exit = if (mirror.page.content.isLiveCall) Exit.BackToPhone else Exit.Close,
                narrow = short,
                onIntent = onIntent
            )
        }
        Spacer(Modifier.height(HeaderGap))
    }
    val content = @Composable { modifier: Modifier -> LiveContent(mirror, turned, onTurn = { turned = it }, onIntent, modifier) }
    val controls = @Composable {
        Pad(layout, padWidth, mirror, severalFingers) { functionId, renderToken, pressedAt ->
            onIntent(RidingModeUiIntent.Press(functionId, renderToken, pressedAt))
        }
    }

    when {
        short -> Row(horizontalArrangement = Arrangement.spacedBy(PaneGap)) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                header()
                content(Modifier.weight(1f))
            }
            if (!layout.isEmpty) Box(Modifier.width(padWidth).fillMaxHeight(), Alignment.Center) { controls() }
        }

        wide -> Column {
            header()
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(PaneGap)) {
                content(Modifier.weight(1f).fillMaxHeight())
                if (!layout.isEmpty) Box(Modifier.width(padWidth).fillMaxHeight(), Alignment.Center) { controls() }
            }
        }

        else -> Column {
            header()
            content(Modifier.weight(1f).fillMaxWidth())
            if (!layout.isEmpty) {
                Spacer(Modifier.height(PadGap))
                controls()
            }
        }
    }
}

@Composable
private fun LiveContent(
    mirror: MirrorState.Projecting,
    turned: IntRange?,
    onTurn: (IntRange?) -> Unit,
    onIntent: (RidingModeUiIntent) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier) {
        DeliveryNotice(mirror.delivery)
        val popUp = mirror.popUp
        if (popUp != null) {
            PopUpText(popUp, Modifier.weight(1f))
        } else {
            key(mirror.mount) {
                RidingPage(
                    page = mirror.page,
                    turned = turned,
                    onTurn = onTurn,
                    canTapEntry = { index -> mirror.tapOn(index) != null },
                    onTapEntry = { index, at ->
                        when (val tap = mirror.tapOn(index)) {
                            is RidingTap.Select -> onIntent(RidingModeUiIntent.Select(tap.index, mirror.renderToken, at))
                            is RidingTap.Press -> onIntent(RidingModeUiIntent.Press(tap.functionId, mirror.renderToken, at))
                            null -> Unit
                        }
                    },
                    modifier = Modifier.weight(1f)
                )
            }
            if (mirror.page.actions.any { it.purpose is MirrorPurpose.TriggerGarage }) {
                Text(stringResource(R.string.riding_garage_handlebar), style = MaterialTheme.typography.titleLarge)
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

/** Which page of the pad is showing. It is the pad's own business: the engine never hears of it. */
private data class PadPage(val volume: Boolean = false, val index: Int = 0)

@Composable
private fun Pad(
    layout: RidingPadLayout,
    width: Dp,
    mirror: MirrorState.Projecting,
    severalFingers: () -> Boolean,
    onPress: (functionId: FunctionId, renderToken: Long, pressedAt: Long) -> Unit
) {
    // Another page of the menu starts from its own first buttons.
    var shown by remember(mirror.mount, mirror.popUp?.id, layout.main.size, layout.volumePages.size) {
        mutableStateOf(PadPage())
    }
    val cells = (if (shown.volume) layout.volumePages else layout.main).getOrNull(shown.index).orEmpty()
    val gap = if (mirror.page.content.isLiveCall) OpposedGap else PadGap

    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(PadGap)) {
        if (cells.isNotEmpty()) {
            PadRow(cells, width, layout.mainHeight, gap, labelled = !shown.volume, mirror, severalFingers, onPress) { cell ->
                shown = when (cell) {
                    PadCell.More -> shown.copy(index = shown.index + 1)
                    PadCell.Volume -> PadPage(volume = true)
                    PadCell.Back, is PadCell.Do -> PadPage()
                }
            }
        }
        if (layout.volumeRow.isNotEmpty()) {
            PadRow(layout.volumeRow, width, layout.volumeHeight, PadGap, labelled = false, mirror, severalFingers, onPress) {}
        }
    }
}

@Composable
private fun PadRow(
    cells: List<PadCell>,
    width: Dp,
    height: Dp,
    gap: Dp,
    labelled: Boolean,
    mirror: MirrorState.Projecting,
    severalFingers: () -> Boolean,
    onPress: (functionId: FunctionId, renderToken: Long, pressedAt: Long) -> Unit,
    onTurn: (PadCell) -> Unit
) {
    val stacked = padCellWidth(width, cells.size) < StackedWidth * LocalDensity.current.fontScale
    // The volume row already comes down, mute, up.
    val ordered = if (labelled) cells.inHandlebarOrder() else cells
    Row(Modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(gap)) {
        ordered.forEach { cell ->
            // A finger that came down on one target must not act on the one that took its place. What
            // answers a call is the same button whatever the pad has beside it by then.
            key(if (cell is PadCell.Do) mirror.targetOf(cell.action) else cell, cells.takeUnless { cell is PadCell.Do && cell.action.answersCall }) {
                val modifier = Modifier.weight(cell.weight()).fillMaxHeight()
                when (cell) {
                    is PadCell.Do -> ActionButton(cell.action, mirror.renderToken, modifier, labelled, stacked, severalFingers) { drawing, at ->
                        onPress(cell.action.functionId, drawing, at)
                    }
                    PadCell.More -> TurnButton(R.string.riding_more, Icons.Filled.MoreHoriz, modifier, labelled, stacked) { onTurn(cell) }
                    PadCell.Volume -> TurnButton(R.string.riding_volume, Icons.AutoMirrored.Filled.VolumeUp, modifier, labelled, stacked) { onTurn(cell) }
                    PadCell.Back -> TurnButton(R.string.riding_back, Icons.AutoMirrored.Filled.ArrowBack, modifier, labelled, stacked) { onTurn(cell) }
                }
            }
        }
    }
}

/** Left, main and right as on the handlebar, and the way to other buttons always last. */
private fun List<PadCell>.inHandlebarOrder(): List<PadCell> = sortedBy { cell ->
    when ((cell as? PadCell.Do)?.action?.slot) {
        MirrorSlot.PRIMARY -> 1
        MirrorSlot.RIGHT -> 2
        null -> 3
        else -> 0
    }
}

/** Play and pause are pressed more than anything else on their page. */
private fun PadCell.weight(): Float = when ((this as? PadCell.Do)?.action?.token) {
    MirrorActionToken.PLAY, MirrorActionToken.PAUSE -> 1.3f
    else -> 1f
}

@Composable
private fun ActionButton(
    action: MirrorAction,
    renderToken: Long,
    modifier: Modifier,
    labelled: Boolean,
    stacked: Boolean,
    severalFingers: () -> Boolean,
    onPress: (renderToken: Long, pressedAt: Long) -> Unit
) {
    val onTouch = { drawing: Long, pressedAt: Long ->
        onPress(action.drawingFor(touched = drawing, latest = renderToken), pressedAt)
    }
    val ui = action.token.ui()
    val holdLabels = action.token.holdLabels()
    if (holdLabels != null) {
        SafeHoldButton(
            label = stringResource(holdLabels.first),
            confirmLabel = stringResource(holdLabels.second),
            icon = ui.icon,
            color = ColorId.NEGATIVE.toComposeColor(),
            onHeld = onTouch,
            drawing = renderToken,
            about = action.subject,
            interrupted = severalFingers,
            showIcon = !(stacked && LocalDensity.current.fontScale > LargeFont),
            modifier = modifier
        )
        return
    }
    val label = stringResource(ui.labelRes)
    val answers = action.token == MirrorActionToken.ACCEPT_CALL || action.token == MirrorActionToken.PLACE_CALL
    PadButton(
        label = label,
        icon = ui.icon,
        modifier = modifier,
        description = stringResource(if (action.enabled) R.string.cd_mirror_action else R.string.cd_mirror_action_disabled, label),
        enabled = action.enabled,
        labelled = labelled,
        stacked = stacked,
        colors = when {
            answers -> ButtonDefaults.buttonColors(containerColor = ColorId.POSITIVE.toComposeColor(), contentColor = Color.White)
            action.slot == MirrorSlot.PRIMARY -> ButtonDefaults.buttonColors()
            else -> ButtonDefaults.filledTonalButtonColors()
        },
        drawing = renderToken,
        onPress = onTouch
    )
}

/** Turning a caller away and hanging up are held: neither can be taken back. */
private fun MirrorActionToken.holdLabels(): Pair<Int, Int>? = when (this) {
    MirrorActionToken.REJECT_CALL -> R.string.riding_hold_reject to R.string.riding_confirm_reject
    MirrorActionToken.HANG_UP -> R.string.riding_hold_hang_up to R.string.riding_confirm_hang_up
    else -> null
}

@Composable
private fun TurnButton(
    @StringRes label: Int,
    icon: ImageVector,
    modifier: Modifier,
    labelled: Boolean,
    stacked: Boolean,
    onPress: () -> Unit
) {
    PadButton(
        label = stringResource(label),
        icon = icon,
        modifier = modifier,
        labelled = labelled,
        stacked = stacked,
        colors = ButtonDefaults.buttonColors(containerColor = Graphite30, contentColor = Color.White),
        onPress = { _, _ -> onPress() }
    )
}

@Composable
private fun PadButton(
    label: String,
    icon: ImageVector?,
    modifier: Modifier,
    colors: ButtonColors,
    description: String = label,
    enabled: Boolean = true,
    labelled: Boolean = true,
    stacked: Boolean = false,
    drawing: Long = 0L,
    onPress: (drawing: Long, pressedAt: Long) -> Unit
) {
    val touch = remember { TouchInstant() }
    SideEffect { touch.drawing = drawing }
    val words = @Composable {
        Text(
            text = label,
            style = if (stacked) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = if (stacked || LocalDensity.current.fontScale > LargeFont) 1 else 2,
            overflow = TextOverflow.Ellipsis
        )
    }
    Button(
        onClick = { onPress(touch.drawingOfThisClick(), touch.ofThisClick()) },
        modifier = modifier.touchInstant(touch).semantics { contentDescription = description },
        enabled = enabled,
        shape = OpenSabShapes.Card,
        colors = colors,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
    ) {
        if (stacked && labelled) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(32.dp)) }
                words()
            }
        } else {
            icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(36.dp)) }
            if (labelled) {
                if (icon != null) Spacer(Modifier.width(12.dp))
                words()
            }
        }
    }
}

/** Every state without a page: what is happening, in one sentence, and the way on if there is one. */
@Composable
private fun Notice(
    @StringRes title: Int,
    @StringRes body: Int,
    @StringRes action: Int? = null,
    onAction: () -> Unit = {}
) {
    Column {
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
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
        }
        if (action != null) {
            Button(
                onClick = onAction,
                shape = OpenSabShapes.Card,
                modifier = Modifier.fillMaxWidth().heightIn(min = 92.dp)
            ) {
                Text(stringResource(action), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private val HeaderHeight = 64.dp
private val HeaderGap = 8.dp
private val PaneGap = 16.dp

/** Between two buttons that do opposite things. */
private val OpposedGap = 16.dp

/** On its side and lower than this, header and pad do not fit one over the other. */
private val ShortHeight = 276.dp

/** What the page keeps when the pad would take everything. */
private val LeastContent = 96.dp

/** From this font scale on, what has a fixed height drops what it can do without. */
private const val LargeFont = 1.3f

/** Under this width, at the normal font size, a button has its words below the icon. */
private val StackedWidth = 150.dp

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

@Preview(name = "Portrait", widthDp = 412, heightDp = 892)
@Preview(name = "Landscape", widthDp = 892, heightDp = 412)
@Preview(name = "Short", widthDp = 640, heightDp = 260)
@Preview(name = "Large font", widthDp = 412, heightDp = 892, fontScale = 2f)
@Composable
private fun RidingModeScreenPreview(
    @PreviewParameter(RidingModePreviewProvider::class) state: RidingModeUiState
) {
    RidingModeScreen(state = state, onIntent = {})
}
