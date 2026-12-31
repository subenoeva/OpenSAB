package com.opensab.app.service

import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.safety.RenewedWakeLock
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.minutes

/** With the screen off nothing else keeps the processor awake for the motorcycle. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionAwakeTest {

    private val taken = mutableListOf<Long>()
    private val slices = mutableSetOf<Long>()
    private var released = 0
    private var fewest = Int.MAX_VALUE

    private val held get() = taken.size - released

    private val connected = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1)
    private val connecting = SabSessionState.Connecting(ConnectionStep.NEGOTIATING_MTU)
    private val recovering = SabSessionState.Connecting(ConnectionStep.RECOVERING_LINK, recovering = true)
    private val error = SabSessionState.Error(IllegalStateException())

    private fun awake(body: TestScope.(SessionAwake) -> Unit) = runTest {
        val lock = RenewedWakeLock(SessionAwake.SLICE.inWholeMilliseconds, { currentTime }, { timeout ->
            taken += currentTime
            slices += timeout
            AutoCloseable {
                released++
                fewest = minOf(fewest, held)
            }
        })
        body(SessionAwake(lock, backgroundScope))
    }

    private fun TestScope.after(awake: SessionAwake, vararg states: SabSessionState) = states.forEach {
        awake.onState(it)
        runCurrent()
    }

    @Test
    fun aStartHoldsBeforeAnyStage() = awake {
        after(it, SabSessionState.Disconnected)
        it.onStart(1)

        assertEquals(1, held)
    }

    @Test
    fun aStartThatNeverGetsAStageLetsGoWhenIdle() = awake {
        it.onStart(1)
        it.onIdle(1)

        assertEquals(0, held)
    }

    @Test
    fun anOldIdleDoesNotReleaseANewStart() = awake {
        it.onStart(1)
        it.onStart(2)
        it.onIdle(1)

        assertEquals(1, held)
    }

    @Test
    fun aRecoveryKeepsHoldingIt() = awake {
        after(it, connected, recovering, connected)

        assertEquals(1, held)
        assertEquals("never let go", 0, released)
    }

    @Test
    fun replacingTheMotorcycleNeverLetsGo() = awake {
        it.onStart(1)
        after(it, connected)
        it.onStart(2)
        after(it, SabSessionState.Disconnected, connecting, connected)

        assertEquals(1, held)
        assertEquals("the next is taken before the last is given back", 1, fewest)
    }

    @Test
    fun cancellingDuringThePairingLetsGo() = awake {
        it.onStart(1)
        it.onIdle(2)

        assertEquals(0, held)
    }

    @Test
    fun replacingItDuringThePairingLetsGoOnce() = awake {
        it.onStart(1)
        it.onStart(2)
        after(it, connecting, error)
        assertEquals(1, held)

        it.onIdle(2)

        assertEquals(0, held)
    }

    @Test
    fun everyEndLetsGo() {
        awake {
            it.onStart(1)
            after(it, connected)
            it.onIdle(1)
            assertEquals("idle does not outrank a live session", 1, held)
            after(it, SabSessionState.Disconnected)
            assertEquals(0, held)
        }
        awake {
            after(it, connected, error)
            assertEquals(0, held)
        }
        awake {
            it.onStart(1)
            after(it, connected)
            it.onDestroy()
            advanceTimeBy(30.minutes)
            assertEquals(0, held)
        }
    }

    @Test
    fun itIsRenewedEveryFiveMinutesWhileActive() = awake {
        after(it, connected)
        advanceTimeBy(30.minutes)

        assertEquals(List(6) { slice -> (slice * 5).minutes.inWholeMilliseconds }, taken)
        assertEquals(setOf(600_000L), slices)
        assertEquals("the slices overlap", 1, fewest)
    }

    @Test
    fun aForgottenStartIsNotRenewed() = awake {
        it.onStart(1)
        advanceTimeBy(30.minutes)

        assertEquals(listOf(0L), taken)
        assertEquals(setOf(600_000L), slices)
    }

    @Test
    fun destroyingTwiceIsHarmless() = awake {
        it.onStart(1)
        repeat(2) { _ -> it.onDestroy() }

        assertEquals(1, released)
    }
}
