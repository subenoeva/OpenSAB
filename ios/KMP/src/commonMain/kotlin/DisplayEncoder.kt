package com.opensab.sab.protocol.projection

import com.opensab.sab.protocol.assignment.ColorId

internal expect fun normalizeText(value: String): String

// Nullable fields represent absent slots. Validate only inside the throwing Swift entry points.
class DisplayText(val text: String, val color: Int)
class DisplaySymbol {
    val icon: Int
    val tint: Int?

    constructor(icon: Int, tint: Int) {
        this.icon = icon
        this.tint = tint
    }

    // Only the main popup icon may omit its tint byte.
    constructor(icon: Int) {
        this.icon = icon
        this.tint = null
    }
}
class DisplayAction(val arrow: DisplaySymbol, val content: DisplaySymbol?, val background: Int)

private fun Int.colorId() = requireNotNull(ColorId.entries.find { it.id == this }) {
    "Unknown palette slot: $this"
}

private fun DisplaySymbol?.iconId(): IconId {
    if (this == null) return IconId.IC_NONE
    // Duplicate enum values carry the same byte. The frame slot determines its meaning.
    return requireNotNull(IconId.fromId(icon)?.takeUnless { it == IconId.IC_NONE }) {
        "Unknown symbol: $icon (use null for an absent slot)"
    }
}

private fun DisplaySymbol?.tintId() = this?.let { requireNotNull(it.tint) { "Missing symbol tint" }.colorId() }
private fun DisplayText?.value() = this?.text?.takeIf { it.isNotEmpty() }?.let(::normalizeText)
private fun DisplayText?.colorId() = this?.takeIf { it.text.isNotEmpty() }?.color?.colorId()
private fun DisplayAction?.contentId() = this?.let { it.content.iconId() }
private fun DisplayAction?.contentTint() = this?.let { it.content.tintId() ?: ColorId.PURE_WHITE }

private fun checkedId(id: Int) = id.also { require(it in 1..255) { "Request ID must be 1..255" } }

// Move a lone second line and its colour together, as in Android's VehicleFramePolicy.
private class Lines(first: DisplayText?, second: DisplayText?) {
    private val promote = first?.text.isNullOrEmpty()
    val top = if (promote) second else first
    val bottom = if (promote) null else second
}

/** Stateless packet builder. The caller owns request IDs, BTU grants and the write queue. */
object DisplayEncoder {
    @Throws(IllegalArgumentException::class)
    fun request(id: Int) = ProjectionFrame.RequestSabMode(checkedId(id)).encode()

    @Throws(IllegalArgumentException::class)
    fun indicators(id: Int, mask: Int) = ProjectionFrame.ActiveIndicators(checkedId(id), mask).encode()

    @Throws(IllegalArgumentException::class)
    fun dismiss(id: Int) = ProjectionFrame.DismissModal(checkedId(id)).encode()

    @Throws(IllegalArgumentException::class)
    fun popup(
        id: Int, background: Int, symbol: DisplaySymbol?, text: DisplayText?,
        left: DisplayAction?, right: DisplayAction?
    ): ByteArray = ProjectionFrame.PopUp(
        checkedId(id), background.colorId(), symbol.iconId(), symbol?.tint?.colorId(), text.value(), text.colorId(),
        left?.arrow.iconId(), left?.arrow.tintId(), left.contentId(), left.contentTint(), left?.background?.colorId(),
        right?.arrow.iconId(), right?.arrow.tintId(), right.contentId(), right.contentTint(), right?.background?.colorId()
    ).encode()

    @Throws(IllegalArgumentException::class)
    fun menu(
        id: Int, headerBackground: Int, header: DisplayText?, bodyBackground: Int,
        up: DisplaySymbol?, down: DisplaySymbol?, left: DisplaySymbol?, right: DisplaySymbol?,
        content: DisplaySymbol?, first: DisplayText?, second: DisplayText?
    ): ByteArray {
        val lines = Lines(first, second)
        return ProjectionFrame.MenuScreen(
            checkedId(id), headerBackground.colorId(), header.value(), header.colorId(), bodyBackground.colorId(),
            up.iconId(), up.tintId(), down.iconId(), down.tintId(), left.iconId(), left.tintId(),
            right.iconId(), right.tintId(), content.iconId(), content.tintId(),
            lines.top.value(), lines.top.colorId(), lines.bottom.value(), lines.bottom.colorId()
        ).encode()
    }

    @Throws(IllegalArgumentException::class)
    fun live(
        id: Int, headerBackground: Int, header: DisplayText?, bodyBackground: Int,
        left: DisplayAction?, right: DisplayAction?, contentBackground: Int, content: DisplaySymbol?,
        first: DisplayText?, second: DisplayText?
    ): ByteArray {
        val lines = Lines(first, second)
        return ProjectionFrame.LiveScreen(
            checkedId(id), headerBackground.colorId(), header.value(), header.colorId(), bodyBackground.colorId(),
            left?.arrow.iconId(), left?.arrow.tintId(), left.contentId(), left.contentTint(), left?.background?.colorId(),
            right?.arrow.iconId(), right?.arrow.tintId(), right.contentId(), right.contentTint(), right?.background?.colorId(),
            contentBackground.colorId(), content.iconId(), content.tintId(),
            lines.top.value(), lines.top.colorId(), lines.bottom.value(), lines.bottom.colorId()
        ).encode()
    }
}
