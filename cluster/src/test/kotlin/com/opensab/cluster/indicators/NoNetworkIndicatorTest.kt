package com.opensab.cluster.indicators

import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class NoNetworkIndicatorTest {

    private val recorder = RecordingScreenProjector()
    private val online = MutableStateFlow(true)
    private val bit = ActiveIndicator.NO_NETWORK.bit

    @Test
    fun aCutOfOneSecondShowsNothing() = runTest {
        NoNetworkIndicator(online, ActiveIndicatorsPublisher(recorder)).start(backgroundScope)
        runCurrent()

        online.value = false
        advanceTimeBy(1.seconds)
        online.value = true
        advanceTimeBy(10.seconds)

        assertEquals(emptyList<Int>(), recorder.indicatorMasks)
    }

    @Test
    fun aCutOfFiveSecondsLightsTheBitAtThree() = runTest {
        NoNetworkIndicator(online, ActiveIndicatorsPublisher(recorder)).start(backgroundScope)
        runCurrent()

        online.value = false
        runCurrent()
        advanceTimeBy(2_999.milliseconds)
        runCurrent()
        assertEquals(emptyList<Int>(), recorder.indicatorMasks)

        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(0x20, bit)
        assertEquals(listOf(bit), recorder.indicatorMasks)

        advanceTimeBy(2.seconds)
        assertEquals(listOf(bit), recorder.indicatorMasks)
    }

    @Test
    fun theBitGoesOutAsSoonAsTheNetworkIsBack() = runTest {
        NoNetworkIndicator(online, ActiveIndicatorsPublisher(recorder)).start(backgroundScope)
        online.value = false
        runCurrent()
        advanceTimeBy(4.seconds)

        online.value = true
        runCurrent()

        assertEquals(listOf(bit, 0), recorder.indicatorMasks)
    }

    @Test
    fun startingWithoutANetworkAlsoWaits() = runTest {
        online.value = false
        NoNetworkIndicator(online, ActiveIndicatorsPublisher(recorder)).start(backgroundScope)
        runCurrent()

        advanceTimeBy(2_999.milliseconds)
        runCurrent()
        assertEquals(emptyList<Int>(), recorder.indicatorMasks)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(listOf(bit), recorder.indicatorMasks)
    }

    /** Cancelling the write instead of the wait would leave the bit lit on the cluster. */
    @Test
    fun aNetworkBackDuringTheWriteLeavesTheBitOff() = runTest {
        val written = CompletableDeferred<Unit>()
        val slow = object : ScreenProjector by recorder {
            override suspend fun updateActiveIndicators(mask: Int): Result<Receipt> {
                val receipt = recorder.updateActiveIndicators(mask)
                if (mask != 0) written.await()
                return receipt
            }
        }
        online.value = false
        NoNetworkIndicator(online, ActiveIndicatorsPublisher(slow)).start(backgroundScope)
        runCurrent()
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(listOf(bit), recorder.indicatorMasks)

        online.value = true
        runCurrent()
        written.complete(Unit)
        runCurrent()

        assertEquals(listOf(bit, 0), recorder.indicatorMasks)
    }

    @Test
    fun itKeepsQuietWhileTheSessionOpens() {
        listOf(4_900.milliseconds, 800.milliseconds).forEach { window ->
            recorder.indicatorMasks.clear()
            runTest {
                val opening = MutableStateFlow(true)
                online.value = false
                NoNetworkIndicator(online, ActiveIndicatorsPublisher(recorder), opening).start(backgroundScope)
                runCurrent()
                advanceTimeBy(window)
                runCurrent()
                opening.value = false
                runCurrent()

                advanceTimeBy(2_999.milliseconds)
                runCurrent()
                assertEquals("opening of $window", emptyList<Int>(), recorder.indicatorMasks)
                advanceTimeBy(1.milliseconds)
                runCurrent()
                assertEquals("opening of $window", listOf(bit), recorder.indicatorMasks)
            }
        }
    }
}
