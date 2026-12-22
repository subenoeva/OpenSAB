package com.opensab.domain.nav

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * The pipe from `OpenSabNotificationListenerService` (`:app`) to [NavigationManager]. Built only by
 * `NotificationModule.provideNavigationNotificationBus`. A late collector is
 * handed the last thing posted: guidance that began before the motorcycle connected is still going
 * on. A `null`, which every removal posts, replaces it. The newest is never the one dropped.
 */
class NavigationNotificationBus(private val wallClock: () -> Long = System::currentTimeMillis) {

    private val _instructions = MutableSharedFlow<NavInstruction?>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val instructions: SharedFlow<NavInstruction?> = _instructions.asSharedFlow()

    /** Guards [accepting] together with the emission, so a late instruction cannot follow the clearing. */
    private val lock = Any()
    private var accepting = true

    /**
     * When [accepting] was last turned on again. A notification posted up to then was forgotten, or
     * never let in, and one still in the shade is not news: only a later one may be restored.
     */
    @Volatile
    var forgottenUntilMillis = Long.MIN_VALUE
        private set

    fun post(instruction: NavInstruction?) = synchronized(lock) {
        if (instruction == null || accepting) _instructions.tryEmit(instruction)
        Unit
    }

    /** The rider's "Intercept GPS Notifications". Off, what is kept is forgotten and nothing gets in. */
    fun setAccepting(accept: Boolean) = synchronized(lock) {
        if (accept && !accepting) forgottenUntilMillis = wallClock()
        accepting = accept
        if (!accept) _instructions.tryEmit(null)
        Unit
    }
}
