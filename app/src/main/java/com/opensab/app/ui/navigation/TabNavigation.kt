package com.opensab.app.ui.navigation

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The three top-level destinations, in the order the bar paints them. */
enum class TopLevelTab(val root: AppRoute) {
    MOTO(AppRoute.Scan),
    RIDES(AppRoute.Rides),
    SETTINGS(AppRoute.Settings),
}

/** One back stack per tab and the active tab. Never empty: every stack keeps its root. */
@Serializable
data class TabsState(
    val active: TopLevelTab,
    val stacks: Map<TopLevelTab, List<AppRoute>>,
    /** The last place a notification asked for, until it can be shown. */
    val waiting: OutsideRequest? = null,
) {
    fun stack(tab: TopLevelTab): List<AppRoute> = stacks[tab] ?: listOf(tab.root)

    val current: List<AppRoute> get() = stack(active)

    /** Hidden only while the first-run permissions intro is on screen. */
    val barVisible: Boolean get() = current.lastOrNull() != AppRoute.Permissions(isIntro = true)
}

/** Somewhere the rider asked to go from outside the app. */
@Serializable
sealed interface OutsideRequest {
    @Serializable
    data class Ride(val rideId: String) : OutsideRequest

    @Serializable
    data object Maintenance : OutsideRequest

    @Serializable
    data object Update : OutsideRequest
}

sealed interface TabAction {
    /** A tap on a tab: switches to it, or back to its root if it is already active. */
    data class Select(val tab: TopLevelTab) : TabAction

    /** Onto the active tab's stack, unless it is already on top. */
    data class Push(val route: AppRoute) : TabAction

    /** System back. */
    data object Pop : TabAction

    /**
     * [route] asks to leave, by its arrow or because it is done. Nothing happens unless it is still
     * on top: the second of two quick taps must not close the screen behind it, nor the app.
     */
    data class Close(val route: AppRoute) : TabAction

    /** [route] becomes the root of [tab], under whatever is open there and without switching to it. */
    data class ReplaceRoot(val tab: TopLevelTab, val route: AppRoute) : TabAction
}

/**
 * What back and the tabs do, as a pure function. **Owned by [AppNavigator]**, the only holder
 * of a [TabsState]; screens move by events, never by touching a stack.
 */
object TabNavigation {

    private val json = Json

    fun initial(start: AppRoute): TabsState = TabsState(
        active = TopLevelTab.MOTO,
        stacks = TopLevelTab.entries.associateWith { listOf(if (it == TopLevelTab.MOTO) start else it.root) },
    )

    /** The next state, or null when back leaves the app. */
    fun reduce(state: TabsState, action: TabAction): TabsState? = when (action) {
        is TabAction.Select ->
            if (action.tab == state.active) {
                state.withStack(action.tab, state.stack(action.tab).take(1))
            } else {
                state.copy(active = action.tab)
            }
        is TabAction.Push ->
            if (state.current.lastOrNull() == action.route) state else state.withStack(state.active, state.current + action.route)
        is TabAction.Close -> if (state.current.last() == action.route) reduce(state, TabAction.Pop) else state
        TabAction.Pop -> when {
            state.current.size > 1 -> state.withStack(state.active, state.current.dropLast(1))
            state.active != TopLevelTab.MOTO -> state.copy(active = TopLevelTab.MOTO)
            else -> null
        }
        is TabAction.ReplaceRoot -> state.withRoot(action.tab, action.route)
    }

    /**
     * True when back must be handled by the app rather than the display: the display only handles it
     * with an entry under the top one, and the root of rides or settings goes back to the bike.
     */
    fun backAtTabRoot(state: TabsState): Boolean = state.current.size == 1 && reduce(state, TabAction.Pop) != null

    fun encode(state: TabsState): String = json.encodeToString(TabsState.serializer(), state)

    /** Null for a state this version cannot read, or one it could not show. */
    fun decode(text: String): TabsState? = try {
        json.decodeFromString(TabsState.serializer(), text).takeIf { state -> state.stacks.values.none { it.isEmpty() } }
    } catch (_: SerializationException) {
        null
    }

    private fun TabsState.withStack(tab: TopLevelTab, stack: List<AppRoute>) = copy(stacks = stacks + (tab to stack))
}

internal fun TabsState.withRoot(tab: TopLevelTab, root: AppRoute): TabsState =
    copy(stacks = stacks + (tab to listOf(root) + stack(tab).drop(1)))
