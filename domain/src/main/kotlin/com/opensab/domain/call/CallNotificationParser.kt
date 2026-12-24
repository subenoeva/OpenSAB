package com.opensab.domain.call

/**
 * The only place where "this is a call" gets decided, kept pure so the suite reaches it.
 *
 * Not a single localized string is read here. The notification's body text and its action labels
 * are translated, so matching them would work in one language and fail in the next; the status
 * comes from `android.callType`, which is an integer, and the filter from two platform constants.
 * Measured against Google Dialer on API 36.
 */
internal object CallNotificationParser {

    /** @return the call status to show, or `null` when this notification is not one. */
    fun liveStatus(notification: CallNotification): CallStatus? {
        // A missed call is turned down here too: it arrives with `category=missed_call` and no
        // CallStyle at all.
        if (!isCallStyle(notification)) return null
        if (!isCallCategory(notification.category)) return null

        return when (notification.callType) {
            CALL_TYPE_INCOMING -> CallStatus.RINGING
            CALL_TYPE_ONGOING -> CallStatus.ACTIVE
            // Call screening is 3, and the rest are not states this template defines. Neither is
            // something to put in front of a rider at 90 km/h.
            else -> null
        }
    }

    /**
     * Google Dialer leaves the category out while its own screen is in front, as it is when a call comes
     * in with the phone locked: the call rings on, under the same key.
     */
    fun isCallCategory(category: String?): Boolean = category == null || category == CATEGORY_CALL

    fun parse(notification: CallNotification): CallInfo? {
        val status = liveStatus(notification) ?: return null
        val person = notification.personName?.clean()
        val title = notification.title?.clean()

        return CallInfo(
            callerName = person?.ifBlank { null }
                ?: title?.ifBlank { null }
                ?: "",
            callerNumber = numberOf(notification),
            status = status,
            // Never stamped here. The timestamp means "when this call showed up" and belongs to
            // the source, once per key: a parser that stamped it would return a different object
            // on every repost of a call that has not moved, and the engine would repaint on each.
            timestamp = 0L
        )
    }

    /**
     * Who calls, or `null` when nothing says so: the number, or the contact the phone app looked up. A name
     * alone is not enough, because "Private number" is one too, in every language.
     */
    fun callerOf(notification: CallNotification): String? {
        val uri = notification.personUri?.clean().orEmpty()
        return when {
            uri.startsWith(TEL_SCHEME) -> uri.takeIf { it.isANumber() }
            uri.startsWith(CONTACT_SCHEME) -> uri
            else -> notification.title?.clean()?.takeIf { it.looksLikeANumber() && it.isANumber() }
        }
    }

    /** Who calls, by whatever this says: number, contact or just a name. `null` if it says nothing. */
    fun labelOf(notification: CallNotification): String? = callerOf(notification)
        ?: notification.personName?.clean()?.ifBlank { null }
        ?: notification.title?.clean()?.ifBlank { null }

    /**
     * The name and the number for a call of the phone, out of every notification there is of it. A `CallStyle`
     * names the caller; the title of another one often does, and is taken for lack of anything better.
     */
    fun callerAmong(notifications: List<CallNotification>): Pair<String, String> {
        val best = notifications.sortedByDescending { (if (isCallStyle(it)) 2 else 0) + (if (it.personName.isNullOrBlank()) 0 else 1) }
        val names = best.mapNotNull { it.personName?.clean()?.ifBlank { null } ?: it.title?.clean()?.ifBlank { null } }
        val number = best.firstNotNullOfOrNull { numberOf(it).ifBlank { null } }.orEmpty()
        return (names.firstOrNull { !it.looksLikeANumber() } ?: names.firstOrNull() ?: number) to number
    }

    /** Whether it names who [shown] names: by the number if both have one, or else by the name. */
    fun isOf(shown: CallInfo, notification: CallNotification): Boolean {
        val (name, number) = callerAmong(listOf(notification))
        val digits = number.filter(Char::isDigit)
        val shownDigits = shown.callerNumber.filter(Char::isDigit)
        return if (digits.isNotEmpty() && shownDigits.isNotEmpty()) digits == shownDigits else name.isNotEmpty() && name == shown.callerName
    }

    private fun isCallStyle(notification: CallNotification) = notification.template == CALL_STYLE_TEMPLATE

    private fun numberOf(notification: CallNotification): String =
        notification.personUri?.clean()?.takeIf { it.startsWith(TEL_SCHEME) }?.removePrefix(TEL_SCHEME)
            ?: notification.title?.clean()?.takeIf { it.looksLikeANumber() }
            ?: ""

    /** Whether it says it is a call by itself, whoever posts it. */
    fun saysItIsACall(notification: CallNotification): Boolean =
        notification.category == CATEGORY_CALL || (isCallStyle(notification) && isCallCategory(notification.category))

    /** Networks send codes such as "-2" in the place of a number they hide. */
    private fun String.isANumber(): Boolean = count { it.isDigit() } >= SHORTEST_NUMBER

    /**
     * Drops the Unicode format characters a dialer wraps its text in.
     *
     * Google Dialer publishes `android.title` as `"‪+34 600 11 12 22‬"` — bidi controls
     * that `dumpsys` prints invisibly. Left in, they defeat [looksLikeANumber] so every call would
     * carry an empty number, and they ride to the cluster, where `AsciiFoldingTextSanitizer` renders
     * each as `?` on indicator hardware.
     */
    private fun String.clean(): String =
        filterNot { it.category == CharCategory.FORMAT }.trim()

    private fun String.looksLikeANumber(): Boolean =
        isNotBlank() && all { it.isDigit() || it in NUMBER_PUNCTUATION }

    private const val CALL_STYLE_TEMPLATE = "android.app.Notification\$CallStyle"
    private const val CATEGORY_CALL = "call"
    private const val CALL_TYPE_INCOMING = 1
    private const val CALL_TYPE_ONGOING = 2
    private const val TEL_SCHEME = "tel:"
    private const val CONTACT_SCHEME = "content://com.android.contacts/"
    private const val SHORTEST_NUMBER = 3
    private const val NUMBER_PUNCTUATION = "+ ()-.#*"
}
