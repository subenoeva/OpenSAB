package com.opensab.cluster

import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallManager
import com.opensab.sab.session.InterruptionOutcome.ENDED
import com.opensab.sab.session.InterruptionOutcome.GRACE_EXPIRED
import com.opensab.sab.session.InterruptionOutcome.RESTORED
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.expectRecoveryForTest
import com.opensab.sab.session.markRecoveryForTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CallParticipantTest {

    private val asked = mutableListOf<String>()
    private val participant = CallParticipant(object : CallManager {
        override val activeCall = MutableStateFlow<CallInfo?>(null)
        override fun start(scope: CoroutineScope) {
            asked += "start"
        }
        override fun stop() {
            asked += "stop"
        }
        override fun detach() {
            asked += "detach"
        }
        override fun resume(scope: CoroutineScope) {
            asked += "resume"
        }
    })

    private fun TestScope.open(recovering: Boolean = false): SabSession = SabSession(
        id = 1,
        macAddress = "AA:BB:CC:DD:EE:FF",
        origin = SessionOrigin.RECEIVER,
        parent = backgroundScope.coroutineContext,
        stallThreshold = null,
        onCloseRequested = { _, _ -> }
    ).also {
        if (recovering) it.markRecoveryForTest()
        participant.onSessionStarted(it)
    }

    private fun lose(session: SabSession) {
        session.expectRecoveryForTest()
        participant.onSessionClosing(session)
    }

    @Test
    fun aLostLinkKeepsTheCalls() = runTest {
        lose(open())
        open(recovering = true)
        participant.onInterruption(RESTORED)

        assertEquals(listOf("start", "detach", "resume"), asked)
    }

    @Test
    fun anOrdinaryCloseStops() = runTest {
        participant.onSessionClosing(open())

        assertEquals(listOf("start", "stop"), asked)
    }

    @Test
    fun anOrdinarySessionStarts() = runTest {
        lose(open())
        open()

        assertEquals(listOf("start", "detach", "start"), asked)
    }

    @Test
    fun aRecoveryWithNothingLeftToTakeUpStarts() = runTest {
        open(recovering = true)

        assertEquals(listOf("start"), asked)
    }

    @Test
    fun theEndOfTheRecoveryStopsOnce() = runTest {
        participant.onInterruption(ENDED)
        lose(open())
        participant.onInterruption(GRACE_EXPIRED)
        assertEquals(listOf("start", "detach"), asked)

        participant.onInterruption(ENDED)
        participant.onInterruption(ENDED)
        assertEquals(listOf("start", "detach", "stop"), asked)
    }

    @Test
    fun aSecondCutKeepsThemToo() = runTest {
        lose(open())
        lose(open(recovering = true))
        open(recovering = true)

        assertEquals(listOf("start", "detach", "resume", "detach", "resume"), asked)
    }
}
