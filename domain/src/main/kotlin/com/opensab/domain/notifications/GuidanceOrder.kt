package com.opensab.domain.notifications

import com.opensab.domain.nav.DefaultNavigationManager

/**
 * The notification each app is guiding with, in the order they started. With two apps at once the
 * cluster keeps to the last to start, instead of swapping maneuvers with every update.
 *
 * One for the whole process: Android may bring the listener back as another instance, with another
 * [NotificationDispatcher], and a notification does not say when its app started. Used from the main
 * thread only.
 */
class GuidanceOrder {

    private data class Guiding(val key: String, val lastPostMillis: Long)

    private val apps = LinkedHashMap<String, Guiding>()

    /** An app already in keeps its place. */
    internal fun guides(notification: ListenedNotification<*, *>) {
        apps[notification.packageName] = Guiding(notification.key, notification.postTimeMillis)
    }

    /** Only the notification an app guides with ends its guidance: the others it posts do not count. */
    internal fun stopped(notification: ListenedNotification<*, *>) {
        if (apps[notification.packageName]?.key == notification.key) apps.remove(notification.packageName)
    }

    fun clear() = apps.clear()

    /** `true` while another app that started guiding after this one is still at it. */
    internal fun givesWay(notification: ListenedNotification<*, *>): Boolean {
        val packageName = notification.packageName
        val lastPost = apps[packageName]?.lastPostMillis ?: return false
        val (leader, leading) = apps.entries.last()
        if (leader == packageName) return false
        if (!isSilent(leading.lastPostMillis, notification.postTimeMillis) && !isSilent(lastPost, notification.postTimeMillis)) {
            guides(notification)
            return true
        }
        apps.remove(packageName)
        return false
    }

    /**
     * Starts over from the notifications still [active], given back in the order their apps started, for
     * the last to be the one on the cluster. An app keeps its place if the notification it was guiding
     * with is still there; one that has said nothing for too long goes first, and the ones not known go
     * last, by the time of their last post.
     *
     * That time is all there is when the process has just started. With two apps guiding, the last to
     * speak is then taken for the last to start, and may not be.
     */
    internal fun <N : ListenedNotification<*, *>> restore(active: List<N>): List<N> {
        val keys = active.map { it.key }.toSet()
        val known = apps.filterValues { it.key in keys }.keys.toList()
        apps.clear()
        val newest = active.maxOfOrNull { it.postTimeMillis } ?: return emptyList()
        return active.sortedWith(
            compareBy(
                { !isSilent(it.postTimeMillis, newest) },
                { known.indexOf(it.packageName).takeIf { place -> place >= 0 } ?: known.size },
                { it.postTimeMillis }
            )
        )
    }

    private fun isSilent(lastPostMillis: Long, nowMillis: Long) =
        nowMillis - lastPostMillis >= DefaultNavigationManager.APP_SILENT_MILLIS
}
