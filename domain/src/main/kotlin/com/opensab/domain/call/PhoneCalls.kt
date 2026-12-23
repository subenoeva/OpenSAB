package com.opensab.domain.call

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * The calls of the phone itself, acted on without a notification. No order says which call it is about:
 * answering takes whatever rings, and ending takes the call that is up before the one that rings. So both
 * are only for when no other call can be, as far as the notifications read right before tell. A call that
 * takes the place of another after that would be the one acted on.
 */
interface PhoneCalls {

    /** Whether the calls [packageName] shows are the phone's own, and OpenSAB is allowed to act on them. */
    fun mayActOnCallsOf(packageName: String): Boolean

    /** Whether the phone took the order, which is not yet a call answered. */
    fun answerRingingCall(): Boolean

    /** Turns down the call that rings or hangs up the one that is up. Whether the phone took the order. */
    fun endCall(): Boolean = false

    /** What the phone's audio is doing, now and each time it changes. */
    val audio: Flow<CallAudio> get() = emptyFlow()
}

object NoPhoneCalls : PhoneCalls {
    override fun mayActOnCallsOf(packageName: String): Boolean = false
    override fun answerRingingCall(): Boolean = false
}

/**
 * What the phone is using its audio for. It needs no permission, and it is the phone's word and not that
 * of the app that shows the call. A phone that rings in silence stays in [NORMAL], unless a headset is on.
 */
enum class CallAudio { UNKNOWN, NORMAL, RINGTONE, IN_CALL, COMMUNICATION, OTHER }
