package com.opensab.app.ui.safety

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.opensab.app.source.safety.CrashAlertScreens
import com.opensab.cluster.safety.AlertSnapshot

/**
 * Tells [screens] whether this window has [alert] in front of the rider. It goes next to the screen that
 * draws it and with the same value, so both are in the same frame.
 *
 * Resumed is not enough: the notification shade or the power menu cover a resumed activity, and take
 * its focus. Without it the alert counts as not drawn.
 */
@Composable
internal fun TellAlertIsInFront(screens: CrashAlertScreens, alert: AlertSnapshot) {
    val window = remember(screens) { Any() }
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val seen = alert.runId.takeIf { LocalWindowInfo.current.isWindowFocused }
    val latest by rememberUpdatedState(seen)
    LifecycleResumeEffect(window) {
        screens.show(window, latest)
        onPauseOrDispose {
            if (activity?.isChangingConfigurations == true) screens.turn(window) else screens.leave(window)
        }
    }
    DisposableEffect(window, seen) {
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) screens.show(window, seen)
        onDispose {}
    }
}
