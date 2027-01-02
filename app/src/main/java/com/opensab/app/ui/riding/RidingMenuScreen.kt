package com.opensab.app.ui.riding

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalDensity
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
import com.opensab.app.R
import com.opensab.app.theme.Graphite30
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.DpadDirection
import com.opensab.app.ui.common.DpadGesture
import com.opensab.app.ui.common.HandlebarDpad
import com.opensab.app.ui.common.LightSystemBarIcons
import com.opensab.app.ui.common.LocalSosShown
import com.opensab.app.ui.common.OpenSabShapes
import com.opensab.app.ui.common.TouchInstant
import com.opensab.app.ui.common.touchInstant
import com.opensab.app.ui.dashboard.mirror.answersCall
import com.opensab.app.ui.dashboard.mirror.drawingFor
import com.opensab.app.ui.dashboard.mirror.toComposeColor
import com.opensab.app.ui.dashboard.mirror.ui
import com.opensab.app.ui.garage.GarageFeedbackText
import com.opensab.app.ui.garage.GarageHoldButton
import com.opensab.app.ui.garage.RidingGarage
import com.opensab.app.ui.motion.RidingPageMotion
import com.opensab.app.ui.motion.SlidingText
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId

/**
 * OpenSAB's own menu at arm's length, for a phone on the handlebar. It is always dark, whatever the
 * theme of the app.
 *
 * @param title what the bar says after the way back to the menu, where there is room for words.
 * @param options the end of the bar.
 * @param line one line over the page, or in the bar when the screen is on its side. Dropped where the page has
 * something more urgent or no room.
 * @param panel what takes the place of the page while the rider has it open.
 */
@Composable
fun RidingMenuScreen(
    state: RidingMenuUiState,
    onIntent: (RidingMenuUiIntent) -> Unit,
    onRequestHandover: () -> Unit,
    modifier: Modifier = Modifier,
    title: @Composable () -> Unit = {},
    options: @Composable () -> Unit = {},
    line: (@Composable () -> Unit)? = null,
    panel: (@Composable (severalFingers: () -> Boolean) -> Unit)? = null
) {
    // Settled here, on what is drawn as the gesture is made: whatever comes up later is not what the
    // rider wanted to leave.
    val sosShown = LocalSosShown.current
    val back = state.stage.back(alertUp = sosShown)
    BackHandler(enabled = back != RidingBack.Leave) {
        if (back is RidingBack.Press) onIntent(RidingMenuUiIntent.Press(back.functionId, back.renderToken, System.nanoTime()))
    }

    OpenSABTheme(darkTheme = true) {
        LightSystemBarIcons()
        val fingers = remember { mutableIntStateOf(0) }
        Surface(modifier = modifier.fillMaxSize().countingFingers(fingers), color = MaterialTheme.colorScheme.background) {
            BoxWithConstraints(Modifier.safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                val live = (state.stage as? RidingStage.Live)?.mirror
                val severalFingers = { fingers.intValue > 1 }
                val beside = maxWidth > maxHeight
                val header = @Composable { menu: BarMenu?, narrow: Boolean, line: (@Composable () -> Unit)? ->
                    Header(menu, narrow, title, options, line)
                    Spacer(Modifier.height(HeaderGap))
                }
                if (panel != null) {
                    Column {
                        header(null, false, null)
                        panel(severalFingers)
                    }
                } else if (live != null && live.page.alertRun == null) {
                    LivePage(live, state.garage, maxWidth, maxHeight, severalFingers, header, line, onIntent)
                } else {
                    Column {
                        header(null, false, line.takeIf { beside && live == null })
                        if (live == null && !beside) line?.let { Box(Modifier.padding(bottom = HeaderGap)) { it() } }
                        when (val stage = state.stage) {
                            RidingStage.Disconnected ->
                                Notice(R.string.riding_disconnected_title, R.string.riding_disconnected_body)

                            RidingStage.Connecting ->
                                Notice(R.string.riding_connecting_title, R.string.riding_connecting_body)

                            is RidingStage.DashKeepsScreen -> Notice(
                                title = R.string.riding_dash_screen_title,
                                body = when {
                                    stage.refused -> R.string.mirror_state_refused_body
                                    stage.unanswered -> R.string.mirror_state_unanswered_body
                                    stage.overdue -> R.string.mirror_state_grant_overdue_body
                                    else -> R.string.riding_dash_screen_body
                                },
                                action = R.string.mirror_state_request_handover,
                                onAction = onRequestHandover,
                                handlebar = R.string.riding_dash_from_handlebar
                            )

                            RidingStage.WaitingForDash ->
                                Notice(R.string.mirror_state_handover_pending, R.string.riding_waiting_body, handlebar = R.string.riding_dash_from_handlebar)

                            // The page of a crash alert, which SosEmergencyOverlay covers while it lasts.
                            is RidingStage.Live -> Unit
                        }
                    }
                }
            }
        }
    }
}

