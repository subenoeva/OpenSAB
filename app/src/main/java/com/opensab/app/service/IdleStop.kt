package com.opensab.app.service

import com.opensab.cluster.safety.CrashEmergency
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/**
 * Stops the service once no session needs it **and** no crash does. The foreground service is what
 * keeps the process, the accelerometer and the location alive after the motorcycle is gone, so an
 * [emergency] postpones the stop until it is over and calls [onHeld] meanwhile. The last samples of the
 * session may still be on their way, and one of them may be the emergency, so they are awaited first.
 *
 * [idle] is not repeated when the emergency ends, so the pending stop is remembered here. A newer
 * idle replaces it, and a START accepted during the wait voids it: [SessionForeground] is asked after
 * the wait, on the same thread that records the starts.
 */
internal suspend fun stopWhenIdle(
    idle: Flow<Int>,
    emergency: CrashEmergency,
    foreground: SessionForeground,
    onHeld: () -> Unit,
    stop: (startId: Int) -> Unit,
) = idle.collectLatest { startId ->
    emergency.awaitLateSamples()
    if (emergency.isOngoing()) {
        if (foreground.canStop(startId)) onHeld()
        emergency.awaitOver()
    }
    foreground.stopId(startId)?.let(stop)
}
