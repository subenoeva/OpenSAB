package com.opensab.app.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay

/**
 * The tabs of [navigator] and the screen on top of the active one, which [provider] draws.
 *
 * The bar is gone from the very frame riding mode is in front, because that is read from the route.
 * [immersive] is for the screens that ask for it once they are up.
 */
@Composable
fun TabsDisplay(
    navigator: AppNavigator,
    badges: TabBadges,
    provider: (AppRoute) -> NavEntry<AppRoute>,
    modifier: Modifier = Modifier,
    immersive: Boolean = false,
) {
    val tabs = navigator.tabs
    BackHandler(enabled = TabNavigation.backAtTabRoot(tabs)) { navigator.dispatch(TabAction.Pop) }

    // One set of decorated entries per tab, all kept composed: an entry's ViewModel and saved state
    // live while it is on its tab's stack, not while its tab is on screen. A single stack handed to
    // the display would clear the other tabs' ViewModels on every switch. Without the ViewModelStore decorator
    // every entry would resolve its ViewModel against the Activity, so a popped screen would keep
    // observing the session and replay its buffered events the next time it was shown.
    val entries = TopLevelTab.entries.associateWith { tab ->
        key(tab) {
            rememberDecoratedNavEntries(
                backStack = tabs.stack(tab),
                entryDecorators = listOf(
                    rememberSaveableStateHolderNavEntryDecorator(),
                    rememberViewModelStoreNavEntryDecorator(),
                ),
                entryProvider = provider,
            )
        }
    }

    TabScaffold(
        tabs = tabs,
        badges = badges,
        landscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp },
        onSelect = { navigator.dispatch(TabAction.Select(it)) },
        modifier = modifier,
        immersive = immersive || navigator.isRiding,
    ) { contentModifier ->
        NavDisplay(
            entries = entries.getValue(tabs.active),
            modifier = contentModifier,
            onBack = { navigator.dispatch(TabAction.Pop) },
            transitionSpec = {
                (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 14 } + fadeIn(tween(200))) togetherWith
                    (slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { -it / 24 } + fadeOut(tween(150)))
            },
            popTransitionSpec = {
                (slideInHorizontally(tween(200, easing = FastOutSlowInEasing)) { -it / 24 } + fadeIn(tween(180))) togetherWith
                    (slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { it / 14 } + fadeOut(tween(150)))
            },
            predictivePopTransitionSpec = {
                (slideInHorizontally(tween(200, easing = FastOutSlowInEasing)) { -it / 24 } + fadeIn(tween(180))) togetherWith
                    (slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { it / 14 } + fadeOut(tween(150)))
            },
        )
    }
}
