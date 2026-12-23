package com.opensab.app.service

import com.opensab.cluster.safety.CrashAlertState
import com.opensab.cluster.safety.CrashEmergency
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The foreground service is what keeps the process, the sensor and the location alive for the SOS. */
@OptIn(ExperimentalCoroutinesApi::class)
class IdleStopTest {

    private val alert = MutableStateFlow<CrashAlertState>(CrashAlertState.Idle)
    private val confirming = MutableStateFlow(false)
    private val catchingUp = MutableStateFlow(false)
    private val idle = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    private val foreground = SessionForeground()
    private val stops = mutableListOf<Int>()
    private var held = 0

    private fun TestScope.mount() = backgroundScope.launch {
        stopWhenIdle(idle, CrashEmergency(alert, confirming, catchingUp), foreground, onHeld = { held++ }, stop = { stops += it })
    }

    private fun deliverStart(startId: Int) {
        foreground.delivered(startId)
        foreground.start(startId, "AA", null)
    }

    @Test
    fun withoutAnEmergencyItStopsAtOnce() = runTest(UnconfinedTestDispatcher()) {
        mount()
        deliverStart(1)
        idle.tryEmit(1)

        assertEquals(listOf(1), stops)
        assertEquals(0, held)
    }

    @Test
    fun anAlertHoldsTheServiceUntilItEnds() = runTest(UnconfinedTestDispatcher()) {
        mount()
        deliverStart(1)
        alert.value = CrashAlertState.Countdown(20)
        idle.tryEmit(1)
        assertEquals(1, held)
        listOf(CrashAlertState.Countdown(1), CrashAlertState.SosSending, CrashAlertState.SosSent()).forEach {
            alert.value = it
            assertEquals("Still needed in $it", emptyList<Int>(), stops)
        }

        alert.value = CrashAlertState.Idle

        assertEquals(listOf(1), stops)
    }

    @Test
    fun anImpactAwaitingConfirmationHoldsItThroughTheCountdown() = runTest(UnconfinedTestDispatcher()) {
        mount()
        deliverStart(1)
        confirming.value = true
        idle.tryEmit(1)
        alert.value = CrashAlertState.Countdown(30)
        confirming.value = false
        assertEquals(emptyList<Int>(), stops)

        alert.value = CrashAlertState.Idle

        assertEquals(listOf(1), stops)
    }

    @Test
    fun aNewSessionDuringTheAlertKeepsTheServiceAfterIt() = runTest(UnconfinedTestDispatcher()) {
        mount()
        deliverStart(1)
        alert.value = CrashAlertState.Countdown(20)
        idle.tryEmit(1)
        deliverStart(2)

        alert.value = CrashAlertState.Idle
        assertEquals(emptyList<Int>(), stops)

        idle.tryEmit(2)
        assertEquals(listOf(2), stops)
    }

    @Test
    fun aPromotionDuringTheAlertDoesNotLeaveTheServiceRunning() = runTest(UnconfinedTestDispatcher()) {
        mount()
        deliverStart(1)
        alert.value = CrashAlertState.Countdown(20)
        idle.tryEmit(1)
        foreground.delivered(2)

        alert.value = CrashAlertState.Idle

        assertEquals("stopSelf ignores any id but the last delivered", listOf(2), stops)
    }

    @Test
    fun theLastSamplesOfTheSessionAreAwaitedWithoutCallingItAnAlert() = runTest(UnconfinedTestDispatcher()) {
        mount()
        deliverStart(1)
        catchingUp.value = true
        idle.tryEmit(1)
        assertEquals(emptyList<Int>(), stops)

        catchingUp.value = false

        assertEquals(listOf(1), stops)
        assertEquals(0, held)
    }

    @Test
    fun anImpactAmongTheLastSamplesHoldsItThroughTheAlert() = runTest(UnconfinedTestDispatcher()) {
        mount()
        deliverStart(1)
        catchingUp.value = true
        idle.tryEmit(1)
        confirming.value = true
        catchingUp.value = false
        assertEquals(1, held)
        alert.value = CrashAlertState.Countdown(30)
        confirming.value = false
        assertEquals(emptyList<Int>(), stops)

        alert.value = CrashAlertState.Idle

        assertEquals(listOf(1), stops)
    }

    @Test
    fun aSimulationHoldsNothing() = runTest(UnconfinedTestDispatcher()) {
        mount()
        deliverStart(1)
        alert.value = CrashAlertState.Countdown(20, isSimulation = true)
        idle.tryEmit(1)

        assertEquals(listOf(1), stops)
    }
}
