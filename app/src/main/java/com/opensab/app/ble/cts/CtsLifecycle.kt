package com.opensab.app.ble.cts

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration

/**
 * One GATT server at a time. What a server says late is about itself, never about the one that
 * replaced it. Any thread; [close] is called without the lock held, once per server.
 */
internal class CtsLifecycle<S : Any>(private val close: (S) -> Unit) {

    private val lock = Any()
    private var current: Run? = null

    val server: S? get() = synchronized(lock) { current?.server }

    /** One start. Its callback object holds it, so every callback knows whose it is. */
    inner class Run internal constructor() {
        internal val answer = CompletableDeferred<Boolean>()
        internal var server: S? = null

        val isCurrent: Boolean get() = synchronized(lock) { current === this }

        /** Closes [opened] at once if this start ended before it had a server. */
        fun opened(opened: S) {
            val kept = synchronized(lock) { (current === this).also { if (it) server = opened } }
            if (!kept) close(opened)
        }

        /** `onServiceAdded`, or a failure to get there. False closes the server of this start. */
        fun settle(ready: Boolean) {
            if (ready) answer.complete(true) else endIfCurrent()
        }

        /** Checks and ends in one step. For whatever belongs to this start and may speak late. */
        fun endIfCurrent() = end { it === this }
    }

    /** Null while one is alive. */
    fun begin(): Run? = synchronized(lock) { if (current == null) Run().also { current = it } else null }

    fun end() = end { true }

    /** The answer of the current start; false without one, or if there is none in [timeout]. */
    suspend fun await(timeout: Duration): Boolean {
        val run = synchronized(lock) { current } ?: return false
        return withTimeoutOrNull(timeout) { run.answer.await() } ?: false
    }

    private fun end(which: (Run) -> Boolean) {
        val ended = synchronized(lock) { current?.takeIf(which)?.also { current = null } } ?: return
        ended.answer.complete(false)
        ended.server?.let(close)
    }
}
