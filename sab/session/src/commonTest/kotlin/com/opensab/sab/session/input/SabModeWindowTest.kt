package com.opensab.sab.session.input

import com.opensab.sab.protocol.input.DashboardMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class SabModeWindowTest {

    private val retry = SabModeRetry()
    private val mode = MutableStateFlow(DashboardMode.HU_MODE)
    private val seen = mutableListOf<Boolean>()

    private suspend fun TestScope.open(request: suspend () -> Unit) = retry.requestUntilGranted(
        mode = mode,
        modeNotifications = emptyFlow(),
        scope = backgroundScope,
        fallbacks = SabModeFallbacks(),
        request = request,
        assumeGranted = {}
    )

    private fun TestScope.watch() {
        backgroundScope.launch { retry.windowOpen.collect { seen += it } }
        runCurrent()
    }

    private fun TestScope.expect(vararg windows: Boolean) {
        runCurrent()
        assertEquals(windows.toList(), seen)
        assertEquals(windows.last(), retry.isWindowOpen)
    }

    @Test
    fun theWindowIsOpenFromTheFirstRequestToTheGrantOrTheTimeout() = runTest {
        watch()
        expect(false)

        val written = CompletableDeferred<Unit>()
        backgroundScope.launch { open { written.await() } }
        expect(false, true)
        written.complete(Unit)
        advanceTimeBy(4.seconds)
        expect(false, true)
        mode.value = DashboardMode.SAB_MODE
        expect(false, true, false)

        mode.value = DashboardMode.HU_MODE
        open {}
        advanceTimeBy(4_999.milliseconds)
        expect(false, true, false, true)
        advanceTimeBy(1.milliseconds)
        expect(false, true, false, true, false)
    }

    @Test
    fun aRequestThatFailsClosesTheWindow() = runTest {
        watch()
        runCatching { open { error("the link is gone") } }

        assertEquals(false, retry.isWindowOpen)
        expect(false)
    }
}
