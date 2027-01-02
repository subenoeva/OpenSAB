package com.opensab.sab.session.projection

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.IconId

/**
 * What the band under the page is for. The cluster has one, so the lower the [rank], the more urgent.
 *
 * @param indicator what says the same on a cluster with no popups, or null when nothing there should.
 * @param coversPage whether the rider stops looking at the page. A strip with the next turn does not.
 * @param repaintsAfterPress whether it is worth painting again on a cluster that drops it with a key.
 */
enum class PopUpFunction(
    val rank: Int,
    val indicator: ActiveIndicator?,
    val coversPage: Boolean,
    val repaintsAfterPress: Boolean = true
) {
    CALL(1, ActiveIndicator.PHONE, true),
    VOICE_INPUT(10, ActiveIndicator.MESSAGE, true),
    NAVIGATION(100, ActiveIndicator.NAVIGATION, false),
    MESSAGE_PREVIEW(200, null, false, repaintsAfterPress = false),
    NOW_PLAYING(300, null, false, repaintsAfterPress = false),
    RIDE_SUMMARY(400, null, false);

    companion object {
        /** What fills the band when nothing more urgent does. The rider has to ask for each of them. */
        val IDLE_STRIPS: Set<PopUpFunction> = setOf(MESSAGE_PREVIEW, NOW_PLAYING, RIDE_SUMMARY)
    }
}

/** A popup as whoever shows it declares it. The arrows and the tints are not theirs to choose. */
data class PopUpContent(
    val text: String,
    val background: ColorId,
    val icon: IconId = IconId.IC_NONE,
    val left: PopUpButton? = null,
    val right: PopUpButton? = null
) {
    init {
        // The cluster accepts an icon with no text and draws nothing.
        require(text.isNotEmpty()) { "A popup says something" }
        require(right == null || left != null) { "The right button of a popup needs a left one" }
    }

    /** Without the text, which may be someone's message. */
    override fun toString(): String = "PopUpContent(textChars=${text.length}, background=$background, icon=$icon)"
}

data class PopUpButton(val content: IconId, val background: ColorId)
