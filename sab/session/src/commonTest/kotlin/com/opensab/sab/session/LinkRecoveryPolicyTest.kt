package com.opensab.sab.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class LinkRecoveryPolicyTest {
    @Test
    fun noneNeverRecovers() {
        assertFalse(LinkRecoveryPolicy.NONE.enabled)
    }

    @Test
    fun androidWaitsAMinuteAndHoldsSideEffectsTenSeconds() {
        assertEquals(LinkRecoveryPolicy(60.seconds, 10.seconds, 1.seconds, 10.seconds), LinkRecoveryPolicy.ANDROID)
        assertTrue(LinkRecoveryPolicy.ANDROID.enabled)
    }

    @Test
    fun anOrdinaryConnectionIsNotARecovery() {
        assertFalse(SabSessionState.Connecting(ConnectionStep.NEGOTIATING_MTU).recovering)
    }
}
