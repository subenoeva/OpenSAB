package com.opensab.domain.call

/**
 * Answers through the phone itself instead of through a notification. It says nothing about which call
 * it answers: whatever is ringing. So it is only for when no other call can be, as far as the notifications
 * read right before tell. A call that takes the place of another after that would be the one answered.
 */
interface RingingCallAnswerer {

    /** Whether the calls [packageName] shows are the phone's own, and OpenSAB is allowed to answer them. */
    fun canAnswerCallsOf(packageName: String): Boolean

    /** Whether the phone took the order, which is not yet a call answered. */
    fun answerRingingCall(): Boolean
}

object NoRingingCallAnswerer : RingingCallAnswerer {
    override fun canAnswerCallsOf(packageName: String): Boolean = false
    override fun answerRingingCall(): Boolean = false
}
