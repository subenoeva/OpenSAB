package com.opensab.sab.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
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

    /** The attempt is over, and its link with it: the last second is not waited out. */
    @Test
    fun aLinkedAttemptThatFailsBeforeTheDeadlineDoesNotOutliveIt() = recovery { rig ->
        rig.start()
        rig.script += Attempt(link = 59_999.milliseconds, failure = IllegalStateException())
        rig.loseLink()
        rig.waitUntil(59_999)
        assertEquals(ConnectionStep.RECOVERING_LINK, assertIs<SabSessionState.Connecting>(rig.state).step)

        rig.waitUntil(60_000)

        assertEquals(SabSessionState.Disconnected, rig.state)
        assertEquals(1, rig.reopened.size)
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

    @Test
    fun disconnectingEndsTheRecoveryAtOnce() = recovery { rig ->
        val attempt = rig.start()
        rig.script += silence
        rig.loseLink()
        rig.pass(5.seconds)

        rig.disconnect()

        assertEquals(SabSessionState.Disconnected, rig.state)
        assertEquals(listOf(5_000L), rig.cancelledLinks)
        assertEquals(listOf(attempt), rig.abandoned)
        assertEquals(listOf(2), rig.idles)
        rig.pass(60.seconds)
        assertEquals(1, rig.reopened.size)
    }

    @Test
    fun aDisconnectConfirmedForThisAttemptIsAccepted() = recovery { rig ->
        val attempt = rig.start()
        rig.script += Attempt(linkFailure = IllegalStateException())
        rig.loseLink()

        rig.disconnect(confirmedFor = attempt)

        assertEquals(SabSessionState.Disconnected, rig.state)
    }

    @Test
    fun aDisconnectConfirmedForAnotherAttemptIsIgnored() = recovery { rig ->
        rig.start()
        rig.script += Attempt(linkFailure = IllegalStateException())
        rig.loseLink()

        rig.disconnect(confirmedFor = SessionAttemptId.next())

        assertTrue(assertIs<SabSessionState.Connecting>(rig.state).recovering)
    }

    @Test
    fun aDisconnectConfirmedBeforeAnAlertIsIgnored() = recovery { rig ->
        val attempt = rig.start()
        rig.script += silence
        rig.loseLink()
        rig.alert = true

        rig.disconnect(confirmedFor = attempt)

        assertTrue(assertIs<SabSessionState.Connecting>(rig.state).recovering)
    }

    @Test
    fun stoppingTheRecoveryEndsItAtOnce() = recovery { rig ->
        val attempt = assertNotNull(rig.start())
        rig.script += silence
        rig.loseLink()
        rig.pass(20.seconds)

        rig.stopRecovering(attempt)

        assertEquals(SabSessionState.Disconnected, rig.state)
        assertEquals(listOf(SessionEnd(2, RecoveryRig.MAC, SessionEndCause.REQUESTED)), rig.ends)
        assertEquals(listOf(attempt), rig.abandoned)
        assertEquals(1, rig.idles.size)
        rig.pass(60.seconds)
        assertEquals(1, rig.reopened.size)
    }

    @Test
    fun stoppingBetweenTwoAttemptsEndsItToo() = recovery { rig ->
        val attempt = assertNotNull(rig.start())
        rig.script += Attempt(linkFailure = IllegalStateException())
        rig.loseLink()

        rig.stopRecovering(attempt)
        rig.pass(5.seconds)

        assertEquals(SabSessionState.Disconnected, rig.state)
        assertEquals(1, rig.reopened.size)
    }

    /** The restored session has the attempt of the lost one, so the name alone does not tell them apart. */
    @Test
    fun stoppingRightAfterItCameBackLeavesTheNewSessionAlone() = recovery { rig ->
        val attempt = assertNotNull(rig.start())
        rig.onRestored = { rig.controller.submit(SessionCommand.StopRecovering(SessionOrigin.DASHBOARD, 2, attempt)) }

        rig.loseLink()
        rig.pass(5.seconds)

        assertEquals(attempt, assertIs<SabSessionState.Connected>(rig.state).attempt)
        assertEquals(ActiveLink(RecoveryRig.MAC, 2), rig.controller.activeLink)
        assertFalse(rig.session.isClosed)
        assertEquals(emptyList(), rig.ends)
        assertEquals(emptyList(), rig.idles)
    }

    @Test
    fun stoppingAnotherAttemptOrDuringAnAlertIsIgnored() = recovery { rig ->
        val attempt = assertNotNull(rig.start())
        rig.script += silence
        rig.loseLink()

        rig.stopRecovering(SessionAttemptId.next())
        rig.alert = true
        rig.stopRecovering(attempt)

        assertTrue(rig.controller.isRecovering(RecoveryRig.MAC))
        assertEquals(emptyList(), rig.ends)
    }

    @Test
    fun anotherMotorcycleReplacesTheRecovery() = recovery { rig ->
        val attempt = rig.start()
        rig.script += silence
        rig.loseLink()
        rig.states.clear()

        rig.start(RecoveryRig.OTHER)

        assertEquals(listOf(attempt), rig.abandoned)
        assertEquals(RecoveryRig.OTHER, assertIs<SabSessionState.Connected>(rig.state).vehicle.macAddress)
        assertEquals(2, rig.opened.size)
        assertTrue(rig.states.filterIsInstance<SabSessionState.Connecting>().none { it.recovering })
    }

    @Test
    fun askingForTheSameMotorcycleWhileWaitingTriesAtOnce() = recovery { rig ->
        rig.start()
        rig.script += Attempt(linkFailure = IllegalStateException())
        rig.script += silence
        rig.loseLink()
        rig.pass(300.milliseconds)

        val asked = rig.start(RecoveryRig.MAC.lowercase(), SessionOrigin.SCANNER)

        assertEquals(listOf(0L, 300L), rig.reopened.map { it.first })
        assertEquals(asked, rig.state.attempt)
        rig.pass(5.seconds)
        assertEquals(2, rig.reopened.size)
    }

    @Test
    fun aFinalFailureEndsInError() = recovery { rig ->
        val attempt = rig.start()
        rig.script += Attempt(failure = Final())

        rig.loseLink()
        rig.pass(60.seconds)

        assertEquals(attempt, assertIs<SabSessionState.Error>(rig.state).attempt)
        assertEquals(attempt, rig.controller.failure.value?.attempt)
        assertEquals(emptyList(), rig.abandoned)
        assertEquals(1, rig.reopened.size)
        assertEquals(1, rig.idles.size)
    }

    @Test
    fun gattAndAclTellOfTheSameLossOnlyOnce() {
        for (gattFirst in listOf(true, false)) recovery { rig ->
            rig.start()
            rig.script += silence
            val lost = rig.session
            val link = assertNotNull(rig.controller.activeLink)
            assertEquals(ActiveLink(RecoveryRig.MAC, 1), link)

            if (gattFirst) rig.loseLink(lost) else rig.controller.reportLinkLost(link)
            rig.pass(340.milliseconds)
            if (gattFirst) rig.controller.reportLinkLost(link) else rig.loseLink(lost)
            rig.pass(5.seconds)

            assertEquals(1, rig.trace.count { it == "close #1" })
            assertEquals(1, rig.reopened.size)
            assertEquals(1, rig.states.count { it is SabSessionState.Connecting && it.recovering })
        }
    }

    @Test
    fun aLateAclNoticeDoesNotCloseTheRecoveredSession() = recovery { rig ->
        rig.start()
        val link = assertNotNull(rig.controller.activeLink)
        rig.loseLink()
        assertEquals(ActiveLink(RecoveryRig.MAC, 2), rig.controller.activeLink)

        rig.controller.reportLinkLost(link)
        rig.pass(1.seconds)

        assertIs<SabSessionState.Connected>(rig.state)
        assertFalse(rig.session.isClosed)
    }

    @Test
    fun everyEndSaysWhoseItWasAndWhy() {
        fun ends(cause: SessionEndCause, sessionId: Long, body: suspend TestScope.(RecoveryRig) -> Unit) =
            recovery(reconnect = ReconnectPolicy.DEFAULT) { rig ->
                body(rig)
                assertEquals(listOf(SessionEnd(sessionId, RecoveryRig.MAC, cause)), rig.ends.take(1), cause.toString())
                // Told first: whoever hears of the end still sees the state before it.
                assertTrue(rig.stateAtEnd.first().let { it is SabSessionState.Connected || it is SabSessionState.Connecting }, cause.toString())
                assertEquals(1, rig.ends.size)
            }

        ends(SessionEndCause.REQUESTED, 1) { it.start(); it.disconnect() }
        ends(SessionEndCause.REQUESTED, 1) { it.script += Attempt(linkFailure = IllegalStateException()); it.start(); it.disconnect() }
        ends(SessionEndCause.REQUESTED, 2) { it.start(); it.script += silence; it.loseLink(); it.disconnect() }
        ends(SessionEndCause.LINK_LOST, 2) { it.start(); it.script += silence; it.loseLink(); it.pass(60.seconds) }
        ends(SessionEndCause.FAILED, 2) { it.start(); it.script += Attempt(failure = Final()); it.loseLink() }
        ends(SessionEndCause.REPLACED, 1) { it.start(); it.start(RecoveryRig.OTHER) }
        ends(SessionEndCause.REPLACED, 2) { it.start(); it.script += silence; it.loseLink(); it.start(RecoveryRig.OTHER) }
        ends(SessionEndCause.SHUTDOWN, 1) { it.start(); it.shutdown() }
        ends(SessionEndCause.SHUTDOWN, 2) { it.start(); it.script += silence; it.loseLink(); it.shutdown() }
        recovery(LinkRecoveryPolicy.NONE) { rig ->
            rig.start()
            rig.loseLink()
            assertEquals(listOf(SessionEnd(1, RecoveryRig.MAC, SessionEndCause.LINK_LOST)), rig.ends)
        }
    }

    @Test
    fun endsThatDoNotChangeTheStateAreStillTold() = recovery { rig ->
        repeat(2) { rig.script += Attempt(bond = { awaitCancellation() }) }

        rig.start()
        rig.disconnect()
        rig.start(RecoveryRig.OTHER)
        rig.disconnect()

        assertEquals(listOf<SabSessionState>(SabSessionState.Disconnected), rig.states)
        assertEquals(
            listOf(
                SessionEnd(1, RecoveryRig.MAC, SessionEndCause.REQUESTED),
                SessionEnd(2, RecoveryRig.OTHER, SessionEndCause.REQUESTED)
            ),
            rig.ends
        )
        // Nobody asked for anything here.
        rig.disconnect()
        assertEquals(2, rig.ends.size)
    }

    @Test
    fun aFailureWhilePairingDoesNotTakeTheNameOfTheOneBefore() = recovery { rig ->
        rig.script += Attempt(bond = { awaitCancellation() })
        rig.script += Attempt(bond = { Result.failure(IllegalStateException()) })

        rig.start()
        rig.disconnect()
        rig.start(RecoveryRig.OTHER)

        // As read by somebody who arrives when it is all over.
        assertEquals(
            listOf(
                SessionEnd(1, RecoveryRig.MAC, SessionEndCause.REQUESTED),
                SessionEnd(2, RecoveryRig.OTHER, SessionEndCause.FAILED)
            ),
            rig.controller.ends.replayCache
        )
    }

    @Test
    fun aFailureAfterConnectingIsNobodysOnScreen() = recovery { rig ->
        rig.start(origin = SessionOrigin.SCANNER)
        rig.script += Attempt(failure = Final())
        rig.loseLink()
        assertEquals(true, rig.controller.failure.value?.afterConnected)

        rig.script += Attempt(failure = Final())
        rig.start(origin = SessionOrigin.SCANNER)
        assertEquals(false, rig.controller.failure.value?.afterConnected)
    }

    @Test
    fun aFailureOfWhoeverJoinedIsTheirs() = recovery { rig ->
        rig.start()
        rig.script += Attempt(link = 5.seconds, failure = Final())
        rig.loseLink()

        val asked = rig.start(origin = SessionOrigin.SCANNER)
        rig.pass(5.seconds)

        val failure = assertNotNull(rig.controller.failure.value)
        assertEquals(asked, failure.attempt)
        assertEquals(SessionOrigin.SCANNER, failure.origin)
        assertFalse(failure.afterConnected)
    }

    @Test
    fun aLinkLostBehindADisconnectChangesNothing() = recovery { rig ->
        rig.start()
        rig.controller.submit(SessionCommand.Disconnect(SessionOrigin.DASHBOARD, 2))

        rig.loseLink()

        assertEquals(SabSessionState.Disconnected, rig.state)
        assertTrue(rig.states.none { it is SabSessionState.Connecting && it.recovering })
    }

    @Test
    fun losingTheLinkDuringTheFarewellIsNotRecovered() = recovery { rig ->
        rig.start()
        rig.session.onClose("farewell") { delay(100.milliseconds) }
        rig.disconnect()

        rig.loseLink()
        rig.pass(5.seconds)

        assertEquals(SabSessionState.Disconnected, rig.state)
        assertEquals(emptyList(), rig.reopened)
        assertTrue(rig.states.none { it is SabSessionState.Connecting && it.recovering })
    }

    @Test
    fun anUnstableLinkSpendsTheFirstWindow() = recovery { rig ->
        rig.start()

        repeat(30) {
            if (rig.state is SabSessionState.Connected) rig.loseLink()
            rig.pass(5.seconds)
        }

        assertEquals(List(12) { it * 5_000L }, rig.reopened.map { it.first })
        assertEquals(SabSessionState.Disconnected, rig.state)
    }

    @Test
    fun aStableLinkEarnsANewWindow() = recovery { rig ->
        rig.start()
        rig.loseLink()
        rig.pass(11.seconds)

        rig.loseLink()

        assertEquals(listOf(0L to 60.seconds, 11_000L to 60.seconds), rig.reopened)
    }

    @Test
    fun theMotorcycleComingBackBringsTheAttemptForward() = recovery { rig ->
        rig.start()
        rig.script += Attempt(linkFailure = IllegalStateException())
        rig.script += silence
        rig.loseLink()
        rig.pass(300.milliseconds)

        assertTrue(rig.controller.reportLinkPresent(RecoveryRig.MAC.lowercase()))

        assertEquals(listOf(0L, 300L), rig.reopened.map { it.first })
        // With the attempt under way there is nothing to bring forward, and it is still being taken care of.
        assertTrue(rig.controller.reportLinkPresent(RecoveryRig.MAC))
        assertEquals(2, rig.reopened.size)
    }

    @Test
    fun nobodyIsRecoveringOnceItIsOver() = recovery { rig ->
        suspend fun assertNobody() {
            assertFalse(rig.controller.isRecovering(RecoveryRig.MAC))
            assertFalse(rig.controller.reportLinkPresent(RecoveryRig.MAC))
        }
        rig.start()
        assertNobody()
        rig.script += Attempt(link = 4.seconds)
        rig.loseLink()
        assertTrue(rig.controller.isRecovering(RecoveryRig.MAC.lowercase()))
        assertFalse(rig.controller.isRecovering(RecoveryRig.OTHER))
        assertFalse(rig.controller.reportLinkPresent(RecoveryRig.OTHER))
        rig.pass(4.seconds)
        assertNobody()

        rig.script += silence
        rig.loseLink()
        rig.disconnect()
        assertNobody()
    }

    @Test
    fun aLoopThatDoesNotAnswerIsANo() = recovery { rig ->
        rig.start()
        rig.session.onClose("slow") { delay(3.seconds) }
        rig.loseLink()

        assertFalse(rig.controller.reportLinkPresent(RecoveryRig.MAC))

        assertEquals(2_000L, rig.now)
    }

    @Test
    fun shutdownEndsTheRecovery() = recovery { rig ->
        rig.start()
        rig.script += silence
        rig.loseLink()

        rig.shutdown()

        assertEquals(SabSessionState.Disconnected, rig.state)
        assertTrue(rig.sessions.all { it.isClosed })
        assertFalse(rig.controller.reportLinkPresent(RecoveryRig.MAC))
    }

    private class Final : IllegalStateException(), FinalSessionFailure
}
