package com.opensab.cluster.strip

import com.opensab.cluster.KeyClaim
import com.opensab.cluster.PopUpBand
import com.opensab.cluster.PopUpPress
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.projection.PopUpFunction.MESSAGE_PREVIEW
import com.opensab.sab.session.projection.PopUpFunction.RIDE_SUMMARY
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class TransientStripTest {

    /** What was asked of the band, in order: a text that was shown, or a null for each removal. */
    private val asked = mutableListOf<String?>()
    private val band = object : PopUpBand {
        override fun show(function: PopUpFunction, content: PopUpContent, onPress: PopUpPress?) {
            assertEquals(MESSAGE_PREVIEW, function)
            assertNull("it takes no presses", onPress)
            asked += content.text
        }

        override fun withdraw(function: PopUpFunction) {
            assertEquals(MESSAGE_PREVIEW, function)
            asked += null
        }

        override fun claimKeys(function: PopUpFunction, claim: KeyClaim?) = error("it claims no keys")
    }

    private val stage = MutableStateFlow(StripStage(setOf(MESSAGE_PREVIEW, RIDE_SUMMARY), turn = 1))
    private val capabilities = MutableStateFlow(VehicleCapabilitiesHolder().state.value)
    private var choice = 1L
    private var binding: Long? = 1L
    private val strip = TransientStrip(MESSAGE_PREVIEW, band, stage, capabilities, { choice }, { binding })

    private fun order(text: String = "Ana", turn: Long = 1, choice: Long = 1, binding: Long = 1) =
        StripOrder(PopUpContent(text, ColorId.BLUE), StripSeal(turn, choice, binding))

    private fun TestScope.show(order: StripOrder) {
        backgroundScope.launch { strip.show(order, 6.seconds) }
        runCurrent()
    }

    @Test
    fun itIsUpForAsLongAsItWasAskedFor() = runTest {
        show(order())
        advanceTimeBy(5_999.milliseconds)
        runCurrent()
        assertEquals(listOf<String?>("Ana"), asked)
        advanceTimeBy(1.milliseconds)
        runCurrent()
        assertEquals(listOf("Ana", null), asked)
    }

    @Test
    fun theSealIsWhatIsInForce() {
        assertEquals(StripSeal(turn = 1, choice = 1, binding = 1), strip.seal())
        stage.value = stage.value.copy(turn = 3)
        choice = 2
        binding = 4
        assertEquals(StripSeal(turn = 3, choice = 2, binding = 4), strip.seal())
        assertEquals(
            "what comes from no player",
            StripSeal(turn = 3, choice = 2),
            TransientStrip(MESSAGE_PREVIEW, band, stage, capabilities, { choice }).seal()
        )
    }

    @Test
    fun anOrderFromAnotherTurnIsDropped() = runTest {
        stage.value = stage.value.copy(turn = 3)
        show(order(turn = 1))
        assertEquals(emptyList<String?>(), asked)

        show(order(turn = 3))
        assertEquals(listOf<String?>("Ana"), asked)
        show(order("Leo", turn = 1))
        assertEquals("one that is out of date takes down the one there was", listOf("Ana", null), asked)
    }

    @Test
    fun anOrderFromAnotherChoiceIsDropped() = runTest {
        show(order())
        // Off and on again: the setting says the same, and it is another choice.
        choice = 2
        show(order("Leo", choice = 1))
        assertEquals(listOf("Ana", null), asked)
        show(order("Leo", choice = 1))
        assertEquals(listOf("Ana", null), asked)
    }

    @Test
    fun anOrderFromAnotherPlayerIsDropped() = runTest {
        for (now in listOf(2L, null)) {
            binding = now
            show(order(binding = 1))
            assertEquals("$now", emptyList<String?>(), asked)
        }
        assertNull(strip.seal())
    }

    @Test
    fun withoutRoomOrPopUpsNothingIsShown() = runTest {
        stage.value = StripStage(setOf(RIDE_SUMMARY), turn = 1)
        assertNull(strip.seal())
        show(order())
        assertEquals(emptyList<String?>(), asked)

        stage.value = StripStage(PopUpFunction.IDLE_STRIPS, turn = 1)
        capabilities.value = capabilities.value.copy(segmentDisplay = true)
        assertNull(strip.seal())
        show(order())
        assertEquals(emptyList<String?>(), asked)
    }

    @Test
    fun onlyWhatItPutUpIsWithdrawn() = runTest {
        strip.drop()
        assertEquals(emptyList<String?>(), asked)
        show(order())
        strip.drop()
        strip.drop()
        assertEquals(listOf("Ana", null), asked)
    }
}
