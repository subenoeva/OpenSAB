package com.opensab.sab.session

import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.DisplayEncoder
import com.opensab.sab.protocol.projection.DisplayText

/** Published to the phone only through the matching receipt. Never use as a log label. */
class StandPage internal constructor(
    val header: String, val text: String, val opened: Boolean, val musicOpen: Boolean
) {
    internal fun encode(id: Int, background: Int) = DisplayEncoder.live(
        id, background, DisplayText(header, 0), 1,
        null, null, 1, null, DisplayText(text, 0), null
    )
}

enum class StandItem(val label: String, internal val empty: String) {
    NAVIGATION("Navigation", "Keine aktive Route"),
    WEATHER("Wetter", "Kein Wetterwert"),
    MUSIC("Musik", "Kein Musiktitel")
}

/** Read-only stand test. Shares the A/B wire format, but no demo fixtures or actions. */
internal class StandCockpit(pages: List<StandItem> = StandItem.entries) {
    // Freeze the layout before authentication. Reordering cannot invalidate a pending receipt.
    private val order = pages.distinct().ifEmpty { StandItem.entries }
    private data class Cursor(val item: StandItem, val opened: Boolean)
    private var accepted = Cursor(order.first(), false)
    private var cursor = accepted
    private var values = emptyMap<StandItem, String?>()

    // Defense in depth for callers other than the Swift transliterator.
    private fun String?.checked() = this?.takeIf {
        it.length <= 30 && it.isNotBlank() && it.all { c -> c in ' '..'~' }
    }

    private val text get() = if (cursor.opened) values[cursor.item] ?: cursor.item.empty else cursor.item.label
    private val musicOpen get() =
        cursor.opened && cursor.item == StandItem.MUSIC && values[StandItem.MUSIC] != null

    fun update(navigation: String?, weather: String?, music: String?): Boolean {
        val old = text
        val hadMusic = musicOpen
        values = mapOf(
            StandItem.NAVIGATION to navigation.checked(),
            StandItem.WEATHER to weather.checked(),
            StandItem.MUSIC to music.checked()
        ).filterKeys { it in order }
        return text != old || musicOpen != hadMusic
    }

    fun snapshot() = StandPage(
        if (cursor.opened) cursor.item.label else "OpenSAB iOS", text, cursor.opened, musicOpen
    )

    fun press(button: FunctionId): Boolean {
        val next = when (button) {
            FunctionId.NEXT, FunctionId.PREVIOUS -> {
                val count = order.size
                val step = if (button == FunctionId.NEXT) 1 else count - 1
                cursor.copy(item = order[(order.indexOf(cursor.item) + step) % count])
            }
            FunctionId.SELECT -> cursor.copy(opened = true)
            FunctionId.BACK, FunctionId.MENU -> cursor.copy(opened = false)
            else -> return false
        }
        if (next == cursor) return false
        cursor = next
        return true
    }

    fun accept() { accepted = cursor }
    fun revoke() { cursor = accepted }
}
