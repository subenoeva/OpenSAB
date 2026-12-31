package com.opensab.cluster.speech

import com.opensab.cluster.KeyClaim
import com.opensab.cluster.PopUpBand
import com.opensab.cluster.PopUpPress
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.englishClusterText
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoicePopUpSourceTest {

    private class Band : PopUpBand {
        /** Every popup shown, with a null for each one withdrawn. */
        val history = mutableListOf<PopUpContent?>()

        override fun show(function: PopUpFunction, content: PopUpContent, onPress: PopUpPress?) {
            assertEquals(PopUpFunction.VOICE_INPUT, function)
            assertNull("a listen is cancelled by its page", onPress)
            history += content
        }

        override fun withdraw(function: PopUpFunction) {
            assertEquals(PopUpFunction.VOICE_INPUT, function)
            if (history.lastOrNull() != null) history += null
        }

        override fun claimKeys(function: PopUpFunction, claim: KeyClaim?) = error("Its page hears every key")
    }

    private val band = Band()
    private val target = MutableStateFlow<ListeningTarget?>(null)
    private val listening = PopUpContent(
        text = englishClusterText.resolve(ClusterToken.NAV_VOICE_LISTENING),
        background = ColorId.GREY_LIGHT,
        icon = IconId.IC_NONE,
        left = null,
        right = null
    )

    private fun TestScope.source(vararg bits: Int): VoicePopUpSource {
        val capabilities = MutableStateFlow(VehicleCapabilities(declaredCapabilities = bits.toSet()))
        return VoicePopUpSource(target, capabilities, band, englishClusterText).also {
            it.start(backgroundScope)
            runCurrent()
        }
    }

    private fun TestScope.listenFor(what: ListeningTarget?) {
        target.value = what
        runCurrent()
    }

    @Test
    fun itSaysItIsListeningWhereNoPageCan() = runTest {
        source(0x01, 0x02)
        assertEquals(emptyList<PopUpContent?>(), band.history)

        listenFor(ListeningTarget.MESSAGE)
        assertEquals(listOf(listening), band.history)
        listenFor(null)
        assertEquals(listOf(listening, null), band.history)
    }

    @Test
    fun itDoesNotOutliveTheSession() = runTest {
        val source = source(0x01, 0x02)
        listenFor(ListeningTarget.PHONE)
        source.stop()

        assertEquals(listOf(listening, null), band.history)
    }

    @Test
    fun aClusterWithPagesHasItsOwn() = runTest {
        source(0x01, 0x02, 0x04)
        listenFor(ListeningTarget.MESSAGE)
        assertEquals(emptyList<PopUpContent?>(), band.history)
    }

    /** Asked for here, the band would leave the bit on, and it has to blink. */
    @Test
    fun aClusterWithoutPopUpsIsLeftToTheBlink() = runTest {
        source(0x01)
        listenFor(ListeningTarget.MESSAGE)
        assertEquals(emptyList<PopUpContent?>(), band.history)
    }
}
