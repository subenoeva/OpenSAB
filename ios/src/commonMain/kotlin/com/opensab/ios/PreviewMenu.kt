package com.opensab.ios

import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold

/** Default layout with rides enabled and the opt-in garage absent. See PreviewMenuParityTest. */
enum class PreviewEntry { WEATHER, NAVIGATION, CALL, MESSAGE, MUSIC, VOLUME, RIDE }

/** Only local navigation. Volume operations, mode changes and external actions have no button here. */
enum class PreviewButton { PREVIOUS, NEXT, SELECT, BACK, MENU }

/**
 * A drawing is an opaque input token. Keep the instance rendered under the finger and
 * pass it to SessionPreview.pressMenu. A visually identical redraw has a new identity.
 */
class PreviewMenuPage internal constructor(val entry: PreviewEntry, val detail: Boolean) {
    val canMoveUp: Boolean get() = !detail && entry != PreviewEntry.entries.first()
    val canMoveDown: Boolean get() = !detail && entry != PreviewEntry.entries.last()

    // Mirrors RootMenuPageProvider with neither an unread message nor a composer.
    val canOpen: Boolean get() = !detail && entry != PreviewEntry.MESSAGE
}

/** Session-confined preview of root navigation. Detail cards contain no feature implementation. */
internal class PreviewMenu {
    private var hold = ScreenHold()
    private var cursor = PreviewMenuPage(PreviewEntry.entries.first(), detail = false)
    val page: PreviewMenuPage? get() = cursor.takeIf { hold.grant == ScreenGrant.CONFIRMED }

    fun update(next: ScreenHold) {
        if (next == hold) return
        hold = next
        // A conflated HU -> SAB still increments losses. Keep focus but retire all earlier touches.
        if (next.grant == ScreenGrant.CONFIRMED) cursor = PreviewMenuPage(cursor.entry, cursor.detail)
    }

    /** True means a fresh local drawing is available, including an edge redraw. */
    fun press(drawing: PreviewMenuPage, button: PreviewButton): Boolean {
        if (drawing !== page) return false
        val selected = drawing.entry
        cursor = when (button) {
            PreviewButton.PREVIOUS, PreviewButton.NEXT -> {
                if (drawing.detail) return false
                val delta = if (button == PreviewButton.PREVIOUS) -1 else 1
                val entries = PreviewEntry.entries
                val index = (selected.ordinal + delta).coerceIn(entries.indices)
                PreviewMenuPage(entries[index], detail = false)
            }
            PreviewButton.SELECT -> {
                if (!drawing.canOpen) return false
                PreviewMenuPage(selected, detail = true)
            }
            PreviewButton.BACK -> {
                if (!drawing.detail) return false
                PreviewMenuPage(selected, detail = false)
            }
            PreviewButton.MENU -> PreviewMenuPage(selected, detail = false)
        }
        return true
    }
}
