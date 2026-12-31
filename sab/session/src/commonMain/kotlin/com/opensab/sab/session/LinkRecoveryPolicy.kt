package com.opensab.sab.session

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What [SabSessionController] does when the link of a connected session drops: it closes that session
 * and opens another, for as long as [window] allows. [ReconnectPolicy] is about something else, a first
 * connection that fails.
 */
data class LinkRecoveryPolicy(
    /** From the loss, how long an attempt may start or go on waiting for the link. */
    val window: Duration,
    /** From the loss, how long what the rider would notice is held back. */
    val sideEffectGrace: Duration,
    /** Between an attempt that failed and the next one. */
    val spacing: Duration,
    /** A recovered session that drops sooner than this goes on spending the same [window]. */
    val stableAfter: Duration
) {
    val enabled: Boolean get() = window > Duration.ZERO

    companion object {
        /** A lost link ends the session. iOS has its own recovery and must not have two. */
        val NONE = LinkRecoveryPolicy(Duration.ZERO, Duration.ZERO, Duration.ZERO, Duration.ZERO)

        val ANDROID = LinkRecoveryPolicy(
            window = 60.seconds,
            sideEffectGrace = 10.seconds,
            spacing = 1.seconds,
            stableAfter = 10.seconds
        )
    }
}
