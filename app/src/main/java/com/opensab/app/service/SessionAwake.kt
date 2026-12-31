package com.opensab.app.service

import com.opensab.cluster.safety.RenewedWakeLock
import com.opensab.sab.session.SabSessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.minutes

/**
 * Keeps the processor awake from an accepted `START` until nothing needs the link: a foreground
 * service does not, and with the screen off the keepalive and the recovery window would stop counting.
 *
 * Only a session that says it is alive renews: a `START` nobody reports on runs out by itself.
 * Main thread only, like the service that owns it.
 */
internal class SessionAwake(private val lock: RenewedWakeLock, private val scope: CoroutineScope) {

    /** The last `START` not yet answered by an idle: while it pairs, the state says nothing. */
    private var pendingStart: Int? = null
    private var renewal: Job? = null

    fun onStart(startId: Int) {
        pendingStart = startId
        lock.renew()
    }

    fun onState(state: SabSessionState) {
        if (state is SabSessionState.Connecting || state is SabSessionState.Connected) {
            if (renewal == null) renewal = scope.launch {
                while (true) {
                    lock.renew()
                    delay(RENEWAL)
                }
            }
        } else {
            renewal?.cancel()
            renewal = null
            releaseIfUnused()
        }
    }

    fun onIdle(startId: Int) {
        if (pendingStart.let { it != null && it <= startId }) pendingStart = null
        releaseIfUnused()
    }

    fun onDestroy() {
        pendingStart = null
        renewal?.cancel()
        renewal = null
        lock.release()
    }

    private fun releaseIfUnused() {
        if (pendingStart == null && renewal == null) lock.release()
    }

    companion object {
        val SLICE = 10.minutes
        val RENEWAL = 5.minutes
    }
}
