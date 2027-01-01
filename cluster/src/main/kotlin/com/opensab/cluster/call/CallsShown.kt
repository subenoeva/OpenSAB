package com.opensab.cluster.call

import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.sab.session.input.ScreenHold

/**
 * Which call was on a screen, and since when, on the clock of
 * [com.opensab.sab.protocol.input.HandlebarEvent.ButtonPressed.pressedAt].
 *
 * It remembers the last few, for a press that is dealt with after the screen has changed. One that is
 * older than all of them is about nothing.
 */
internal class CallsShown {

    /** [renderToken] names the first drawing of [call]; the ones that followed until the next entry are of it too. */
    private class Entry(
        val call: CallInfo?,
        val since: Long,
        val renderToken: Long,
        val mount: Any,
        val hold: ScreenHold,
        /** Since when that call has been up with nothing in between, or null if it is not. See [CallsShown.upSince]. */
        val upSince: Long?
    ) {
        fun isIn(mount: Any, hold: ScreenHold) = this.mount === mount && this.hold == hold
    }

    private val entries = ArrayDeque<Entry>()

    /** Whether an entry has been dropped to make room, so that there is a before nobody remembers. */
    private var hasForgotten = false

    /** The call on the screen as this is asked, or null if it shows something else. */
    val current: CallInfo? get() = entries.lastOrNull()?.call

    /** [call] is null when what the screen shows is not a call. [mount] and [hold] are the ones it was drawn in. */
    fun show(call: CallInfo?, since: Long, renderToken: Long, mount: Any, hold: ScreenHold) {
        val last = entries.lastOrNull()
        val isUp = call?.status == CallStatus.ACTIVE
        if (last != null && last.call == call && (!isUp || last.isIn(mount, hold))) return
        val goesOn = last?.upSince?.takeIf { last.call?.id == call?.id && last.isIn(mount, hold) }
        entries.addLast(Entry(call, since, renderToken, mount, hold, upSince = if (isUp) goesOn ?: since else null))
        if (entries.size > REMEMBERED) {
            entries.removeFirst()
            hasForgotten = true
        }
    }

    /** Whether what the screen showed at [moment] is not known any more, for [at] says null then too. */
    fun isForgotten(moment: Long): Boolean = hasForgotten && entries.first().since > moment

    fun at(moment: Long): CallInfo? = entries.lastOrNull { it.since <= moment }?.call

    /** Since when [call] has been up on this screen as of [moment], in this [mount] and [hold], or null. */
    fun upSince(call: CallInfo, moment: Long, mount: Any, hold: ScreenHold): Long? =
        entries.lastOrNull { it.since <= moment }?.takeIf { it.call?.id == call.id && it.isIn(mount, hold) }?.upSince

    /** Whether the last thing shown was drawn in this [mount] and [hold]. */
    fun isCurrentIn(mount: Any, hold: ScreenHold): Boolean = entries.lastOrNull()?.isIn(mount, hold) == true

    fun drawnAs(renderToken: Long): CallInfo? = entries.lastOrNull { it.renderToken <= renderToken }?.call

    fun clear() {
        entries.clear()
        hasForgotten = false
    }

    private companion object {
        const val REMEMBERED = 8
    }
}
