package com.opensab.cluster.call

import com.opensab.domain.call.CallInfo

/**
 * Which call was on a screen, and since when, on the clock of
 * [com.opensab.sab.protocol.input.HandlebarEvent.ButtonPressed.pressedAt].
 *
 * It remembers the last two: a press is dealt with as it arrives, so it is hardly ever older than the
 * last change. One that is older than both is about nothing.
 */
internal class CallsShown {

    private class Entry(val call: CallInfo?, val since: Long)

    private var now: Entry? = null
    private var before: Entry? = null

    /** The call on the screen as this is asked, or null if it shows something else. */
    val current: CallInfo? get() = now?.call

    /** [call] is null when what the screen shows is not a call. */
    fun show(call: CallInfo?, since: Long) {
        if (now != null && now?.call == call) return
        before = now
        now = Entry(call, since)
    }

    fun at(moment: Long): CallInfo? = (now?.takeIf { it.since <= moment } ?: before?.takeIf { it.since <= moment })?.call

    fun clear() {
        now = null
        before = null
    }
}
