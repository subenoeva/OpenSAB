package com.opensab.domain.call

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * The calls of the phone itself, as the system tells them and acts on them, without any notification.
 *
 * No order says which call it is about. Answering takes the one that rings. Ending takes **the one that is
 * up before the one that rings**, so it is only for when there is no other. Neither touches a call that an
 * app makes over the internet: Telecom leaves those alone.
 */
interface PhoneCalls {

    /** Whether the calls [packageName] shows are the phone's own, and OpenSAB is allowed to act on them. */
    fun mayActOnCallsOf(packageName: String): Boolean

    /** Whether OpenSAB is allowed to answer and to end the calls of the phone. */
    val mayAct: Boolean

    /** Whether the phone took the order, which is not yet a call answered. */
    fun answerRingingCall(): Boolean

    /** Whether the phone took the order. False too when what it would end is a call of an app. */
    fun endCall(): Boolean

    /** What the lines are doing, now and at every change, none skipped. `null` while it cannot be known. */
    val lines: Flow<PhoneLines?>

    /** Asks the system there and then. May block. */
    fun linesNow(): PhoneLines?
}

/** For a phone that says nothing of its calls: only their notifications tell. */
object NoPhoneCalls : PhoneCalls {
    override fun mayActOnCallsOf(packageName: String): Boolean = false
    override val mayAct: Boolean = false
    override fun answerRingingCall(): Boolean = false
    override fun endCall(): Boolean = false
    override val lines: Flow<PhoneLines?> = flowOf(null)
    override fun linesNow(): PhoneLines? = null
}

/** [RINGING] also with another call up on the same line, and [UP] from the moment a call is dialled. */
enum class LineState { IDLE, RINGING, UP }

/**
 * @property sims each SIM by the number the system knows it by. They know nothing of the calls apps make over
 *   the internet.
 * @property device everything Telecom handles, which includes some of those. It rings later than the SIM:
 *   before that there is nothing to answer, and the caller may yet turn out to be blocked.
 */
data class PhoneLines(val device: LineState, val sims: Map<Int, LineState>) {

    val isRinging: Boolean get() = device == LineState.RINGING && LineState.RINGING in sims.values

    /** The SIMs with a call. One of them may have two. */
    val busy: Set<Int> get() = sims.filterValues { it != LineState.IDLE }.keys

    /** The SIMs that ring, or those with a call up. */
    fun simsIn(status: CallStatus): Set<Int> {
        val state = if (status == CallStatus.RINGING) LineState.RINGING else LineState.UP
        return sims.filterValues { it == state }.keys
    }

    /** What the phone is doing, given what it was doing [before] if a SIM rings and Telecom does not yet. */
    fun statusAfter(before: CallStatus): CallStatus = when {
        isRinging -> CallStatus.RINGING
        LineState.UP in sims.values -> CallStatus.ACTIVE
        LineState.RINGING in sims.values -> before
        else -> CallStatus.IDLE
    }
}
