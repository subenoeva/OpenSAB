package com.opensab.app.source.safety

import com.opensab.cluster.safety.AlertRunId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The windows of the app that show a crash alert, as they themselves tell it: the ones in front of the
 * rider right now, each with the alert that can be seen in it, or null while none can.
 *
 * A process that is alive, or an activity behind another one, says nothing here. When in doubt a window
 * is missing, and then the alert has its notification, which is the way to fail that does no harm.
 */
class CrashAlertScreens(private val scope: CoroutineScope) {

    private val _inFront = MutableStateFlow<Map<Any, AlertRunId?>>(emptyMap())
    val inFront: StateFlow<Map<Any, AlertRunId?>> = _inFront.asStateFlow()

    /** [window] is in front, and [seen] is the alert to be seen in it. */
    fun show(window: Any, seen: AlertRunId?) = _inFront.update { windows ->
        // A new window has no focus yet, and the alert of the one before it still stands.
        (if (seen != null) windows - turning(windows) else windows) + (window to seen)
    }

    /** [window] is no longer in front. */
    fun leave(window: Any) = _inFront.update { it - turning(it) - window }

    /**
     * [window] leaves because the phone turned, and another one takes over in a moment. If none does,
     * it is gone.
     */
    fun turn(window: Any) {
        val turning = Turning()
        _inFront.update { if (window in it) it - window + (turning to it[window]) else it }
        scope.launch {
            delay(TURN_MILLIS)
            _inFront.update { it - turning }
        }
    }

    private fun turning(windows: Map<Any, AlertRunId?>) = windows.keys.filterIsInstance<Turning>().toSet()

    /** Stands for a window that is turning. Nothing can be seen or pressed there. */
    class Turning internal constructor()

    companion object {
        const val TURN_MILLIS = 2_000L
    }
}
