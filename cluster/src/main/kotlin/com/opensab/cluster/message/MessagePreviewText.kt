package com.opensab.cluster.message

import com.opensab.cluster.strip.cutTo
import com.opensab.cluster.strip.forTheStrip
import com.opensab.cluster.text.TextBudget
import com.opensab.domain.message.MessageInfo
import com.opensab.domain.settings.MessagePreviewMode

/**
 * What the band says of [message]. Never empty: with nothing else to say it is the [header].
 *
 * Only [MessagePreviewMode.SENDER_AND_TEXT] reads the body, which in a group starts with who wrote. Without it
 * a title the app wrote is not shown either, as it may carry part of the message: the app is named instead.
 */
internal fun messagePreviewText(message: MessageInfo, mode: MessagePreviewMode, header: String): String {
    require(mode != MessagePreviewMode.OFF) { "With the preview off there is nothing to say" }
    val body = if (mode == MessagePreviewMode.SENDER_AND_TEXT) message.body.forTheStrip() else ""
    val text = if (body.isNotEmpty()) {
        "${message.sender.asSender().ifEmpty { header }}: $body"
    } else {
        val sender = (if (message.isSenderFromTitle) message.appName.orEmpty() else message.sender).asSender()
        if (sender.isEmpty()) header else "$header: $sender"
    }
    return text.cutTo(TextBudget.POPUP)
}

/** Short enough for a long name to leave room for the message. */
private fun String.asSender(): String = forTheStrip().cutTo(TextBudget.LINE).trimEnd()
