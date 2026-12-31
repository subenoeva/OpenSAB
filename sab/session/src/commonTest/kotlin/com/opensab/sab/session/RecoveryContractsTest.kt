package com.opensab.sab.session

import com.opensab.sab.session.projection.SharedControlPointTest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds

/** Whoever knows nothing about recovering a link behaves as it always did. */
class RecoveryContractsTest {

    @Test
    fun anOpenerThatOnlyKnowsHowToOpenReopensTheSameWay() = runTest {
        val transport = SharedControlPointTest.FakeControlPoint()
        val asked = mutableListOf<String>()

        val reopened = LinkOpener { mac -> asked += mac; Result.success(transport) }.reopen(MAC, 5.seconds) {}

        assertSame(transport, reopened.getOrThrow())
        assertEquals(listOf(MAC), asked)
    }

    @Test
    fun sessionsWithoutRecoverySayNo() = runTest {
        val sessions = object : SabSessions {
            override val state: StateFlow<SabSessionState> = MutableStateFlow(SabSessionState.Disconnected)
        }

        assertFalse(sessions.isRecovering(MAC))
        assertFalse(sessions.reportLinkPresent(MAC))
        assertNull(sessions.activeLink)
        assertEquals(emptyList(), sessions.ends.replayCache)
        sessions.reportLinkLost(ActiveLink(MAC, 1))
    }

    @Test
    fun anActiveLinkDoesNotPrintTheAddress() {
        for (printed in listOf(ActiveLink(MAC, 3).toString(), SessionEnd(3, MAC, SessionEndCause.REQUESTED).toString())) {
            assertFalse(MAC in printed, printed)
        }
    }

    private companion object {
        const val MAC = "02:00:00:00:00:AB"
    }
}
