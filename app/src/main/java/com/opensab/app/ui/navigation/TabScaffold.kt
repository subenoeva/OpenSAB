package com.opensab.app.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.signalGreen

/**
 * The frame around the active tab: a [NavigationBar] at the bottom in portrait and a
 * [NavigationRail] on the left in landscape, so the riding screen keeps its height. Hidden while
 * [TabsState.barVisible] is false.
 */
@Composable
fun TabScaffold(
    tabs: TabsState,
    badges: TabBadges,
    landscape: Boolean,
    onSelect: (TopLevelTab) -> Unit,
    modifier: Modifier = Modifier,
    immersive: Boolean = false,
    darkBar: Boolean = isSystemInDarkTheme(),
    content: @Composable (Modifier) -> Unit,
) {
    if (!tabs.barVisible) {
        content(modifier)
        return
    }
    // [immersive] only drops the bar: the content keeps its place in the tree, so the screen on top
    // (and the ViewModels of the back stack) survive the switch.
    if (landscape) {
        Row(modifier) {
            if (!immersive) {
                OpenSABTheme(darkTheme = darkBar) { NavigationRail(modifier = Modifier.fillMaxHeight()) {
                    Spacer(Modifier.height(8.dp))
                    for (tab in TopLevelTab.entries) {
                        NavigationRailItem(
                            selected = tab == tabs.active,
                            onClick = { onSelect(tab) },
                            icon = { TabIcon(tab, badges) },
                            label = { Text(stringResource(tab.label)) },
                        )
                    }
                } }
            }
            content(
                Modifier.weight(1f).fillMaxHeight()
                    .then(if (immersive) Modifier else Modifier.consumeWindowInsets(WindowInsets.systemBars.only(WindowInsetsSides.Start)))
            )
        }
    } else {
        Column(modifier) {
            // The bar draws under the navigation bar itself: the screen above it must not pad for it again.
            content(Modifier.weight(1f).fillMaxWidth().then(if (immersive) Modifier else Modifier.consumeWindowInsets(WindowInsets.navigationBars)))
            // Drop immediately in immersive mode so MapView and RideSheet enter at their final height on frame 0.
            if (!immersive) {
                OpenSABTheme(darkTheme = darkBar) { NavigationBar {
                    for (tab in TopLevelTab.entries) {
                        NavigationBarItem(
                            selected = tab == tabs.active,
                            onClick = { onSelect(tab) },
                            icon = { TabIcon(tab, badges) },
                            label = { Text(stringResource(tab.label)) },
                        )
                    }
                } }
            }
        }
    }
}

@Composable
private fun TabIcon(tab: TopLevelTab, badges: TabBadges) {
    val dot = when (tab) {
        TopLevelTab.MOTO -> MaterialTheme.colorScheme.signalGreen.takeIf { badges.linked }
        TopLevelTab.RIDES -> MaterialTheme.colorScheme.error.takeIf { badges.recording }
        TopLevelTab.SETTINGS -> MaterialTheme.colorScheme.primary.takeIf { badges.updateAvailable }
    }
    BadgedBox(badge = { if (dot != null) Badge(containerColor = dot) }) {
        Icon(imageVector = tab.icon, contentDescription = null)
    }
}

private val TopLevelTab.label: Int
    get() = when (this) {
        TopLevelTab.MOTO -> R.string.tab_bike
        TopLevelTab.RIDES -> R.string.tab_rides
        TopLevelTab.SETTINGS -> R.string.tab_settings
    }

private val TopLevelTab.icon: ImageVector
    get() = when (this) {
        TopLevelTab.MOTO -> Icons.Default.TwoWheeler
        TopLevelTab.RIDES -> Icons.Default.Route
        TopLevelTab.SETTINGS -> Icons.Default.Settings
    }

@Preview(name = "Tabs, portrait", widthDp = 360, heightDp = 640, showBackground = true)
@Composable
private fun TabScaffoldPortraitPreview() {
    OpenSABTheme {
        TabScaffold(TabNavigation.initial(AppRoute.Dashboard), TabBadges(linked = true, recording = true), landscape = false, onSelect = {}) {
            Text("Dashboard", modifier = it.padding(16.dp), style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Preview(name = "Tabs, landscape", widthDp = 800, heightDp = 360, showBackground = true)
@Composable
private fun TabScaffoldLandscapePreview() {
    OpenSABTheme {
        TabScaffold(TabNavigation.initial(AppRoute.Dashboard), TabBadges(linked = true, recording = false), landscape = true, onSelect = {}) {
            Text("Dashboard", modifier = it.padding(16.dp).fillMaxSize(), style = MaterialTheme.typography.titleLarge)
        }
    }
}
