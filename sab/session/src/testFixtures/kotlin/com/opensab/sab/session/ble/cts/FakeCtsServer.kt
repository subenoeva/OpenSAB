package com.opensab.sab.session.ble.cts

import kotlinx.coroutines.delay
import kotlin.time.Duration

class FakeCtsServer : CtsServer {
    var isStarted: Boolean = false
    var notificationCount: Int = 0

    /** Starts and stops that did something: like the real one, it can be told twice. */
    var startCount: Int = 0
        private set
    var stopCount: Int = 0
        private set

    /** When false, the service never gets to be there. */
    var ready: Boolean = true

    override fun start(): Boolean {
        if (!isStarted) startCount++
        isStarted = true
        return true
    }

    override fun stop() {
        if (isStarted) stopCount++
        isStarted = false
    }

    override suspend fun awaitReady(timeout: Duration): Boolean {
        if (!ready) delay(timeout)
        return ready
    }

    override fun isRunning(): Boolean = isStarted

    override fun notifyTimeUpdated() {
        if (isStarted) {
            notificationCount++
        }
    }
}
