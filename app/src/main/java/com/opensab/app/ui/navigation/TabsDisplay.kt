package com.opensab.app.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.scene.Scene
import androidx.navigation3.ui.NavDisplay
import com.opensab.app.ui.motion.Immediately
import com.opensab.app.ui.motion.MotionPlace
import com.opensab.app.ui.motion.MotionPolicy
import com.opensab.app.ui.motion.ScreenMotion
import com.opensab.app.ui.motion.isMotionReduced
import com.opensab.app.ui.motion.rememberSettledTouchDecorator
import com.opensab.app.ui.motion.transform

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

    val isImmediate = remember { mutableStateOf(false) }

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
                    rememberSettledTouchDecorator(isImmediate),
                ),
                entryProvider = provider,
            )
        }
    }

    val reduced = isMotionReduced()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val tabShift = with(LocalDensity.current) { 18.dp.roundToPx() }
    val ridingKey = provider(AppRoute.RidingMode).contentKey
    val dashboardKey = provider(AppRoute.Dashboard).contentKey
    val scanKey = provider(AppRoute.Scan).contentKey

    fun placeOf(scene: Scene<AppRoute>): MotionPlace {
        val key = scene.entries.lastOrNull()?.contentKey
        return MotionPlace(
            tab = entries.filterValues { stack -> stack.any { it.contentKey == key } }.keys.singleOrNull(),
            screen = when (key) {
                ridingKey -> MotionPlace.Screen.RIDING
                dashboardKey -> MotionPlace.Screen.DASHBOARD
                scanKey -> MotionPlace.Screen.SCAN
                else -> MotionPlace.Screen.OTHER
            },
        )
    }

    fun AnimatedContentTransitionScope<Scene<AppRoute>>.motion(within: ContentTransform): ContentTransform {
        val motion = MotionPolicy.screens(placeOf(initialState), placeOf(targetState), rtl, reduced)
        // The display asks for this before it draws either screen.
        isImmediate.value = motion == ScreenMotion.None
        return motion.transform(tabShift, within)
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
                motion(
                    (slideInHorizontally(tween(220, easing = FastOutSlowInEasing)) { it / 14 } + fadeIn(tween(200))) togetherWith
                        (slideOutHorizontally(tween(180, easing = FastOutSlowInEasing)) { -it / 24 } + fadeOut(tween(150)))
                )
            },
            popTransitionSpec = { motion(pop()) },
            predictivePopTransitionSpec = {
                isImmediate.value = reduced
                if (reduced) Immediately else pop()
            },
        )
    }
}

private fun pop(): ContentTransform =
    (slideInHorizontally(tween(200, easing = FastOutSlowInEasing)) { -it / 24 } + fadeIn(tween(180))) togetherWith
        (slideOutHorizontally(tween(200, easing = FastOutSlowInEasing)) { it / 14 } + fadeOut(tween(150)))
