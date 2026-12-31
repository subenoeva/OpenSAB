package com.opensab.cluster.indicators

import com.opensab.cluster.speech.ListeningTarget
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.session.projection.ActiveIndicatorsPublisher
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ListeningBlinkTest {

    private val recorder = RecordingScreenProjector()

    /** Set to keep every write waiting for its Receipt. */
    private var receipt: CompletableDeferred<Unit>? = null
    private val projector = object : ScreenProjector by recorder {
        override suspend fun updateActiveIndicators(mask: Int): Result<Receipt> {
            val answer = recorder.updateActiveIndicators(mask)
            receipt?.await()
            return answer
        }
    }
    private val publisher = ActiveIndicatorsPublisher(projector)
    private val target = MutableStateFlow<ListeningTarget?>(null)
    private val capabilities = MutableStateFlow(VehicleCapabilities(declaredCapabilities = setOf(0x01)))

    private val message = ActiveIndicator.MESSAGE.bit
    private val phone = ActiveIndicator.PHONE.bit

    private fun TestScope.start() {
        ListeningBlink(target, capabilities, publisher).start(backgroundScope)
        runCurrent()
    }

    private fun TestScope.listenFor(what: ListeningTarget?) {
        target.value = what
        runCurrent()
    }

    @Test
    fun itBlinksTheBitOfWhatIsBeingAskedFor() {
        for (what in ListeningTarget.entries) {
            recorder.indicatorMasks.clear()
            runTest {
                start()
                listenFor(what)
                advanceTimeBy(1_600.milliseconds)

                val bit = what.indicator.bit
                assertEquals("$what", listOf(bit, 0, bit, 0), recorder.indicatorMasks)
                listenFor(null)
            }
        }
    }

    @Test
    fun theRealStateComesBackAtTheEnd() = runTest {
        start()
        listenFor(ListeningTarget.MESSAGE)
        advanceTimeBy(200.milliseconds)
        publisher.set(ActiveIndicator.MUSIC, true)
        assertEquals(message or ActiveIndicator.MUSIC.bit, recorder.indicatorMasks.last())

        listenFor(null)

        assertEquals(ActiveIndicator.MUSIC.bit, recorder.indicatorMasks.last())
        val written = recorder.indicatorMasks.size
        advanceTimeBy(5.seconds)
        assertEquals("nothing goes on blinking", written, recorder.indicatorMasks.size)
    }

    @Test
    fun aBitThatWasLitStaysLitAtTheEnd() = runTest {
        publisher.set(ActiveIndicator.PHONE, true)
        start()
        listenFor(ListeningTarget.PHONE)
        advanceTimeBy(600.milliseconds)
        assertEquals("off for now", 0, recorder.indicatorMasks.last())

        listenFor(null)

        assertEquals(phone, recorder.indicatorMasks.last())
        assertEquals(setOf(ActiveIndicator.PHONE), publisher.state.value)
    }

    @Test
    fun aSlowWriteSkipsTurnsInsteadOfPilingUp() = runTest {
        start()
        receipt = CompletableDeferred()
        listenFor(ListeningTarget.MESSAGE)
        advanceTimeBy(1_900.milliseconds)
        runCurrent()
        assertEquals(listOf(message), recorder.indicatorMasks)

        receipt?.complete(Unit)
        receipt = null
        advanceTimeBy(200.milliseconds)
        runCurrent()
        assertEquals(listOf(message, 0), recorder.indicatorMasks)
    }

    /** The write already on its way lights the bit: only another one after it can put it out. */
    @Test
    fun cancellingDuringAWriteLeavesTheRealMask() = runTest {
        start()
        val held = CompletableDeferred<Unit>()
        receipt = held
        listenFor(ListeningTarget.MESSAGE)
        assertEquals(listOf(message), recorder.indicatorMasks)

        listenFor(null)
        receipt = null
        held.complete(Unit)
        runCurrent()

        assertEquals(listOf(message, 0), recorder.indicatorMasks)
        assertEquals(emptySet<ActiveIndicator>(), publisher.state.value)
    }

    @Test
    fun askingForSomethingElseBlinksThatInstead() = runTest {
        start()
        listenFor(ListeningTarget.PHONE)
        listenFor(ListeningTarget.NAVIGATION)

        assertEquals(setOf(ActiveIndicator.NAVIGATION), publisher.state.value)
    }

    @Test
    fun aClusterWithPagesDoesNotBlink() = runTest {
        capabilities.value = VehicleCapabilities(declaredCapabilities = setOf(0x01, 0x02, 0x04))
        start()
        listenFor(ListeningTarget.MESSAGE)
        advanceTimeBy(3.seconds)

        assertEquals(emptyList<Int>(), recorder.indicatorMasks)
    }
}
