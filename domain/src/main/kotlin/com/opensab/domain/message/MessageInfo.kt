package com.opensab.domain.message

data class MessageInfo(
    val sender: String,
    val body: String,
    val appName: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val notificationKey: String? = null,
    /** The sender is the title the app wrote, which may not be a name and may carry part of the message. */
    val isSenderFromTitle: Boolean = false
) {
    override fun toString(): String = "MessageInfo(appName=$appName, bodyChars=${body.length}, timestamp=$timestamp)"
}
