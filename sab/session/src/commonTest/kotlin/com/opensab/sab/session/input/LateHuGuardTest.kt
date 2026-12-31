package com.opensab.sab.session.input

import com.opensab.sab.protocol.input.DashboardMode.HU_MODE
import com.opensab.sab.protocol.input.DashboardMode.SAB_MODE
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class LateHuGuardTest {
    private val time = TestTimeSource()
    private val guard = LateHuGuard(time)

    @Test
    fun aLateHuRightAfterTheGrantIsSwallowed() {
        assertFalse(guard.swallows(SAB_MODE))
        time += 200.milliseconds
        assertTrue(guard.swallows(HU_MODE))
    }

    @Test
    fun onlyTheFirstOneIsSwallowed() {
        guard.swallows(SAB_MODE)
        assertTrue(guard.swallows(HU_MODE))
        assertFalse(guard.swallows(HU_MODE))
    }

    @Test
    fun aRealReturnToTheClusterIsObeyed() {
        guard.swallows(SAB_MODE)
        time += 3.seconds
        assertFalse(guard.swallows(HU_MODE))
    }

    @Test
    fun theHuPushedOnSubscriptionDoesNotSpendIt() {
        assertFalse(guard.swallows(HU_MODE))
        guard.swallows(SAB_MODE)
        time += 200.milliseconds
        assertTrue(guard.swallows(HU_MODE))
    }

    @Test
    fun itExpiresFiveSecondsAfterArming() {
        time += 4_900.milliseconds
        guard.swallows(SAB_MODE)
        time += 200.milliseconds
        assertFalse(guard.swallows(HU_MODE))
    }

    @Test
    fun aSecondGrantDoesNotExtendTheFirst() {
        guard.swallows(SAB_MODE)
        time += 1_100.milliseconds
        guard.swallows(SAB_MODE)
        time += 200.milliseconds
        assertFalse(guard.swallows(HU_MODE))
    }
}
