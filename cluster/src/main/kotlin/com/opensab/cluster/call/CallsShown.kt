package com.opensab.cluster.call

import com.opensab.domain.call.CallInfo

/**
 * Which call was on a screen, and since when, on the clock of
 * [com.opensab.sab.protocol.input.HandlebarEvent.ButtonPressed.pressedAt].
 *
 * It remembers the last few, for a press that is dealt with after the screen has changed. One that is
 * older than all of them is about nothing.
 */
internal class CallsShown {

    /** [renderToken] names the first drawing of [call]; the ones that followed until the next entry are of it too. */
    private class Entry(val call: CallInfo?, val since: Long, val renderToken: Long)

    private val entries = ArrayDeque<Entry>()

    /** The call on the screen as this is asked, or null if it shows something else. */
    val current: CallInfo? get() = entries.lastOrNull()?.call

    /** [call] is null when what the screen shows is not a call. */
    fun show(call: CallInfo?, since: Long, renderToken: Long) {
        if (entries.isNotEmpty() && current == call) return
        entries.addLast(Entry(call, since, renderToken))
        if (entries.size > REMEMBERED) entries.removeFirst()
    }

    fun at(moment: Long): CallInfo? = entries.lastOrNull { it.since <= moment }?.call

    fun drawnAs(renderToken: Long): CallInfo? = entries.lastOrNull { it.renderToken <= renderToken }?.call

    fun clear() = entries.clear()

    private companion object {
        const val REMEMBERED = 8
    }
}
