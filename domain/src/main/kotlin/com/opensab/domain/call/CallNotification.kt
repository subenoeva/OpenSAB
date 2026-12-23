package com.opensab.domain.call

/**
 * Raw values read from `Notification.extras`, with no judgement applied: deciding whether this is a
 * call worth showing, and in what state, is [CallNotificationParser]'s job on the JVM side.
 */
data class CallNotification(
    val key: String,
    val packageName: String,
    val category: String?,
    val template: String?,
    val callType: Int?,
    val title: String?,
    val personName: String?,
    val personUri: String?,
    /** When this very post was made. A repost has another, and so has the next call under the same key. */
    val postTimeMillis: Long = 0L,
    /** Posted by the phone app or by the call screen of the system, and so a call Telecom can act on. */
    val isOfThePhone: Boolean = false,
    /** What the phone's audio was doing when this was read. */
    val audio: CallAudio = CallAudio.UNKNOWN
) {
    override fun toString(): String = "CallNotification(packageName=$packageName, callType=$callType)"
}

/**
 * What can be done to the live call.
 *
 * It travels inside [CallNotificationEvent.Posted] instead of living in a global because the
 * platform handles — the notification's `PendingIntent`s — only exist at the edge Android built.
 * The source keeps the commands next to the state they act on, so "which call is live" and "how to
 * act on it" have the same owner.
 *
 * [answer] is `SELECT` while ringing, [reject] is `@Back` while ringing, [disconnect] is `@Back`
 * once the call is up.
 */
interface CallCommands {

    /** `true` is only that it was sent: Android refuses to open a screen without telling the sender. */
    fun answer(): Boolean
    fun reject(): Boolean
    fun disconnect(): Boolean

    /** Whether there is anything to turn a ringing call down with. */
    val canReject: Boolean get() = true

    /** Whether there is anything to hang up with. */
    val canDisconnect: Boolean get() = true

    /** Whether it came with any button at all. */
    val hasHandles: Boolean get() = true

    /** Whether [answer] has to open a screen of the app that rings, which Android may refuse. */
    val answerOpensScreen: Boolean get() = false

    /**
     * Whether [other] came with the very same handles, which is proof that both are about one call.
     * False when in doubt.
     */
    fun hasSameHandlesAs(other: CallCommands): Boolean = false
}

sealed interface CallNotificationEvent {

    data class Posted(
        val notification: CallNotification,
        val commands: CallCommands
    ) : CallNotificationEvent

    /**
     * The notification under [key] is no longer a live call, **however it stopped being one**.
     *
     * Retired from the shade is the obvious way and it is not the only one: Google Dialer answers a
     * rejection by **re-posting the very same key without its `CallStyle`** — the call moves to
     * screening, the notification stays, and nothing is ever removed. Read as "removed", that event
     * never came and the cluster sat on a ringing call for six and a half minutes.
     *
     * Carries the key because only that call is over. Both the bus and
     * [DefaultCallManager.onRemoved] filter on it, so an event about any other notification on the
     * phone moves nothing.
     */
    data class Removed(val key: String) : CallNotificationEvent {
        override fun toString(): String = "Removed"
    }

    data object ListenerDisconnected : CallNotificationEvent
}
