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
class NavigationNotificationBus {

    private val _instructions = MutableSharedFlow<NavInstruction?>(
        replay = 1,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val instructions: SharedFlow<NavInstruction?> = _instructions.asSharedFlow()

    fun post(instruction: NavInstruction?) {
        _instructions.tryEmit(instruction)
    }
}
