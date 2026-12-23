package com.opensab.sab.session

import com.opensab.sab.protocol.projection.DisplayEncoder
import com.opensab.sab.protocol.projection.DisplaySymbol
import com.opensab.sab.protocol.projection.DisplayText
import com.opensab.sab.protocol.projection.IconId

/** Fixed simulation fixtures. Never infer a maneuver from a street name or an arbitrary title. */
enum class DemoNotice(
    val text: String, val priority: Int, val seconds: Int, private val symbol: IconId
) {
    REST("Pause am See in 2 km", 1, 8, IconId.DA_FLAG_B),
    RAIN("Regen in 18 km · ab 14:35 Uhr", 2, 6, IconId.WEATHER_RAIN),
    TURN("In 350 m rechts abbiegen", 3, 5, IconId.DA_TURN_RIGHT);

    // MeasuredCluster 0536/10.01: accepted does not mean visible. Outside this
    // slot's measured range, keep the text and omit both the icon and the tint.
    val icon: Int get() = popupIcon(symbol.id)

    internal fun encode(id: Int, background: Int): ByteArray =
        DisplayEncoder.popup(id, background, icon.takeIf { it != 0 }?.let { DisplaySymbol(it, 0) },
            DisplayText(text, 0), null, null)
}

internal fun popupIcon(id: Int) = if (id in 18..85) id else 0
