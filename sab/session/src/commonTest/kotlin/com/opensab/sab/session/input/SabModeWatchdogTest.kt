package com.opensab.sab.session.input

import com.opensab.sab.protocol.input.DashboardMode
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SabModeWatchdogTest {

    @Test
    fun shouldReportWhenModeStaysInHuModeAfterTheTimeout() = runTest {
        val mode = MutableStateFlow(DashboardMode.HU_MODE)
        var reports = 0

        val job = SabModeWatchdog(timeout = 10.seconds)
            .start(mode.asStateFlow(), backgroundScope) { reports++ }

        advanceTimeBy(9.seconds)
        runCurrent()
        assertEquals(0, reports, "Must not report before the timeout elapses")

        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(1, reports, "Must report exactly once once the timeout elapsed")

        job.cancel()
    }

    @Test
    fun shouldStaySilentWhenClusterGrantsSabModeBeforeTheTimeout() = runTest {
        val mode = MutableStateFlow(DashboardMode.HU_MODE)
        var reports = 0

        val job = SabModeWatchdog(timeout = 10.seconds)
            .start(mode.asStateFlow(), backgroundScope) { reports++ }

        advanceTimeBy(3.seconds)
        mode.value = DashboardMode.SAB_MODE
        advanceTimeBy(20.seconds)
        runCurrent()

        assertEquals(0, reports, "A granted handover must silence the watchdog")

        job.cancel()
    }

    /** The question is whether the cluster granted, not where the mode happens to sit at the deadline. */
    @Test
    fun shouldStaySilentWhenTheRiderGoesBackToHuModeAfterAGrant() = runTest {
        val mode = MutableStateFlow(DashboardMode.HU_MODE)
        var reports = 0

        val job = SabModeWatchdog(timeout = 10.seconds)
            .start(mode.asStateFlow(), backgroundScope) { reports++ }

        advanceTimeBy(1.seconds)
        mode.value = DashboardMode.SAB_MODE
        advanceTimeBy(1.seconds)
        mode.value = DashboardMode.HU_MODE
        advanceTimeBy(20.seconds)
        runCurrent()

        assertEquals(0, reports, "A grant seen during the wait is a grant, whatever the mode is afterwards")

        job.cancel()
    }

    /** Read at each start: a change applies to the next request, never to a wait already running. */
    @Test
    fun shouldReadTheTimeoutAtEachStart() = runTest {
        val mode = MutableStateFlow(DashboardMode.HU_MODE)
        var chosen = 10.seconds
        var reads = 0
        var reports = 0
        val watchdog = SabModeWatchdog(timeout = { reads++; chosen })

        val first = watchdog.start(mode.asStateFlow(), backgroundScope) { reports++ }
        runCurrent()
        chosen = 20.seconds
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(1, reports, "A wait already running keeps the timeout it started with")

        val second = watchdog.start(mode.asStateFlow(), backgroundScope) { reports++ }
        advanceTimeBy(19.seconds)
        runCurrent()
        assertEquals(1, reports, "The next request waits the new timeout")
        advanceTimeBy(2.seconds)
        runCurrent()
        assertEquals(2, reports)
        assertEquals(2, reads)

        first.cancel()
        second.cancel()
    }

    private val mode = MutableStateFlow(DashboardMode.HU_MODE)
    private val verdicts = mutableListOf<Long>()

    private fun TestScope.watch(patience: Duration, opening: Job, hasGranted: () -> Boolean = { false }): Job =
        SabModeWatchdog(patience).start(mode, backgroundScope, opening, hasGranted) { verdicts += currentTime }

    @Test
    fun theVerdictWaitsForTheOpeningToEnd() = runTest {
        watch(6.seconds, opening = backgroundScope.launch { delay(10.seconds) })

        advanceTimeBy(9_999.milliseconds)
        runCurrent()
        assertEquals(emptyList(), verdicts)
        advanceTimeBy(60.seconds)
        assertEquals(listOf(10_000L), verdicts)
    }

    @Test
    fun aLongerPatienceIsNotShortened() = runTest {
        watch(30.seconds, opening = backgroundScope.launch { delay(10.seconds) })

        advanceTimeBy(60.seconds)
        assertEquals(listOf(30_000L), verdicts)
    }

    @Test
    fun aGrantInTheSecondWindowSettlesIt() = runTest {
        for (patience in listOf(6.seconds, 10.seconds)) {
            mode.value = DashboardMode.HU_MODE
            watch(patience, opening = backgroundScope.launch { delay(10.seconds) })
            advanceTimeBy(9.seconds)
            mode.value = DashboardMode.SAB_MODE
            advanceTimeBy(60.seconds)
            assertEquals(emptyList(), verdicts, "$patience")
        }
    }

    @Test
    fun aGrantUndoneBeforeTheVerdictStillCounts() = runTest {
        watch(6.seconds, opening = backgroundScope.launch { delay(10.seconds) })

        advanceTimeBy(7.seconds)
        mode.value = DashboardMode.SAB_MODE
        advanceTimeBy(1.seconds)
        mode.value = DashboardMode.HU_MODE
        advanceTimeBy(60.seconds)
        assertEquals(emptyList(), verdicts)
    }

    /** The mode is state: only the dispatcher remembers a grant that was gone at once. */
    @Test
    fun aGrantTheModeNeverShowedStillCounts() = runTest {
        watch(6.seconds, opening = backgroundScope.launch { delay(10.seconds) }, hasGranted = { true })

        advanceTimeBy(60.seconds)
        assertEquals(emptyList(), verdicts)
    }

    @Test
    fun nothingIsLeftWaitingOnceItIsSettled() = runTest {
        val overdue = watch(6.seconds, opening = backgroundScope.launch { delay(10.seconds) })
        advanceTimeBy(10.seconds)
        runCurrent()
        assertEquals(listOf(10_000L), verdicts)
        assertTrue(overdue.isCompleted)
        assertTrue(overdue.children.none())

        val opening = CompletableDeferred<Unit>()
        val granted = watch(6.seconds, opening)
        advanceTimeBy(8.seconds)
        mode.value = DashboardMode.SAB_MODE
        runCurrent()
        assertTrue(granted.isCompleted)
        assertTrue(granted.children.none())
        assertTrue(opening.isActive)
        assertEquals(1, verdicts.size)
    }

    @Test
    fun cancellingItLeavesTheOpeningAlone() = runTest {
        val opening = CompletableDeferred<Unit>()
        val watchdog = watch(6.seconds, opening)
        advanceTimeBy(8.seconds)
        watchdog.cancel()
        runCurrent()

        assertTrue(opening.isActive)
        opening.complete(Unit)
        advanceTimeBy(60.seconds)
        assertEquals(emptyList(), verdicts)
    }
}
