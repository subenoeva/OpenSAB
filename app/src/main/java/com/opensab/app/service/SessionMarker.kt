package com.opensab.app.service

import com.opensab.logging.DeviceAlias
import com.opensab.sab.session.ActiveLink
import com.opensab.sab.session.SessionEnd
import com.opensab.sab.session.SessionEndCause
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** What the last session left written: alive, unless [closed] by somebody. */
data class SessionMarker(val macAddress: String, val atMillis: Long, val closed: Boolean) {

    /** The process died with it connected, just now. */
    fun diedAlive(nowMillis: Long): Boolean = !closed && nowMillis - atMillis in 0 until RECENT.inWholeMilliseconds

    /** Somebody disconnected it, and that still holds. */
    fun closedOnPurpose(nowMillis: Long): Boolean = closed && nowMillis - atMillis in 0 until SUPPRESSION.inWholeMilliseconds

    override fun toString(): String = "SessionMarker(${DeviceAlias.of(macAddress)}, atMillis=$atMillis, closed=$closed)"

    private companion object {
        val RECENT = 10.minutes
        val SUPPRESSION = 12.hours
    }
}

interface SessionMarkerStore {
    fun read(): SessionMarker?
    fun write(marker: SessionMarker?)
}

/**
 * The only writer, one per process, on the main thread. The state never reaches it: Disconnected does
 * not say whose end it is.
 */
class SessionMarkerKeeper(private val store: SessionMarkerStore, private val nowMillis: () -> Long) {

    private var connected: ActiveLink? = null

    /** The ends come in order and can be told again, so the last one seen is enough. */
    private var lastEnded = Long.MIN_VALUE

    fun onConnected(link: ActiveLink) {
        if (link.sessionId <= lastEnded) return
        connected = link
        write(link.macAddress, closed = false)
    }

    /**
     * Safe to repeat: an end already seen, or older than the session now connected, changes nothing.
     * One asked for is remembered even if it never connected; any other only clears its own motorcycle.
     */
    fun onEnd(end: SessionEnd) {
        if (end.sessionId <= lastEnded) return
        lastEnded = end.sessionId
        if (connected.let { it != null && it.sessionId > end.sessionId }) return
        connected = null
        if (end.cause == SessionEndCause.REQUESTED) {
            write(end.macAddress, closed = true)
        } else if (store.read()?.macAddress.equals(end.macAddress, ignoreCase = true)) {
            store.write(null)
        }
    }

    /** Keeps the marker of a long ride recent. A link being recovered still counts as the session. */
    fun refresh() {
        connected?.let { write(it.macAddress, closed = false) }
    }

    private fun write(macAddress: String, closed: Boolean) = store.write(SessionMarker(macAddress, nowMillis(), closed))

    companion object {
        val REFRESH = 5.minutes
    }
}
