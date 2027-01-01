package com.opensab.cluster.strip

import com.opensab.domain.settings.MessagePreviewMode

/**
 * @property version grows with each change of [value] that is observed: off and on again is another choice,
 *   unless both are written before anyone looks. Then nothing has changed.
 */
data class StripChoice<out T>(val value: T, val version: Long = 0)

/** What the rider wants at the bottom of the cluster when nothing more urgent is there. */
data class IdleStripChoices(
    /** Already `messagePreviewInUse()`: with a page of its own there is no preview. */
    val message: StripChoice<MessagePreviewMode> = StripChoice(MessagePreviewMode.OFF),
    val nowPlaying: StripChoice<Boolean> = StripChoice(false),
    val rideSummary: StripChoice<Boolean> = StripChoice(false)
) {
    /** What the rider chooses next, with another version only for what is different. */
    fun next(message: MessagePreviewMode, nowPlaying: Boolean, rideSummary: Boolean): IdleStripChoices =
        IdleStripChoices(
            message = this.message.next(message),
            nowPlaying = this.nowPlaying.next(nowPlaying),
            rideSummary = this.rideSummary.next(rideSummary)
        )

    private fun <T> StripChoice<T>.next(value: T): StripChoice<T> =
        if (value == this.value) this else StripChoice(value, version + 1)
}
