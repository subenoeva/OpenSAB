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

    /** How many times it was turned off, to be read before working on a notification and given back to [post]. */
    @Volatile
    var timesOff = 0
        private set

    /** @return false when it was refused: it is off, or was at some moment since [timesOff] was read. */
    fun post(instruction: NavInstruction?, since: Int = timesOff): Boolean = synchronized(lock) {
        val admitted = instruction == null || accepting && since == timesOff
        if (admitted) _instructions.tryEmit(instruction)
        admitted
    }

    /** The rider's "Intercept GPS Notifications". Off, what is kept is forgotten and nothing gets in. */
    fun setAccepting(accept: Boolean) = synchronized(lock) {
        if (accept && !accepting) forgottenUntilMillis = wallClock()
        if (!accept) {
            timesOff++
            _instructions.tryEmit(null)
        }
        accepting = accept
        Unit
    }
}
