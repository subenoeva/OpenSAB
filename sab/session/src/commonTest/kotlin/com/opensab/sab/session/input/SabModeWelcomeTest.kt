package com.opensab.sab.session.input

import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.session.projection.ProjectionRejectedException
import com.opensab.sab.session.projection.ProjectionTimeoutException
import com.opensab.sab.session.projection.UnsupportedByClusterException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SabModeWelcomeTest {

    private val mode = MutableStateFlow(DashboardMode.HU_MODE)
    private val notifications = MutableSharedFlow<DashboardMode>(extraBufferCapacity = 64)
    private val retry = SabModeRetry()

    /** What went out and when, in virtual milliseconds. */
    private val written = mutableListOf<Pair<String, Long>>()
    private val assumedAt = mutableListOf<Long>()

    private fun notify(notified: DashboardMode) {
        mode.value = notified
        notifications.tryEmit(notified)
    }

    private suspend fun TestScope.open(
        fallbacks: SabModeFallbacks,
        scope: CoroutineScope = backgroundScope,
        greets: Boolean = true,
        hasGranted: () -> Boolean = { false },
        duringWelcome: suspend () -> Unit = {},
        duringRequest: () -> Unit = {}
    ): Job = retry.requestUntilGranted(
        mode = mode,
        modeNotifications = notifications,
        scope = scope,
        fallbacks = fallbacks,
        request = {
            written += REQUEST to currentTime
            duringRequest()
        },
        hasGranted = hasGranted,
        welcome = if (!greets) null else suspend {
            written += WELCOME to currentTime
            duringWelcome()
        },
        assumeGranted = { assumedAt += currentTime }
    )

    private fun TestScope.expect(vararg expected: Pair<String, Int>) {
        runCurrent()
        assertEquals(expected.map { (frame, millis) -> frame to millis.toLong() }, written.toList())
    }

    @Test
    fun offNeverGreets() = runTest {
        open(SabModeFallbacks(projectWithoutGrant = true))

        advanceTimeBy(120.seconds)
        expect(REQUEST to 0, REQUEST to 5_000)
        assertEquals(listOf(5_000L), assumedAt)
    }

    @Test
    fun onTimeoutGreetsOnceBeforeTheSecondRequest() = runTest {
        open(ON_TIMEOUT)

        advanceTimeBy(4_999.milliseconds)
        expect(REQUEST to 0)
        advanceTimeBy(1.milliseconds)
        expect(REQUEST to 0, WELCOME to 5_000, REQUEST to 5_000)
        advanceTimeBy(120.seconds)
        expect(REQUEST to 0, WELCOME to 5_000, REQUEST to 5_000)
        assertEquals(emptyList(), assumedAt)
    }

    @Test
    fun aGrantInsideTheFirstWindowGreetsNobody() {
        for (grantedAt in listOf(800, 4_900)) {
            written.clear()
            mode.value = DashboardMode.HU_MODE
            runTest {
                open(ON_TIMEOUT)
                advanceTimeBy(grantedAt.milliseconds)
                notify(DashboardMode.SAB_MODE)
                advanceTimeBy(120.seconds)
                expect(REQUEST to 0)
            }
        }
    }

    @Test
    fun beforeRequestGreetsBeforeEachRequest() = runTest {
        open(BEFORE_REQUEST)

        expect(WELCOME to 0, REQUEST to 0)
        advanceTimeBy(120.seconds)
        expect(WELCOME to 0, REQUEST to 0, WELCOME to 5_000, REQUEST to 5_000)
    }

    @Test
    fun beforeRequestAlsoGreetsBeforeEachRetryOnHuMode() = runTest {
        open(BEFORE_REQUEST.copy(rerequestOnHuMode = true))

        advanceTimeBy(1.seconds)
        notify(DashboardMode.HU_MODE)
        advanceTimeBy(1_500.milliseconds)
        notify(DashboardMode.HU_MODE)
        advanceTimeBy(120.seconds)
        expect(
            WELCOME to 0, REQUEST to 0,
            WELCOME to 1_000, REQUEST to 1_000,
            WELCOME to 2_500, REQUEST to 2_500,
            WELCOME to 5_000, REQUEST to 5_000
        )
    }

    @Test
    fun aClusterThatEchoesHuModeIsGreetedAsOftenAsItIsAsked() = runTest {
        open(BEFORE_REQUEST.copy(rerequestOnHuMode = true), duringRequest = { notify(DashboardMode.HU_MODE) })

        advanceTimeBy(120.seconds)
        val pairs = listOf(0, 0, 1_000, 2_000, 3_000, 4_000, 5_000).flatMap { listOf(WELCOME to it, REQUEST to it) }
        expect(*pairs.toTypedArray())
    }

    @Test
    fun onTimeoutDoesNotGreetTheRetriesOnHuMode() = runTest {
        open(ON_TIMEOUT.copy(rerequestOnHuMode = true))

        advanceTimeBy(1.seconds)
        notify(DashboardMode.HU_MODE)
        advanceTimeBy(120.seconds)
        expect(REQUEST to 0, REQUEST to 1_000, WELCOME to 5_000, REQUEST to 5_000)
    }

    @Test
    fun aGrantDuringTheWelcomeOfARetrySparesThatRequest() = runTest {
        val receipt = CompletableDeferred<Unit>()
        open(BEFORE_REQUEST.copy(rerequestOnHuMode = true), duringWelcome = { if (currentTime > 0) receipt.await() })

        advanceTimeBy(1.seconds)
        notify(DashboardMode.HU_MODE)
        advanceTimeBy(500.milliseconds)
        notify(DashboardMode.SAB_MODE)
        runCurrent()
        receipt.complete(Unit)
        advanceTimeBy(120.seconds)
        expect(WELCOME to 0, REQUEST to 0, WELCOME to 1_000)
    }

    /** The dispatcher and the mode know first: the HU_MODE before the grant can still be on its way here. */
    @Test
    fun aGrantThatOvertakesTheHuModeBeforeItIsNotGreeted() = runTest {
        var hasGranted = false
        val window = open(BEFORE_REQUEST.copy(rerequestOnHuMode = true), hasGranted = { hasGranted })

        advanceTimeBy(1.seconds)
        notifications.tryEmit(DashboardMode.HU_MODE)
        mode.value = DashboardMode.SAB_MODE
        hasGranted = true
        expect(WELCOME to 0, REQUEST to 0)
        assertTrue(window.isCompleted)

        notifications.tryEmit(DashboardMode.SAB_MODE)
        notify(DashboardMode.HU_MODE)
        advanceTimeBy(120.seconds)
        expect(WELCOME to 0, REQUEST to 0)
    }

    /** Only [SabModeRetry]'s caller remembers a grant that the mode no longer shows. */
    @Test
    fun aGrantUndoneAtOnceIsNotGreetedForItsHuMode() = runTest {
        for (policy in listOf(BEFORE_REQUEST, SabModeFallbacks())) {
            written.clear()
            var hasGranted = false
            val opened = currentTime
            val window = open(policy.copy(rerequestOnHuMode = true), hasGranted = { hasGranted })
            val opening = written.toList()

            advanceTimeBy(1.seconds)
            mode.value = DashboardMode.SAB_MODE
            mode.value = DashboardMode.HU_MODE
            hasGranted = true
            notifications.tryEmit(DashboardMode.HU_MODE)
            runCurrent()
            assertTrue(window.isCompleted, "$policy")
            assertEquals(opened + 1_000, currentTime)

            advanceTimeBy(120.seconds)
            assertEquals(opening, written.toList(), "$policy")
        }
    }

    /** Nothing is left to wait for, so the window does not last until the timeout. */
    @Test
    fun aGrantDuringTheWelcomeOfARetryEndsTheWindow() = runTest {
        var hasGranted = false
        val window = open(
            BEFORE_REQUEST.copy(rerequestOnHuMode = true),
            hasGranted = { hasGranted },
            duringWelcome = { if (currentTime > 0) hasGranted = true }
        )

        advanceTimeBy(1.seconds)
        notifications.tryEmit(DashboardMode.HU_MODE)
        expect(WELCOME to 0, REQUEST to 0, WELCOME to 1_000)
        assertTrue(window.isCompleted)
    }

    @Test
    fun aWelcomeThatFailsDoesNotStopTheRequest() {
        val failures = listOf(
            ProjectionRejectedException(status = 0x0C), UnsupportedByClusterException(), ProjectionTimeoutException("mute")
        )
        for (failure in failures) for (policy in listOf(ON_TIMEOUT, BEFORE_REQUEST)) {
            written.clear()
            runTest {
                open(policy, duringWelcome = { throw failure })
                advanceTimeBy(120.seconds)
                runCurrent()
                assertEquals(listOf(0L, 5_000L), written.filter { it.first == REQUEST }.map { it.second }, "$policy, $failure")
            }
        }
    }

    @Test
    fun aGrantDuringTheWelcomeSparesTheRequest() = runTest {
        open(ON_TIMEOUT, duringWelcome = {
            notify(DashboardMode.SAB_MODE)
            letItBeHeard()
        })
        advanceTimeBy(120.seconds)
        expect(REQUEST to 0, WELCOME to 5_000)
    }

    @Test
    fun aGrantDuringTheVeryFirstWelcomeSparesEveryRequest() = runTest {
        open(BEFORE_REQUEST, duringWelcome = {
            notify(DashboardMode.SAB_MODE)
            letItBeHeard()
        })
        advanceTimeBy(120.seconds)
        expect(WELCOME to 0)
    }

    @Test
    fun aGrantAlreadyUndoneAlsoCounts() {
        for (policy in listOf(ON_TIMEOUT, BEFORE_REQUEST)) {
            written.clear()
            runTest {
                open(policy.copy(projectWithoutGrant = true), duringWelcome = {
                    notify(DashboardMode.SAB_MODE)
                    notify(DashboardMode.HU_MODE)
                    letItBeHeard()
                })
                advanceTimeBy(120.seconds)
                if (policy == ON_TIMEOUT) expect(REQUEST to 0, WELCOME to 5_000) else expect(WELCOME to 0)
                assertEquals(emptyList(), assumedAt)
            }
        }
    }

    @Test
    fun aSessionAlreadyGrantedIsNotGreeted() = runTest {
        mode.value = DashboardMode.SAB_MODE
        open(BEFORE_REQUEST)

        advanceTimeBy(120.seconds)
        expect(REQUEST to 0)
    }

    @Test
    fun withAWelcomeTheAssumedGrantWaitsForTheSecondWindow() {
        runTest {
            open(ON_TIMEOUT.copy(projectWithoutGrant = true))
            advanceTimeBy(9_999.milliseconds)
            runCurrent()
            assertEquals(emptyList(), assumedAt)
            advanceTimeBy(120.seconds)
            assertEquals(listOf(10_000L), assumedAt)
        }
        assumedAt.clear()
        runTest {
            open(ON_TIMEOUT.copy(projectWithoutGrant = true))
            advanceTimeBy(9.seconds)
            notify(DashboardMode.SAB_MODE)
            notify(DashboardMode.HU_MODE)
            advanceTimeBy(120.seconds)
            assertEquals(emptyList(), assumedAt)
        }
    }

    @Test
    fun theSecondWindowDoesNotAnswerHuMode() = runTest {
        open(ON_TIMEOUT.copy(rerequestOnHuMode = true))

        advanceTimeBy(6.seconds)
        notify(DashboardMode.HU_MODE)
        advanceTimeBy(120.seconds)
        expect(REQUEST to 0, WELCOME to 5_000, REQUEST to 5_000)
    }

    @Test
    fun noWelcomeToSendBehavesLikeOff() = runTest {
        open(ON_TIMEOUT.copy(projectWithoutGrant = true), greets = false)

        advanceTimeBy(120.seconds)
        expect(REQUEST to 0, REQUEST to 5_000)
        assertEquals(listOf(5_000L), assumedAt)
    }

    @Test
    fun theWindowIsOpenUntilTheLastWait() {
        for ((fallbacks, closesAt) in listOf(ON_TIMEOUT to 10_000L, SabModeFallbacks() to 5_000L)) runTest {
            val seen = mutableListOf<Pair<Boolean, Long>>()
            backgroundScope.launch { retry.windowOpen.collect { seen += it to currentTime } }
            runCurrent()
            backgroundScope.launch { open(fallbacks) }
            advanceTimeBy(120.seconds)
            assertEquals(listOf(false to 0L, true to 0L, false to closesAt), seen)
        }
    }

    @Test
    fun cancellingTheCallerIsNotAFailedWelcome() = runTest {
        val session = CoroutineScope(backgroundScope.coroutineContext + Job())
        val window = open(ON_TIMEOUT, scope = session, duringWelcome = { awaitCancellation() })
        advanceTimeBy(6.seconds)
        session.cancel()
        window.join()
        assertTrue(window.isCancelled)
        expect(REQUEST to 0, WELCOME to 5_000)
        assertEquals(false, retry.isWindowOpen)

        written.clear()
        var ended: Throwable? = null
        val opening = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                open(BEFORE_REQUEST, duringWelcome = { awaitCancellation() })
            } catch (failure: Throwable) {
                ended = failure
                throw failure
            }
        }
        opening.cancelAndJoin()
        assertIs<CancellationException>(ended)
        assertEquals(listOf(WELCOME), written.map { it.first })
        assertEquals(false, retry.isWindowOpen)
    }

    /** Lets whoever listens to the notifications hear what has just been said. */
    private suspend fun letItBeHeard() = delay(1)

    private companion object {
        const val WELCOME = "01"
        const val REQUEST = "0A"
        val ON_TIMEOUT = SabModeFallbacks(welcome = WelcomePolicy.ON_TIMEOUT)
        val BEFORE_REQUEST = SabModeFallbacks(welcome = WelcomePolicy.BEFORE_REQUEST)
    }
}
