package com.opensab.sab.session

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** What is told of a lost link to whoever held something back, and in which order. */
class InterruptionOutcomeTest {

    private class Witness(override val name: String, private val trace: MutableList<String>) : SessionParticipant {
        override fun onSessionStarted(session: SabSession) {
            trace += "started $name"
        }

        override fun onSessionClosing(session: SabSession) {
            trace += "closing $name expected=${session.recoveryExpected}"
        }

        override fun onInterruption(outcome: InterruptionOutcome) {
            trace += "$outcome $name"
        }
    }

    private fun recovery(body: suspend TestScope.(RecoveryRig) -> Unit) = runTest {
        val rig = RecoveryRig(this, participants = { trace -> listOf(Witness("a", trace), Witness("b", trace)) })
        try {
            body(rig)
        } finally {
            rig.shutdown()
        }
    }

    /** What participant a was told. */
    private val RecoveryRig.outcomes
        get() = trace.filter { it.endsWith(" a") && !it.startsWith("started") }.map { it.removeSuffix(" a") }

    @Test
    fun aShortCutIsOnlyRestored() = recovery { rig ->
        rig.start()
        rig.script += Attempt(link = 4.seconds)

        rig.loseLink()
        rig.pass(60.seconds)

        assertEquals(listOf("RESTORED"), rig.outcomes)
        assertEquals(listOf("opened #1", "RESTORED #1 as #2"), rig.trace.filter { it.startsWith("opened") || " as " in it })
    }

    @Test
    fun restoredComesAfterEveryParticipantStarted() = recovery { rig ->
        rig.start()
        rig.trace.clear()
        rig.onSession = { rig.trace += "pipeline" }

        rig.loseLink()

        assertEquals(
            listOf("started a", "started b", "RESTORED a", "RESTORED b", "RESTORED #1 as #2"),
            rig.trace.dropWhile { it != "pipeline" }.drop(1)
        )
        assertIs<SabSessionState.Connected>(rig.state)
    }

    @Test
    fun aLongCutExpiresTheGraceAndIsThenRestored() = recovery { rig ->
        rig.start()
        rig.script += Attempt(link = 15.seconds)
        rig.loseLink()

        rig.waitUntil(9_999)
        assertEquals(emptyList(), rig.outcomes)
        rig.waitUntil(10_000)
        assertEquals(listOf("GRACE_EXPIRED"), rig.outcomes)
        assertTrue("GRACE_EXPIRED #1" in rig.trace)
        rig.waitUntil(15_000)

        assertEquals(listOf("GRACE_EXPIRED", "RESTORED"), rig.outcomes)
    }

    @Test
    fun aRecoveryThatFailsEndsOnce() = recovery { rig ->
        rig.start()
        rig.script += Attempt(link = null)
        var told: List<String> = emptyList()
        rig.onEnd = { told = rig.outcomes }

        rig.loseLink()
        rig.pass(70.seconds)

        assertEquals(listOf("GRACE_EXPIRED", "ENDED"), rig.outcomes)
        assertEquals(rig.outcomes, told, "told before anybody sees it is over")
        assertEquals(1, rig.trace.count { it == "ENDED #1" })
    }

    @Test
    fun aDisconnectWithinTheGraceEndsWithoutExpiringIt() = recovery { rig ->
        rig.start()
        rig.script += Attempt(link = null)
        rig.loseLink()
        rig.pass(5.seconds)

        rig.disconnect()
        rig.pass(60.seconds)

        assertEquals(listOf("ENDED"), rig.outcomes)
    }

    @Test
    fun aGraceThatExpiresAfterRestoringIsDropped() = recovery { rig ->
        rig.start()
        rig.script += Attempt(link = 5.seconds, assignment = 4.seconds)
        rig.loseLink()
        rig.waitUntil(9_999)
        assertEquals(listOf("RESTORED"), rig.outcomes)

        rig.pass(5.seconds)

        assertEquals(listOf("RESTORED"), rig.outcomes)
    }

    @Test
    fun aSlowCloseDoesNotDelayTheGrace() = recovery { rig ->
        rig.start()
        repeat(3) { rig.session.onClose("slow $it") { delay(4.seconds) } }

        rig.loseLink()
        rig.waitUntil(10_000)

        assertEquals(listOf("GRACE_EXPIRED"), rig.outcomes)
        assertFalse("close #1" in rig.trace, "the lost session is still closing")
    }

    @Test
    fun aFailedAttemptStillExpectsRecovery() = recovery { rig ->
        rig.start()
        rig.failParticipants = true
        rig.trace.clear()

        rig.loseLink()

        assertEquals(List(2) { "closing a expected=true" }, rig.trace.filter { it.startsWith("closing a") })
        assertEquals(emptyList(), rig.outcomes)
    }

    @Test
    fun theAttemptThatEndsItDoesNotExpectRecovery() = recovery { rig ->
        rig.start()
        rig.failParticipants = true
        rig.participantFailure = Final()
        rig.trace.clear()

        rig.loseLink()

        val told = rig.trace.filter { it.startsWith("closing a") || it.endsWith("ENDED a") }
        assertEquals(listOf("closing a expected=true", "closing a expected=false", "ENDED a"), told)
        assertIs<SabSessionState.Error>(rig.state)
    }

    @Test
    fun disconnectingRightAfterRestoringClosesTheNewSession() = recovery { rig ->
        rig.start()
        rig.onRestored = { rig.controller.submit(SessionCommand.Disconnect(SessionOrigin.DASHBOARD, 2)) }

        rig.loseLink()

        assertEquals(SabSessionState.Disconnected, rig.state)
        assertEquals(listOf("RESTORED"), rig.outcomes)
        assertTrue(rig.trace.indexOf("RESTORED #1 as #2") in 0..<rig.trace.indexOf("closing #2"), rig.trace.toString())
        assertTrue(rig.trace.none { it.startsWith("ENDED") })
        assertEquals("closing a expected=false", rig.trace.last { it.startsWith("closing a") })
    }

    private class Final : IllegalStateException(), FinalSessionFailure
}
