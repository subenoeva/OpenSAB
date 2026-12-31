package com.opensab.sab.session.projection

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.withoutBidiControls
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlin.jvm.JvmName

/**
 * Adapts a frame to what the connected cluster can render, immediately before it is encoded.
 *
 * This is the single degradation point for frame content in the whole engine: page providers and
 * adapters build the richest frame they can and stay ignorant of the hardware, which is what lets
 * [com.opensab.cluster.BaseStateManager] stay one singleton that outlives any given motorcycle.
 */
class VehicleFramePolicy(
    private val sanitizer: TextSanitizer
) {

    fun adapt(frame: ProjectionFrame, caps: VehicleCapabilities): ProjectionFrame = when (frame) {
        is ProjectionFrame.LiveScreen -> {
            val header = frame.headerText.sanitized(caps)
            val lines = contentLines(
                frame.contentTextLine1.sanitized(caps), frame.contentTextColorIdLine1,
                frame.contentTextLine2.sanitized(caps), frame.contentTextColorIdLine2
            )
            frame.copy(
                headerBgColorId = caps.background(frame.headerBgColorId),
                headerText = header,
                headerTextColorId = caps.pair(frame.headerTextColorId, header),
                bodyBgColorId = caps.background(frame.bodyBgColorId),
                leftActionIconTintColorId = caps.foreground(frame.leftActionIconTintColorId),
                leftActionContentIconTintColorId =
                    caps.foreground(frame.leftActionContentIconTintColorId),
                leftActionBgColorId = caps.background(frame.leftActionBgColorId),
                rightActionIconTintColorId = caps.foreground(frame.rightActionIconTintColorId),
                rightActionContentIconTintColorId =
                    caps.foreground(frame.rightActionContentIconTintColorId),
                rightActionBgColorId = caps.background(frame.rightActionBgColorId),
                contentBgColorId = caps.background(frame.contentBgColorId),
                contentIconTintColorId = caps.foreground(frame.contentIconTintColorId),
                contentTextLine1 = lines.first,
                contentTextColorIdLine1 = caps.pair(lines.firstColor, lines.first),
                contentTextLine2 = lines.second,
                contentTextColorIdLine2 = caps.pair(lines.secondColor, lines.second)
            )
        }

        is ProjectionFrame.MenuScreen -> {
            val header = frame.headerText.sanitized(caps)
            val lines = contentLines(
                frame.contentTextLine1.sanitized(caps), frame.contentTextColorIdLine1,
                frame.contentTextLine2.sanitized(caps), frame.contentTextColorIdLine2
            )
            frame.copy(
                headerBgColorId = caps.background(frame.headerBgColorId),
                headerText = header,
                headerTextColorId = caps.pair(frame.headerTextColorId, header),
                bodyBgColorId = caps.background(frame.bodyBgColorId),
                upActionIconTintColorId = caps.foreground(frame.upActionIconTintColorId),
                downActionIconTintColorId = caps.foreground(frame.downActionIconTintColorId),
                leftActionIconTintColorId = caps.foreground(frame.leftActionIconTintColorId),
                rightActionIconTintColorId = caps.foreground(frame.rightActionIconTintColorId),
                contentIconTintColorId = caps.foreground(frame.contentIconTintColorId),
                contentTextLine1 = lines.first,
                contentTextColorIdLine1 = caps.pair(lines.firstColor, lines.first),
                contentTextLine2 = lines.second,
                contentTextColorIdLine2 = caps.pair(lines.secondColor, lines.second)
            )
        }

        is ProjectionFrame.PopUp -> {
            val text = frame.text.sanitized(caps)
            val paintsIcon = paintsPopUpIcon(frame.iconId, caps)
            frame.copy(
                bgColorId = caps.background(frame.bgColorId),
                iconId = if (paintsIcon) frame.iconId else IconId.IC_NONE,
                iconTintColorId = if (paintsIcon) caps.foreground(frame.iconTintColorId) else null,
                text = text,
                textColorId = caps.pair(frame.textColorId, text),
                leftActionIconTintColorId = caps.foreground(frame.leftActionIconTintColorId),
                leftActionContentIconTintColorId =
                    caps.foreground(frame.leftActionContentIconTintColorId),
                leftActionBgColorId = caps.background(frame.leftActionBgColorId),
                rightActionIconTintColorId = caps.foreground(frame.rightActionIconTintColorId),
                rightActionContentIconTintColorId =
                    caps.foreground(frame.rightActionContentIconTintColorId),
                rightActionBgColorId = caps.background(frame.rightActionBgColorId)
            )
        }

        // Indicator masks and control packets carry neither colour nor text.
        is ProjectionFrame.ActiveIndicators,
        is ProjectionFrame.DismissModal,
        is ProjectionFrame.RequestSabMode -> frame
    }

    /** Null when nothing readable is left of the text: the cluster would accept the popup and draw nothing. */
    fun adapt(content: PopUpContent, caps: VehicleCapabilities): PopUpContent? {
        val text = sanitizeMessage(content.text, caps)
        if (text.isBlank()) return null
        return content.copy(
            text = text,
            background = caps.background(content.background),
            icon = if (paintsPopUpIcon(content.icon, caps)) content.icon else IconId.IC_NONE
        )
    }

    /** Also called for the plain message of a queued popup, which never reaches [adapt] as a frame. */
    fun sanitizeMessage(message: String, caps: VehicleCapabilities): String {
        val visible = message.withoutBidiControls()
        return if (caps.measured != null) MeasuredGlyphs.adapt(visible)
        else sanitizer.sanitize(visible, caps.segmentDisplay)
    }

    /** Whether the popup slot draws [icon]. A cluster nobody has measured gets the benefit of the doubt. */
    fun paintsPopUpIcon(icon: IconId, caps: VehicleCapabilities): Boolean =
        caps.measured?.let { icon.id in it.popUpIconIds } ?: true

    private fun String?.sanitized(caps: VehicleCapabilities): String? =
        this?.let { sanitizeMessage(it, caps) }

    private class ContentLines(
        val first: String?,
        val firstColor: ColorId?,
        val second: String?,
        val secondColor: ColorId?
    )

    /**
     * Moves a second line that has no first one above it into the first.
     *
     * A cluster rejects the whole screen otherwise, and the rider is left looking at the previous
     * page. This one does not wait for a measured cluster: nothing is lost by sending the same text
     * one line higher, and a rejected screen loses all of it.
     */
    private fun contentLines(first: String?, firstColor: ColorId?, second: String?, secondColor: ColorId?) =
        if (first.isNullOrEmpty() && !second.isNullOrEmpty()) ContentLines(second, secondColor, null, null)
        else ContentLines(first, firstColor, second, secondColor)

    /**
     * A segment cluster has no palette, so every id collapses onto the two the protocol
     * guarantees.
     *
     * Which of the two is decided by the field's ROLE, never by the colour's brightness. Folding by
     * luminance looks reasonable until GREY_LIGHT — the artist line of the music preset — lands on
     * black over a black background and the line disappears. Backgrounds go dark, everything drawn
     * on top of them goes light, which is what a monochrome panel physically is.
     *
     * A null stays null: putIdOrOmit makes an absent optional vanish from the buffer, so inventing
     * a colour for one would shift every field after it and the BTU would reject the frame.
     */
    private fun VehicleCapabilities.background(color: ColorId): ColorId =
        if (supportsColor) color else ColorId.PURE_BLACK

    @JvmName("backgroundOrNull")
    private fun VehicleCapabilities.background(color: ColorId?): ColorId? =
        color?.let { background(it) }

    private fun VehicleCapabilities.foreground(color: ColorId?): ColorId? =
        if (color == null || supportsColor) color else ColorId.PURE_WHITE

    /**
     * Keeps the TLV invariant [com.opensab.sab.protocol.projection.ProjectionBuffer.putTlvText]
     * enforces: a colour id must be present exactly when the text is.
     *
     * Sanitising a title that was entirely Thai empties it, and handing the encoder an empty string
     * with a non-null colour throws in the middle of the render loop.
     */
    private fun VehicleCapabilities.pair(color: ColorId?, text: String?): ColorId? =
        if (text.isNullOrEmpty()) null else foreground(color)
}
