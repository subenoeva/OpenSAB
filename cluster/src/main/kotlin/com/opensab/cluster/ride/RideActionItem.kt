package com.opensab.cluster.ride

import com.opensab.cluster.text.ClusterToken
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.projection.IconId

/** The rows of the menu of a ride being recorded. */
internal enum class RideActionItem(val title: ClusterToken, val iconId: IconId, val speech: SpeechToken) {
    MARK_SPOT(ClusterToken.RIDE_MARK_SPOT, IconId.FAVORITE_PLACE, SpeechToken.RIDE_MENU_MARK),
    END_AND_SAVE(ClusterToken.RIDE_END_SAVE, IconId.DA_FLAG_END, SpeechToken.RIDE_MENU_END)
}
