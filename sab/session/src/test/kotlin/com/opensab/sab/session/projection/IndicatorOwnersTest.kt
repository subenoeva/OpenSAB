package com.opensab.sab.session.projection

import com.opensab.sab.protocol.projection.ActiveIndicator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class IndicatorOwnersTest {

    private val projector = RecordingScreenProjector()
    private val publisher = ActiveIndicatorsPublisher(projector)

    private val music = ActiveIndicator.MUSIC
    private val phone = ActiveIndicator.PHONE

    @Test
    fun aBitStaysLitWhileAnyOwnerHoldsIt() = runTest {
        publisher.set(phone, true)
        publisher.set(phone, true, IndicatorOwner.POPUP)
        publisher.set(phone, false, IndicatorOwner.POPUP)

        assertEquals(listOf(phone.bit), projector.indicatorMasks)
        assertEquals(setOf(phone), publisher.state.value)

        publisher.set(phone, false)
        assertEquals(listOf(phone.bit, 0), projector.indicatorMasks)
        assertEquals(emptySet<ActiveIndicator>(), publisher.state.value)
    }

    @Test
    fun anOverrideWinsOverTheOwnersInBothDirections() = runTest {
        publisher.set(music, true)
        publisher.override(music, false)
        assertEquals(0, projector.indicatorMasks.last())

        publisher.override(phone, true)
        assertEquals(listOf(music.bit, 0, phone.bit), projector.indicatorMasks)
        assertEquals(setOf(phone), publisher.state.value)
    }

    @Test
    fun handingTheBitBackShowsWhatChangedMeanwhile() = runTest {
        publisher.override(phone, true)
        publisher.set(music, true)
        publisher.override(phone, null)

        assertEquals(music.bit, projector.indicatorMasks.last())
        assertEquals(setOf(music), publisher.state.value)
    }

    @Test
    fun anOverrideThatChangesNothingIsNotWritten() = runTest {
        publisher.set(phone, true)
        publisher.override(phone, true)

        assertEquals(listOf(phone.bit), projector.indicatorMasks)
    }

    @Test
    fun clearingDropsOwnersAndOverrides() = runTest {
        publisher.set(phone, true, IndicatorOwner.POPUP)
        publisher.override(ActiveIndicator.MESSAGE, true)

        publisher.clear()
        publisher.set(music, true)

        assertEquals(music.bit, projector.indicatorMasks.last())
        assertEquals(setOf(music), publisher.state.value)
    }
}
