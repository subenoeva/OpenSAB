package com.opensab.sab.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** A link that drops with the session already connected, and what the controller does about it. */
@OptIn(ExperimentalCoroutinesApi::class)
class LinkRecoveryTest {

    private fun recovery(
        policy: LinkRecoveryPolicy = LinkRecoveryPolicy.ANDROID,
        reconnect: ReconnectPolicy = ReconnectPolicy.NONE,
        body: suspend TestScope.(RecoveryRig) -> Unit
    ) = runTest {
        val rig = RecoveryRig(this, policy, reconnect)
        try {
            body(rig)
        } finally {
            rig.shutdown()
        }
    }

    private val silence = Attempt(link = null)

    @Test
    fun aShortCutGoesStraightFromConnectedToRecoveringAndBack() = recovery { rig ->
        val attempt = rig.start()
        rig.states.clear()
        rig.script += Attempt(link = 4.seconds)

        rig.loseLink()
        assertEquals(SabSessionState.Connecting(ConnectionStep.RECOVERING_LINK, attempt, recovering = true), rig.state)
        rig.pass(4.seconds)

        assertEquals(
            listOf(ConnectionStep.RECOVERING_LINK, ConnectionStep.ESTABLISHING_SECURITY, ConnectionStep.RUNNING_ASSIGNMENT),
            rig.states.dropLast(1).map { assertIs<SabSessionState.Connecting>(it).step }
        )
        assertIs<SabSessionState.Connected>(rig.states.last())
        assertEquals(emptyList(), rig.abandoned)
        assertEquals(emptyList(), rig.idles)
    }

    @Test
    fun everyStageOfARecoverySaysSo() = recovery { rig ->
        rig.start()
        assertTrue(rig.states.filterIsInstance<SabSessionState.Connecting>().none { it.recovering })
        rig.states.clear()
        rig.script += Attempt(failure = IllegalStateException())

        rig.loseLink()
        rig.pass(2.seconds)

        val stages = rig.states.filterIsInstance<SabSessionState.Connecting>()
        assertTrue(stages.size >= 5 && stages.all { it.recovering }, stages.toString())
    }

    @Test
    fun theRecoveredSessionIsANewOneWithTheSameAttempt() = recovery { rig ->
        val attempt = rig.start()

        rig.loseLink()

        assertEquals(listOf(1L, 2L), rig.sessions.map { it.id })
        assertEquals(listOf(false, true), rig.sessions.map { it.isRecovery })
        assertTrue(rig.sessions.first().recoveryExpected)
        assertFalse(rig.sessions.last().recoveryExpected)
        assertEquals(attempt, rig.state.attempt)
    }

    @Test
    fun theOldSessionIsClosedBeforeTheNewOneOpens() = recovery { rig ->
        rig.start()

        rig.loseLink()

        assertTrue(rig.trace.indexOf("close #1") in 0..<rig.trace.indexOf("reopen"), rig.trace.toString())
    }

    @Test
    fun theRecoveryReopensWithTheTimeLeft() = recovery { rig ->
        rig.start()
        rig.script += Attempt(linkFailure = IllegalStateException())
        rig.script += silence

        rig.loseLink()
        rig.pass(1.seconds)

        assertEquals(listOf(0L to 60.seconds, 1_000L to 59.seconds), rig.reopened)
        assertEquals(listOf(0L), rig.opened)
    }

    /** Bluetooth turned off: the opener fails at once, every time. */
    @Test
    fun instantFailuresAreSpacedOneSecondApart() = recovery { rig ->
        rig.start()
        rig.afterScript = { Attempt(linkFailure = IllegalStateException()) }

        rig.loseLink()
        rig.pass(70.seconds)

        assertEquals(List(60) { it * 1_000L }, rig.reopened.map { it.first })
        assertEquals(SabSessionState.Disconnected, rig.state)
    }

    @Test
    fun withoutTheMotorcycleItEndsAfterAMinute() = recovery { rig ->
        val attempt = rig.start()
        rig.script += silence
        rig.loseLink()

        rig.waitUntil(59_999)
        assertTrue(assertIs<SabSessionState.Connecting>(rig.state).recovering)
        assertEquals(emptyList(), rig.idles)
        rig.waitUntil(60_000)

        assertEquals(SabSessionState.Disconnected, rig.state)
        assertEquals(listOf(attempt), rig.abandoned)
        assertEquals(1, rig.idles.size)
    }

