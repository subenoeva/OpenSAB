package com.opensab.cluster.nav

import kotlinx.coroutines.flow.StateFlow

/**
 * What the "Stop navigation" entry of the carousel needs.
 *
 * @param available whether there is guidance and a way to stop it. Without it there is no entry.
 * @param press stops it, and returns false when that could not be done.
 */
class NavigationStop(val available: StateFlow<Boolean>, val press: () -> Boolean)
