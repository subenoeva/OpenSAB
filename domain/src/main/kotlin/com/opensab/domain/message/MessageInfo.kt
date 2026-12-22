package com.opensab.domain.message

data class MessageInfo(
    val sender: String,
    val body: String,
    val appName: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val notificationKey: String? = null
) {
    override fun toString(): String = "MessageInfo(appName=$appName, bodyChars=${body.length}, timestamp=$timestamp)"
}
