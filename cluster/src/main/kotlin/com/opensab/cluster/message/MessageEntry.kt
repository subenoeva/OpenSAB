package com.opensab.cluster.message

import com.opensab.cluster.PageProvider
import com.opensab.domain.message.MessageInfo

internal fun messageEntryPage(
    currentMessage: MessageInfo?,
    readPage: () -> PageProvider,
    menuPage: () -> PageProvider
): PageProvider = if (currentMessage != null) readPage() else menuPage()

/**
 * This very message, for [com.opensab.cluster.mirror.MirrorAction.subject]. A conversation keeps one
 * notification for all of its messages, so the key alone does not tell them apart.
 */
internal val MessageInfo.subject: Any get() = Triple(notificationKey, timestamp, body)
