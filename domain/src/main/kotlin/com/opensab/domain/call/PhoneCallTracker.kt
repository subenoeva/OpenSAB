package com.opensab.domain.call

/**
 * The call of the phone, out of what the system says of its lines. Notifications only put a name to it:
 * one that comes late, with no buttons, saying something else or never, changes nothing else.
 *
 * The system says that the phone rings and not who, and one state stands for all the calls there are. So
 * [Current.isOnly] keeps whether this is known to be the only call, which it is for as long as the phone
 * was seen idle before it and nothing has rung since.
 *
 * **Owner: `DefaultCallManager`**, which feeds it from one thread.
 */
internal class PhoneCallTracker(private val newId: () -> Long, private val nowMillis: () -> Long) {

    /**
     * @property id another one as soon as it may be another call.
     * @property sim the one it is on, or `null` if there were several to choose from.
     * @property known who had the call before this one, which is not who has this one.
     */
    data class Current(
        val id: Long,
        val status: CallStatus,
        val isOnly: Boolean,
        val since: Long,
        val sim: Int?,
        val known: Set<String> = emptySet()
    )

    private class Notice(val posted: CallNotificationEvent.Posted, val callId: Long?, val at: Long)

    private val notices = LinkedHashMap<String, Notice>()

    /** Whether the system says what the lines do. If not, only notifications tell. */
    var isListening = false
        private set

    var current: Current? = null
        private set

    /** Whether every line was seen idle after the last call. */
    private var sawIdle = false

    /** The last call that ended, and when. */
    private var over: Pair<Long, Long>? = null

    /** @param told the call that notifications had told of until now, if the system tells of it from here on. */
    fun onLines(lines: PhoneLines?, told: Long? = null) {
        isListening = lines != null
        val before = current
        val isStillThere = before != null && lines != null && (before.sim ?: lines.busy.firstOrNull()) in lines.busy
        val status = lines?.statusAfter(before?.status?.takeIf { isStillThere } ?: CallStatus.IDLE) ?: CallStatus.IDLE
        if (lines == null || lines.busy.isEmpty()) sawIdle = lines != null
        val fits = lines != null && lines.busy.size == 1
        val sims = lines?.simsIn(status).orEmpty()
        val sim = before?.sim?.takeIf { it in sims } ?: sims.singleOrNull()
        if (before != null && status == CallStatus.IDLE) over = before.id to nowMillis()
        current = when {
            status == CallStatus.IDLE -> null
            before == null -> Current(told ?: newId(), status, isOnly = sawIdle && fits, since = nowMillis(), sim = sim)
            // The SIM it was on went quiet and another is left: that is somebody else.
            sim != before.sim -> another(status, sim, before)
            status == before.status -> before.copy(isOnly = before.isOnly && fits)
            // Answered. With another call around it may be that the one ringing went and the other stayed.
            status == CallStatus.ACTIVE && before.isOnly -> before.copy(status = status, isOnly = fits)
            else -> another(status, sim, before)
        }
    }

    private fun another(status: CallStatus, sim: Int?, before: Current) =
        Current(newId(), status, isOnly = false, since = nowMillis(), sim = sim, known = named?.takeIf { it.first == before.id }?.second.orEmpty())

    fun onPosted(posted: CallNotificationEvent.Posted) {
        val key = posted.notification.key
        val old = notices[key]
        // Without a call, a key that was about the last one still is, and so is what comes right after it,
        // unless it says that it rings.
        val justOver = over?.takeIf { nowMillis() - it.second < EARLY_MILLIS }?.first
        val callId = current?.id ?: (old?.callId ?: justOver).takeIf { posted.status != CallStatus.RINGING }
        notices[key] = Notice(posted, callId, nowMillis())
    }

    fun onRemoved(key: String) {
        notices.remove(key)
    }

    fun forgetNotices() = notices.clear()

    /** For the next session, which knows nothing of the calls of this one. */
    fun reset() {
        onLines(null)
        forgetNotices()
        named = null
        over = null
    }

    /** Who the notifications said the last time that [current] was. */
    private var named: Pair<Long, Set<String>>? = null

    /**
     * [current], once looked at who it is now. With two calls up one can go and the other come back without
     * the system saying a thing, and then it is another call.
     */
    fun settled(): Current? {
        val call = current ?: return null
        val names = labels(noticesOfCurrent()).ifEmpty { return call }
        val before = named?.takeIf { it.first == call.id }?.second
        val isAnother = !call.isOnly && call.status == CallStatus.ACTIVE && before != null && names.none(before::contains)
        val now = if (isAnother) call.copy(id = newId()) else call
        named = now.id to names
        current = now
        return now
    }

    /** The notifications that are about [current], or none if they may be about another call. */
    fun noticesOfCurrent(): List<CallNotificationEvent.Posted> {
        val call = current ?: return emptyList()
        val all = notices.values.map { it.posted }
        val about = notices.values
            .filter { it.callId == call.id || (it.callId == null && call.since - it.at < EARLY_MILLIS) }
            .map { it.posted }
        return when {
            call.isOnly -> about
            call.status == CallStatus.RINGING -> all.filter { it.status == CallStatus.RINGING }.ifEmpty { about }
                .filter { labels(listOf(it)).none(call.known::contains) }
                .ofOneCaller()
            else -> all.filter { it.status == CallStatus.ACTIVE }.ifEmpty { all.filter { it.status == null } }.ofOneCaller()
        }
    }

    /** What is left to tell the calls by if the system stops telling: not the notification of one that was over. */
    fun noticesOfWhatGoesOn(): List<CallNotificationEvent.Posted> =
        notices.values.filter { current != null || it.callId == null }.map { it.posted }

    private fun List<CallNotificationEvent.Posted>.ofOneCaller() = takeIf { labels(it).size == 1 }.orEmpty()

    private companion object {
        /** A notification can be ahead of what the system says of the call, by this much at most. */
        const val EARLY_MILLIS = 1_500L
    }
}

internal val CallNotificationEvent.Posted.status: CallStatus? get() = CallNotificationParser.liveStatus(notification)

/** Everybody those notifications name, to tell one from another and never to log. */
internal fun labels(posts: List<CallNotificationEvent.Posted>): Set<String> =
    posts.mapNotNullTo(mutableSetOf()) { CallNotificationParser.labelOf(it.notification) }
