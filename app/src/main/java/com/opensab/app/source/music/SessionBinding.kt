package com.opensab.app.source.music

import com.opensab.domain.music.BoundSession
import com.opensab.domain.music.MediaSessionSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Which session is bound and what it says. Choosing, binding, reading and publishing are one step at a time:
 * the rider's favourite changes on one thread and the system speaks on another, and a thread that is late
 * must not leave the player of before in place of the one of now.
 */
internal class SessionBinding<T : Any>(
    private val isSame: (T?, T?) -> Boolean,
    private val onChange: (old: T?, new: T?) -> Unit,
    private val read: (T) -> MediaSessionSnapshot,
    private val onFailure: (Throwable) -> Unit
) {
    private val lock = Any()

    /** Under [lock]. It is never started again, so no number is of two sessions. */
    private var number = 0L

    private val _activeSession = MutableStateFlow<MediaSessionSnapshot?>(null)
    val activeSession: StateFlow<MediaSessionSnapshot?> = _activeSession.asStateFlow()

    private val _boundSession = MutableStateFlow<BoundSession?>(null)
    val boundSession: StateFlow<BoundSession?> = _boundSession.asStateFlow()

    /** For the transport controls, which do not wait for a binding. Written under [lock]. */
    @Volatile
    var current: T? = null
        private set

    /**
     * [choose] runs inside as well: a list read earlier must not bind later. If anything here fails, nothing
     * stays bound, and that is settled before anyone else gets in: a failure never undoes a later binding.
     */
    fun bind(choose: () -> T?) = orNothing { settle(choose()) }

    /** Says again what the bound session says, which has changed. */
    fun publish() = orNothing { say() }

    private fun orNothing(step: () -> Unit): Unit = synchronized(lock) {
        runCatching(step).onFailure { cause ->
            onFailure(cause)
            runCatching { settle(null) }.onFailure {
                onFailure(it)
                say()
            }
        }
    }

    /** Under [lock]. */
    private fun settle(next: T?) {
        val old = current
        if (!isSame(old, next)) {
            number++
            current = next
            onChange(old, next)
        }
        say()
    }

    /** Under [lock]. */
    private fun say() {
        val snapshot = current?.let(read)
        _activeSession.value = snapshot
        _boundSession.value = snapshot?.let { BoundSession(number, it) }
    }
}
