package com.opensab.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.opensab.app.ui.common.LocalSosShown

/**
 * **Sole owner of the three tab stacks and the active tab.** Screens move by events, which end here as
 * a [TabAction] through [TabNavigation.reduce].
 *
 * [tabs] is what was kept with the root of the bike tab put right by the link, so there is no frame in
 * which the two disagree.
 */
@Stable
class AppNavigator internal constructor(
    private val kept: MutableState<TabsState>,
    private val connected: State<Boolean>,
    private val sosShown: State<Boolean>,
    private val exit: () -> Unit,
) {
    val tabs: TabsState get() = SessionNavigationPolicy.settle(kept.value, connected.value)

    /** While true nothing comes up by itself. */
    val isBusy: Boolean get() = sosShown.value || isMenuInFront

    val isMenuInFront: Boolean get() = SessionNavigationPolicy.isMenuInFront(tabs)

    /** What a notification asked for and can be shown now. */
    val due: OutsideRequest? get() = SessionNavigationPolicy.due(tabs, sosShown.value)

    /** Whether the app may bring up a notice of its own. */
    val hasRoomForNotice: Boolean get() = SessionNavigationPolicy.hasRoomForNotice(tabs, sosShown.value)

    fun dispatch(action: TabAction) {
        val next = TabNavigation.reduce(tabs, action)
        if (next == null) exit() else kept.value = next
    }

    fun openSetup() {
        kept.value = SessionNavigationPolicy.openSetup(tabs)
    }

    /** Makes what a link closed stay closed, or it would be back as soon as the link is lost. */
    internal fun keepSettled() {
        kept.value = tabs
    }

    fun openLastRide(rideId: String) {
        kept.value = SessionNavigationPolicy.openLastRide(tabs, rideId)
    }

    /** Keeps [request] until it is [due]. Only the last one counts. */
    fun request(request: OutsideRequest) {
        kept.value = tabs.copy(waiting = request)
    }

    /** Meets what is [due], once, and says what it was. If it was a route, it is open by then. */
    fun meetDue(): OutsideRequest? {
        val request = due ?: return null
        kept.value = when (request) {
            is OutsideRequest.Ride -> SessionNavigationPolicy.openRide(tabs, request.rideId)
            OutsideRequest.Maintenance -> SessionNavigationPolicy.openMaintenance(tabs)
            OutsideRequest.Update -> tabs.copy(waiting = null)
        }
        return request
    }
}

/**
 * [start] is where the bike tab begins, decided once and never re-evaluated. [restoresSetup] is whether
 * the setup assistant may come back with what was kept, and only counts as it is restored.
 */
@Composable
fun rememberAppNavigator(start: AppRoute, connected: State<Boolean>, restoresSetup: Boolean = true, exit: () -> Unit): AppNavigator {
    val kept = rememberSaveable(stateSaver = tabsStateSaver(restoresSetup)) { mutableStateOf(TabNavigation.initial(start)) }
    val sosShown = rememberUpdatedState(LocalSosShown.current)
    val latestExit = rememberUpdatedState(exit)
    val navigator = remember(kept, connected) { AppNavigator(kept, connected, sosShown) { latestExit.value() } }
    if (connected.value && navigator.tabs != kept.value) SideEffect { navigator.keepSettled() }
    return navigator
}

/** Runs [action] once each time the app is opened, and never with the setup assistant in the way. */
@Composable
fun OnceOutOfSetup(navigator: AppNavigator, action: () -> Unit) {
    var isDone by rememberSaveable { mutableStateOf(false) }
    val isDue = !isDone && !SessionNavigationPolicy.isSetupOpen(navigator.tabs)
    LaunchedEffect(isDue) {
        if (!isDue) return@LaunchedEffect
        isDone = true
        action()
    }
}

/**
 * The one way in for what the notifications ask the activity for. There is room for one: the last
 * thing the rider touched is where they want to go, whatever they touched before.
 */
@Stable
class OutsideInbox {
    var asked: OutsideRequest? by mutableStateOf(null)
        private set

    fun ask(request: OutsideRequest) {
        asked = request
    }

    internal fun take(): OutsideRequest? = asked.also { asked = null }
}

/**
 * Moves what is in [inbox] to [navigator], so that a rotation keeps it, and shows it once nothing is in
 * the way. The update sheet is not a route: [showUpdate] opens it, and [hideUpdate]
 * closes it when a screen is asked for later, which would open under it.
 *
 * [notice] is what the app says without being asked. It is drawn when nobody asked for anything else
 * and what they asked for is no longer in front.
 */
@Composable
fun OutsideRequests(navigator: AppNavigator, inbox: OutsideInbox, showUpdate: () -> Unit, hideUpdate: () -> Unit = {}, notice: @Composable () -> Unit) {
    if (inbox.asked != null) SideEffect { inbox.take()?.let(navigator::request) }
    LaunchedEffect(navigator.due) {
        when (navigator.meetDue()) {
            OutsideRequest.Update -> showUpdate()
            is OutsideRequest.Ride, OutsideRequest.Maintenance -> hideUpdate()
            null -> Unit
        }
    }
    if (inbox.asked == null && navigator.hasRoomForNotice) notice()
}

internal fun tabsStateSaver(restoresSetup: Boolean) = Saver<TabsState, String>(
    save = { TabNavigation.encode(it) },
    restore = { text -> TabNavigation.decode(text)?.let { if (restoresSetup) it else SessionNavigationPolicy.putSetupAside(it) } },
)
