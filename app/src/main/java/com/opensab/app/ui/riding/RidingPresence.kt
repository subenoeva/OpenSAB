package com.opensab.app.ui.riding

import android.app.Activity
import android.app.KeyguardManager
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.opensab.app.ui.navigation.AppNavigator
import com.opensab.app.ui.navigation.OutsideInbox
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Tells [coordinator] what [navigator] has in front, and opens riding mode there when it is time. */
@Composable
fun RidingPresence(coordinator: RidingCoordinator, navigator: AppNavigator, inbox: OutsideInbox) {
    val activity = LocalActivity.current
    val host = remember(navigator, inbox, activity) {
        RidingCoordinator.Host {
            if (inbox.asked == null && activity?.isClear() == true) navigator.openRidingByItself()
        }
    }
    LifecycleResumeEffect(coordinator, host) {
        coordinator.onFront(host)
        onPauseOrDispose { coordinator.onBehind(host) }
    }
    val riding = navigator.isRiding
    LifecycleStartEffect(coordinator, host, riding) {
        coordinator.show(host, riding)
        onStopOrDispose { coordinator.hide(host) }
    }
}

/** Not over the lock screen, and with no dialog, sheet or system panel over it: any of them takes the focus. */
private fun Activity.isClear(): Boolean =
    hasWindowFocus() && getSystemService(KeyguardManager::class.java)?.isKeyguardLocked != true

/**
 * The only writer of the flag that keeps the window of this activity on. It never wakes the phone, and
 * it does not outlive the activity being visible.
 */
internal fun ComponentActivity.keepScreenOnWhile(wanted: Flow<Boolean>) {
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                wanted.collect { on ->
                    if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            } finally {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
}
