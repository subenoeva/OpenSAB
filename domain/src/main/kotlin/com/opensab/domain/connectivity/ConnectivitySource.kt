package com.opensab.domain.connectivity

import kotlinx.coroutines.flow.StateFlow

interface ConnectivitySource {
    /** Whether the phone has a network that reaches the internet. True while nobody can tell. */
    val isOnline: StateFlow<Boolean>
}