/**
 * How many fingers have come down on the glass, wherever they are, since there was none. A held button
 * gives up at the second, and looks now and then: a finger that has already gone still has to count.
 */
internal fun Modifier.countingFingers(fingers: MutableIntState): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val pressed = awaitPointerEvent(PointerEventPass.Initial).changes.count { it.pressed }
            fingers.intValue = if (pressed == 0) 0 else maxOf(pressed, fingers.intValue)
        }
    }
}

/** The way back to the menu. A finger that came down for one [target] must not press it for another. */
private class BarMenu(val target: Any, val onPress: (pressedAt: Long) -> Unit)

/**
 * [menu] is there when there is a menu to go to. [narrow] when its button leaves no room for words. The bar does not grow with the font.
 */
@Composable
private fun Header(
    menu: BarMenu?,
    narrow: Boolean,
    title: @Composable () -> Unit,
    options: @Composable () -> Unit,
    line: (@Composable () -> Unit)?
) {
    Row(
        modifier = Modifier.height(HeaderHeight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(PadGap)
    ) {
        if (menu != null) key(menu.target) {
            val ui = MirrorActionToken.OPEN_ROOT_MENU.ui()
            PadButton(
                label = stringResource(ui.labelRes),
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                modifier = Modifier.widthIn(min = 132.dp).fillMaxHeight(),
                colors = ButtonDefaults.buttonColors(containerColor = Graphite30, contentColor = Color.White),
                onPress = { _, pressedAt -> menu.onPress(pressedAt) }
            )
        }
        Box(Modifier.weight(1f)) {
            if (menu == null || !(narrow || LocalDensity.current.fontScale > LargeFont)) title()
        }
        if (line != null) Box(Modifier.widthIn(max = LineWidth)) { line() }
        options()
    }
}

/**
 * Header, page and pad. On its side the page and the pad share the width, and when there is little
 * height the header moves over the page so that the pad keeps all of it.
 */
@Composable
private fun LivePage(
    mirror: MirrorState.Projecting,
    garage: RidingGarage,
    width: Dp,
    height: Dp,
    severalFingers: () -> Boolean,
    header: @Composable (menu: BarMenu?, narrow: Boolean, line: (@Composable () -> Unit)?) -> Unit,
    line: (@Composable () -> Unit)?,
    onIntent: (RidingMenuUiIntent) -> Unit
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
    val calm = line?.takeUnless { short || mirror.popUp != null || mirror.page.content.isLiveCall }
    val leastContent = LeastContent +
        (if (RidingStage.Live(mirror).garagePurpose == null) 0.dp else PadGap + DoorHeight) +
        (if (calm == null || wide) 0.dp else LineHeight)
    val padHeight = if (short) height else if (wide) belowHeader else belowHeader - PadGap - leastContent
    val layout = ridingPadLayoutOf(pad, padWidth, padHeight, LocalDensity.current.fontScale)

    val top = @Composable {
        val menu = mirror.menuAction()?.takeUnless { mirror.page.content.isLiveCall }
        header(
            menu?.let { BarMenu(mirror.targetOf(it)) { at -> onIntent(RidingMenuUiIntent.Press(it.functionId, mirror.renderToken, at)) } },
            short,
            calm.takeIf { wide }
        )
    }
    val content = @Composable { modifier: Modifier ->
        Column(modifier) {
            if (!wide && calm != null) Box(Modifier.padding(bottom = HeaderGap)) { calm() }
            LiveContent(mirror, garage, short, severalFingers, turned, onTurn = { turned = it }, onIntent, Modifier.weight(1f).fillMaxWidth())
        }
    }
    val controls = @Composable {
        Pad(layout, padWidth, mirror, severalFingers) { functionId, renderToken, pressedAt ->
            onIntent(RidingMenuUiIntent.Press(functionId, renderToken, pressedAt))
        }
    }

    when {
        short -> Row(horizontalArrangement = Arrangement.spacedBy(PaneGap)) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                top()
                content(Modifier.weight(1f))
            }
            if (!layout.isEmpty) Box(Modifier.width(padWidth).fillMaxHeight(), Alignment.Center) { controls() }
        }

        wide -> Column {
            top()
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(PaneGap)) {
                content(Modifier.weight(1f).fillMaxHeight())
                if (!layout.isEmpty) Box(Modifier.width(padWidth).fillMaxHeight(), Alignment.Center) { controls() }
            }
        }

        else -> Column {
            top()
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
    garage: RidingGarage,
    short: Boolean,
    severalFingers: () -> Boolean,
    turned: IntRange?,
    onTurn: (IntRange?) -> Unit,
    onIntent: (RidingMenuUiIntent) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier) {
        DeliveryNotice(mirror.delivery)
        val popUp = mirror.popUp
        if (popUp != null) {
            PopUpText(popUp, Modifier.weight(1f))
        } else {
            RidingPageMotion(mirror) { drawn ->
                Box(Modifier.fillMaxSize()) {
                    RidingPage(
                        page = drawn.page,
                        turned = turned,
                        onTurn = onTurn,
                        canTapEntry = { index -> drawn.tapOn(index) != null },
                        onTapEntry = { index, at ->
                            when (val tap = drawn.tapOn(index)) {
                                is RidingTap.Select -> onIntent(RidingMenuUiIntent.Select(tap.index, drawn.renderToken, at))
                                is RidingTap.Press -> onIntent(RidingMenuUiIntent.Press(tap.functionId, drawn.renderToken, at))
                                null -> Unit
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                    mirror.stripInSight(drawn.mount, short)?.let {
                        RidingStrip(it, Modifier.align(Alignment.BottomCenter).fillMaxWidth())
                    }
                }
            }
            RidingStage.Live(mirror).garagePurpose?.let { door ->
                val offer = garage.offer?.takeIf { it.reference === door.reference }
                garage.feedback?.let { GarageFeedbackText(it, MaterialTheme.typography.titleLarge) }
                if (offer != null) {
                    GarageHoldButton(
                        offer = offer,
                        onConfirm = { onIntent(RidingMenuUiIntent.ConfirmGarage(it)) },
                        height = if (short) CompactDoorHeight else DoorHeight,
                        severalFingers = severalFingers
                    )
                } else if (garage.feedback == null) {
                    Text(stringResource(R.string.riding_garage_handlebar), style = MaterialTheme.typography.titleLarge)
                }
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

/**
 * Only when the dash may be showing something else: a rider does not need to hear that all is well. A dash
 * that takes no pages is not a failure, and does not look like one.
 */
@Composable
private fun DeliveryNotice(delivery: MirrorDelivery) {
    val text = when (delivery) {
        MirrorDelivery.InFlight, MirrorDelivery.Confirmed -> return
        MirrorDelivery.HandoverUnconfirmed -> R.string.riding_dash_unconfirmed
        is MirrorDelivery.Rejected, MirrorDelivery.TimedOut -> R.string.riding_dash_behind
        MirrorDelivery.IndicatorsOnly -> R.string.riding_dash_indicators_only
    }
    val colors = MaterialTheme.colorScheme
    val informs = delivery == MirrorDelivery.IndicatorsOnly
    Surface(
        shape = OpenSabShapes.Control,
        color = if (informs) colors.secondaryContainer else colors.tertiaryContainer,
        contentColor = if (informs) colors.onSecondaryContainer else colors.onTertiaryContainer,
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
            stacked = stacked,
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
        val style = if (stacked) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge
        if (stacked || LocalDensity.current.fontScale > LargeFont) {
            SlidingText(label, style = style, fontWeight = FontWeight.Bold)
        } else {
            Text(label, style = style, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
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

/**
 * Every state without a page: what is happening, in one sentence, and the way on if there is one.
 * [handlebar] is the way there is on the motorcycle itself, next to the button and after it.
 */
@Composable
private fun Notice(
    @StringRes title: Int,
    @StringRes body: Int,
    @StringRes action: Int? = null,
    onAction: () -> Unit = {},
    @StringRes handlebar: Int? = null
) = BoxWithConstraints {
    val wide = maxWidth > maxHeight
    // Low and in large letters there is no room for both, and the button is the one that stays put.
    val scrolls = wide && LocalDensity.current.fontScale > LargeFont
    val beside = wide && !scrolls && action != null
    val hint = @Composable { modifier: Modifier -> if (handlebar != null) HandlebarHint(handlebar, small = beside, modifier) }
    val button = @Composable { modifier: Modifier ->
        if (action != null) {
            Button(onClick = onAction, shape = OpenSabShapes.Card, modifier = modifier.heightIn(min = 92.dp)) {
                Text(stringResource(action), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
        }
    }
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
            if (scrolls) hint(Modifier.fillMaxWidth())
        }
        if (beside) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PaneGap)) {
                button(Modifier.weight(1f))
                hint(Modifier.weight(1f))
            }
        } else {
            button(Modifier.fillMaxWidth())
            if (!scrolls) hint(Modifier.fillMaxWidth().padding(vertical = 12.dp))
        }
    }
}

/** The words next to a picture of what they ask for. */
@Composable
private fun HandlebarHint(@StringRes text: Int, small: Boolean, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        HandlebarDpad(DpadDirection.RIGHT, DpadGesture.HOLD, Modifier.size(84.dp))
        Text(
            text = stringResource(text),
            // It must not push the button out of its place, and in large letters it has already grown.
            style = if (small || LocalDensity.current.fontScale > LargeFont) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f)
        )
    }
}

private val HeaderHeight = 64.dp
private val HeaderGap = 8.dp
private val PaneGap = 16.dp

/** What the line over the page takes from it. */
private val LineHeight = 56.dp

/** And from the bar, when it goes there. */
private val LineWidth = 280.dp

/** Between two buttons that do opposite things. */
private val OpposedGap = 16.dp

/** On its side and lower than this, header and pad do not fit one over the other. */
private val ShortHeight = 276.dp

/** What the page keeps when the pad would take everything. */
private val LeastContent = 96.dp

/** The button that opens a door, and what it comes down to where the page has little height. */
private val DoorHeight = 96.dp
private val CompactDoorHeight = 64.dp

/** From this font scale on, what has a fixed height drops what it can do without. */
private const val LargeFont = 1.3f

/** Under this width, at the normal font size, a button has its words below the icon. */
private val StackedWidth = 176.dp

@Preview(name = "Portrait", widthDp = 412, heightDp = 892)
@Preview(name = "Landscape", widthDp = 892, heightDp = 412)
@Preview(name = "Short", widthDp = 640, heightDp = 260)
@Preview(name = "Large font", widthDp = 412, heightDp = 892, fontScale = 2f)
@Composable
private fun RidingMenuScreenPreview(
    @PreviewParameter(RidingMenuPreviewProvider::class) state: RidingMenuUiState
) {
    RidingMenuScreen(state = state, onIntent = {}, onRequestHandover = {})
}
