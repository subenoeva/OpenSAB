package com.opensab.app.service

import com.opensab.sab.session.ActiveLink
import com.opensab.sab.session.SessionEnd
import com.opensab.sab.session.SessionEndCause
import com.opensab.sab.session.SessionEndCause.FAILED
import com.opensab.sab.session.SessionEndCause.LINK_LOST
import com.opensab.sab.session.SessionEndCause.REQUESTED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class SessionMarkerTest {

    private val a = "02:00:00:00:00:0A"
    private val b = "02:00:00:00:00:0B"

    private var now = 1.hours.inWholeMilliseconds
    private val store = object : SessionMarkerStore {
        var marker: SessionMarker? = null

        override fun read() = marker

        override fun write(marker: SessionMarker?) {
            this.marker = marker
        }
    }
    private var keeper = SessionMarkerKeeper(store) { now }

    private val alive get() = SessionMarker(a, now, closed = false)

    private fun connected(sessionId: Long, mac: String = a) = keeper.onConnected(ActiveLink(mac, sessionId))
    private fun ended(sessionId: Long, cause: SessionEndCause, mac: String = a) =
        keeper.onEnd(SessionEnd(sessionId, mac, cause))

    /** What a process that died left behind, for a new one to find. */
    private fun leftBehind(marker: SessionMarker) {
        store.marker = marker
        keeper = SessionMarkerKeeper(store) { now }
    }

    @Test
    fun aProcessThatEndsNothingErasesNothing() {
        val left = alive
        leftBehind(left)
        now += 1_000

        assertEquals(left, store.marker)
    }

    @Test
    fun connectingWritesIt() {
        connected(1)

        assertEquals(SessionMarker(a, now, closed = false), store.marker)
    }

    @Test
    fun aRecoveryKeepsIt() {
        connected(1)
        assertEquals(alive, store.marker)

        now += 40_000
        connected(2)

        assertEquals(alive, store.marker)
    }

    @Test
    fun aDisconnectAskedForIsRemembered() {
        connected(1)
        ended(1, REQUESTED)

        assertEquals(SessionMarker(a, now, closed = true), store.marker)
    }

    @Test
    fun aLinkThatNeverCameBackIsNotSuppressed() {
        connected(1)
        ended(1, LINK_LOST)

        assertNull(store.marker)
    }

    @Test
    fun cancellingWhilePairingIsRemembered() {
        leftBehind(alive)

        ended(1, REQUESTED)

        assertEquals(SessionMarker(a, now, closed = true), store.marker)
    }

    @Test
    fun theFailureOfAnotherMotorcycleDoesNotLiftTheSuppression() {
        ended(1, REQUESTED)
        ended(2, FAILED, mac = b)

        assertEquals(SessionMarker(a, now, closed = true), store.marker)
    }

    @Test
    fun anOldEndDoesNotEraseTheNewSession() {
        connected(2)
        ended(1, LINK_LOST)

        assertEquals(alive, store.marker)
    }

    @Test
    fun anEndSeenTwiceCountsOnce() {
        ended(1, REQUESTED)
        connected(2)
        ended(1, REQUESTED)

        assertEquals(alive, store.marker)
    }

    @Test
    fun aConnectionToldAfterItsEndIsNotAlive() {
        ended(1, REQUESTED)
        connected(1)

        assertTrue(store.marker!!.closed)
    }

    @Test
    fun anErrorErasesIt() {
        connected(1)
        ended(1, FAILED)
        assertNull(store.marker)

        leftBehind(alive)
        ended(1, FAILED)
        assertNull("without having connected", store.marker)
    }

    @Test
    fun aLongRideStaysRecent() {
        connected(1)
        now += 60.minutes.inWholeMilliseconds
        keeper.refresh()
        now += 5.minutes.inWholeMilliseconds

        assertTrue(store.marker!!.diedAlive(now))
    }

    @Test
    fun refreshingWithoutASessionDoesNothing() {
        connected(1)
        ended(1, REQUESTED)
        val closed = store.marker

        now += 1_000
        keeper.refresh()

        assertEquals(closed, store.marker)
    }

    private fun marker(closed: Boolean, age: Duration) = SessionMarker(a, now - age.inWholeMilliseconds, closed)

    @Test
    fun aClockThatWentBackIsNotRecent() {
        assertFalse(marker(closed = false, age = (-1).milliseconds).diedAlive(now))
        assertFalse(marker(closed = true, age = (-1).milliseconds).closedOnPurpose(now))
    }

    @Test
    fun theLimitsAreExclusive() {
        assertTrue(marker(closed = false, age = 10.minutes - 1.milliseconds).diedAlive(now))
        assertFalse(marker(closed = false, age = 10.minutes).diedAlive(now))
        assertTrue(marker(closed = true, age = 12.hours - 1.milliseconds).closedOnPurpose(now))
        assertFalse(marker(closed = true, age = 12.hours).closedOnPurpose(now))
    }

    @Test
    fun eachMarkerAnswersOneQuestion() {
        assertFalse(marker(closed = true, age = Duration.ZERO).diedAlive(now))
        assertFalse(marker(closed = false, age = Duration.ZERO).closedOnPurpose(now))
    }
}
