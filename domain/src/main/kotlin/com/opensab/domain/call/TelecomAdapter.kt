package com.opensab.domain.call

import kotlinx.coroutines.flow.StateFlow

/**
 * What the rider can do to a call. Each command names the call that was shown to them, and does
 * nothing if that one is over: with two calls on, "the live one" may already be the other.
 */
interface TelecomAdapter {

    val currentCall: StateFlow<CallInfo?>

    /** Does nothing either if it has been answered since. */
    fun acceptCall(shown: CallInfo)

    /** Hangs up if it has been answered since: either way the rider wants it over. */
    fun rejectCall(shown: CallInfo)

    fun endCall(shown: CallInfo)
}