    @Test
    fun aLinkThatIsUpAtTheDeadlineIsLeftToFinish() = recovery { rig ->
        rig.start()
        rig.script += Attempt(link = 58.seconds, discovery = 5.seconds, assignment = 3.seconds)
        rig.loseLink()

        rig.waitUntil(65_999)
        assertEquals(emptyList(), rig.cancelledLinks)
        assertIs<SabSessionState.Connecting>(rig.state)
        rig.waitUntil(66_000)

        assertIs<SabSessionState.Connected>(rig.state)
    }

    @Test
    fun anAssignmentUnderWayAtTheDeadlineIsLeftToFinish() = recovery { rig ->
        rig.start()
        rig.script += Attempt(link = 58.seconds, tellsLinked = false, assignment = 5.seconds)

        rig.loseLink()
        rig.waitUntil(63_000)

        assertIs<SabSessionState.Connected>(rig.state)
    }

    @Test
    fun theLinkOfAFailedAttemptDoesNotCountForTheNext() = recovery { rig ->
        rig.start()
        rig.script += Attempt(link = 50.seconds, assignment = 5.seconds, failure = IllegalStateException())
        rig.script += silence

        rig.loseLink()
        rig.waitUntil(60_000)

        assertEquals(listOf(60_000L), rig.cancelledLinks)
        assertEquals(SabSessionState.Disconnected, rig.state)
    }

    @Test
    fun aSlowCloseSpendsTheWindowAndDoesNotMoveIt() = recovery { rig ->
        rig.start()
        rig.session.onClose("slow") { delay(4.seconds) }
        rig.script += silence

        rig.loseLink()
        rig.waitUntil(60_000)

        assertEquals(listOf(4_000L to 56.seconds), rig.reopened)
        assertEquals(SabSessionState.Disconnected, rig.state)
    }

    @Test
    fun aLinkThatIsUpAtTheDeadlineAndFailsEndsTheRecovery() = recovery { rig ->
        rig.start()
        rig.script += Attempt(link = 58.seconds, assignment = 5.seconds, failure = IllegalStateException())
        rig.loseLink()

        rig.waitUntil(62_999)
        assertIs<SabSessionState.Connecting>(rig.state)
        rig.waitUntil(90_000)

        assertEquals(SabSessionState.Disconnected, rig.state)
        assertEquals(1, rig.reopened.size)
    }

    @Test
    fun aFirstConnectionThatFailsStillFollowsTheReconnectPolicy() = recovery(reconnect = ReconnectPolicy.DEFAULT) { rig ->
        rig.script += Attempt(linkFailure = IllegalStateException())

        rig.start()

        val waiting = assertIs<SabSessionState.Connecting>(rig.state)
        assertEquals(ConnectionStep.WAITING_TO_RETRY, waiting.step)
        assertFalse(waiting.recovering)
        rig.pass(2.seconds)
        assertEquals(listOf(0L, 2_000L), rig.opened)
        assertEquals(emptyList(), rig.reopened)
        assertIs<SabSessionState.Connected>(rig.state)
    }

    @Test
    fun aLinkLostBeforeConnectedIsNotRecovered() = recovery { rig ->
        rig.script += Attempt(assignment = 5.seconds)
        rig.start()

        rig.loseLink()
        rig.pass(10.seconds)

        assertEquals(SabSessionState.Disconnected, rig.state)
        assertEquals(emptyList(), rig.reopened)
        assertTrue(rig.states.none { it is SabSessionState.Connecting && it.recovering })
    }

    @Test
    fun withoutAPolicyALostLinkEndsTheSession() = recovery(LinkRecoveryPolicy.NONE) { rig ->
        val attempt = rig.start()
        rig.states.clear()

        rig.loseLink()

        assertEquals(listOf<SabSessionState>(SabSessionState.Disconnected), rig.states)
        assertEquals(listOf(attempt), rig.abandoned)
        assertFalse(rig.session.recoveryExpected)
    }
}
