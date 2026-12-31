package com.opensab.sab.session

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The START of a process that has just begun asks for nothing once somebody has given an order in it. */
class StartIfFirstTest {

    private val a = RecoveryRig.MAC
    private val b = RecoveryRig.OTHER

    private fun first(
        reconnect: ReconnectPolicy = ReconnectPolicy.NONE,
        body: suspend TestScope.(RecoveryRig) -> Unit
    ) = runTest {
        val rig = RecoveryRig(this, reconnect = reconnect)
        try {
            body(rig)
        } finally {
            rig.shutdown()
        }
    }

    private val pairing get() = Attempt(bond = { awaitCancellation() })
    private val RecoveryRig.bonds get() = trace.count { it == "bond" }

    @Test
    fun itDoesNotReplaceASessionThatIsStillPairing() = first { rig ->
        rig.script += pairing
        rig.start(a)

        rig.startIfFirst(b)

        assertEquals(1, rig.bonds)
        assertTrue(rig.ends.isEmpty())
    }

    @Test
    fun itDoesNotReplaceOneBeingPrepared() = first { rig ->
        rig.preparations += {
            try {
                awaitCancellation()
            } finally {
                rig.lifetime += "cancelled"
            }
        }
        rig.start(a)

        rig.startIfFirst(b)

        assertEquals(listOf("bond", "prepare"), rig.lifetime)
    }

    @Test
    fun itDoesNotDisturbARetryOrARecovery() {
        first(ReconnectPolicy.DEFAULT) { rig ->
            rig.script += Attempt(linkFailure = IllegalStateException())
            val attempt = rig.start(a)
            for (mac in listOf(a, b)) {
                rig.startIfFirst(mac)
                val waiting = assertIs<SabSessionState.Connecting>(rig.state)
                assertEquals(ConnectionStep.WAITING_TO_RETRY, waiting.step)
                assertEquals(attempt, waiting.attempt)
                assertEquals(1, rig.bonds)
            }
            rig.pass(2.seconds)
            assertEquals(2, rig.bonds, "the retry keeps its time")
        }
        first { rig ->
            val attempt = rig.start(a)
            rig.script += Attempt(link = null)
            rig.loseLink()
            for (mac in listOf(a, b)) {
                rig.startIfFirst(mac)
                val recovering = assertIs<SabSessionState.Connecting>(rig.state)
                assertTrue(recovering.recovering)
                assertEquals(attempt, recovering.attempt)
                assertEquals(1, rig.reopened.size)
                assertTrue(rig.cancelledLinks.isEmpty())
            }
        }
    }

    @Test
    fun theRidersStartWinsOverIt() = first { rig ->
        rig.script += pairing
        rig.startIfFirst(b)

        rig.start(a, SessionOrigin.SCANNER)

        assertEquals(a, assertIs<SabSessionState.Connected>(rig.state).vehicle.macAddress)
    }

    @Test
    fun withNothingLiveItOpensASession() = first { rig ->
        rig.startIfFirst(a)

        assertIs<SabSessionState.Connected>(rig.state)
        assertEquals(SessionOrigin.RECEIVER, rig.session.origin)
    }

    @Test
    fun aLateProbeDoesNotUndoADisconnect() {
        for (mac in listOf(a, b)) for (attempt in listOf(Attempt(), pairing)) first { rig ->
            rig.script += attempt
            rig.start(a)
            rig.disconnect()

            val startId = rig.startIfFirst(mac)

            assertEquals(1, rig.bonds)
            assertEquals(SabSessionState.Disconnected, rig.state)
            assertEquals(startId, rig.idles.last())
        }
    }

    @Test
    fun aLateProbeDoesNotFollowAFailure() = first { rig ->
        rig.script += Attempt(linkFailure = IllegalStateException())
        rig.start(a)

        rig.startIfFirst(a)

        assertIs<SabSessionState.Error>(rig.state)
        assertNotNull(rig.controller.failure.value)
        assertEquals(1, rig.bonds)
    }

    @Test
    fun aDisconnectAloneAlsoCounts() = first { rig ->
        rig.disconnect()

        rig.startIfFirst(a)

        assertEquals(0, rig.bonds)
        assertEquals(SabSessionState.Disconnected, rig.state)
    }

    @Test
    fun givingUpOnARecoveryAlsoCounts() = first { rig ->
        rig.stopRecovering(SessionAttemptId.next())

        rig.startIfFirst(a)

        assertEquals(0, rig.bonds)
    }

    @Test
    fun beingDroppedLeavesTheServiceAbleToStop() = first { rig ->
        rig.start(a)
        val startId = rig.startIfFirst(b)
        assertTrue(rig.idles.isEmpty())

        rig.session.requestClose(CloseReason.DISCONNECT)
        rig.pass(1.seconds)

        assertEquals(listOf(startId), rig.idles)
    }
}
