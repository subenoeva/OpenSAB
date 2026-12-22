package com.opensab.domain.call

import kotlinx.coroutines.flow.StateFlow

/**
 * What the rider can do to a call. Each command names the call as it was shown to them, and does
 * nothing if that call is over or has changed since: with two calls on, "the live one" may already be
 * the other.
 */
interface TelecomAdapter {

    val currentCall: StateFlow<CallInfo?>

    fun acceptCall(shown: CallInfo)
    fun rejectCall(shown: CallInfo)
    fun endCall(shown: CallInfo)

    /** Whether [call] is still on, in front or under another one. */
    fun isOn(call: CallInfo): Boolean
}
