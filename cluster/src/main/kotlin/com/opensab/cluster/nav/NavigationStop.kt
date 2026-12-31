package com.opensab.cluster.nav

import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What the navigation page needs to end the guidance.
 *
 * @param available whether there is guidance and a way to stop it. Without it the page does not offer it.
 * @param stop stops it, and returns false when that could not be done.
 */
class NavigationStop(val available: StateFlow<Boolean>, private val stop: () -> Boolean) {

    private val isUnannounced = AtomicBoolean(false)

    fun press(): Boolean = stop().also { isUnannounced.set(it) }

    /**
     * Whether there is a stop still to be sounded, and it only says so once. The main menu asks when it comes
     * up: the page that was pressed is gone before anything of its own could be heard.
     */
    fun takeAnnouncement(): Boolean = isUnannounced.getAndSet(false)
}
