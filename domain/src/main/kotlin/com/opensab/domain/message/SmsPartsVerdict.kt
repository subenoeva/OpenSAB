package com.opensab.domain.message

/**
 * Adds up the sent reports of a message split in [parts], which arrive one by one and may repeat.
 *
 * The platform's word on a part is final here: it has already done its own radio retries before
 * reporting an error. But a message with parts on both sides is neither sent nor failed, because the
 * recipient holds a piece of it.
 */
class SmsPartsVerdict(private val parts: Int) {

    private val reported = mutableMapOf<Int, Boolean>()

    /** The verdict once [part] is known, or null while the others can still change it. */
    @Synchronized
    fun onPart(part: Int, sent: Boolean): SmsSendResult? {
        reported[part] = sent || reported[part] == true
        val sentParts = reported.values.count { it }
        return when {
            sentParts == parts -> SmsSendResult.SENT
            reported.size < parts -> null
            sentParts == 0 -> SmsSendResult.FAILED
            else -> SmsSendResult.UNCERTAIN
        }
    }
}
