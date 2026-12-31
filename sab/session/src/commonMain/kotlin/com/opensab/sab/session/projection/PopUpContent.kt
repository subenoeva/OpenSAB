package com.opensab.sab.session.projection

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.IconId

/**
 * What the band under the page is for. The cluster has one, so the lower the [rank], the more urgent.
 *
 * @param indicator what says the same on a cluster with no popups.
 * @param coversPage whether the rider stops looking at the page. A strip with the next turn does not.
 */
enum class PopUpFunction(val rank: Int, val indicator: ActiveIndicator, val coversPage: Boolean) {
    CALL(1, ActiveIndicator.PHONE, true),
    VOICE_INPUT(10, ActiveIndicator.MESSAGE, true),
    NAVIGATION(100, ActiveIndicator.NAVIGATION, false)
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
}

data class PopUpButton(val content: IconId, val background: ColorId)
