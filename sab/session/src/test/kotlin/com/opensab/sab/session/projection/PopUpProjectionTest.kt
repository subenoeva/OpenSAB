package com.opensab.sab.session.projection

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.ble.SabGattUuids
import com.opensab.sab.protocol.input.DashboardMode
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.ble.MockGattTransport
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** What a popup is on the wire, and what it does to the page behind it. */
@OptIn(ExperimentalCoroutinesApi::class)
class PopUpProjectionTest {

    private val written = mutableListOf<ByteArray>()
    private val requestIds = RequestIdGenerator()
    private val projector = DefaultScreenProjector(requestIds, DefaultControlPointGateway())

    private val page = TestFrames.idle(1)
    private val call = PopUpContent(
        text = "Ana",
        background = ColorId.GREY_LIGHT,
        left = PopUpButton(IconId.POPUP_HANGUP, ColorId.NEGATIVE),
        right = PopUpButton(IconId.POPUP_CALL, ColorId.POSITIVE)
    )
    private val listening = PopUpContent("Listening", ColorId.GREY_LIGHT)
    private val strip = PopUpContent("200 m", ColorId.GREEN_DARK, IconId.DA_TURN_LEFT)

    private var answers = true

    private fun TestScope.start() {
        val transport = MockGattTransport()
        transport.connect()
        transport.onCharacteristicWrite = { uuid, payload ->
            if (uuid == SabGattUuids.CHAR_DATA_COMM_COMMAND) {
                written += payload.clone()
                if (answers) transport.emitNotification(
                    SabGattUuids.SERVICE_DATA_COMM,
                    SabGattUuids.CHAR_DATA_COMM_CONTROL_POINT,
                    byteArrayOf(payload[0], payload[1], 0x00)
                )
            }
        }
        projector.start(transport, MutableStateFlow(DashboardMode.SAB_MODE), backgroundScope)
        runCurrent()
    }

    private fun ByteArray.hex() = joinToString(" ") { "%02X".format(it) }
    private fun pages() = written.count { it[0] == 0x01.toByte() }
    private val shown get() = (projector.renderState.value as RenderState.Projecting).activePopUp

    @Test
    fun aCallHasItsTwoButtonsOnTheWire() = runTest {
        start()
        projector.showPopUp(PopUpFunction.CALL, call).getOrThrow()

        val frame = written.single()
        assertEquals("01 01 02 00 02 02 01 03 00 03", frame.takeLast(10).toByteArray().hex())
        assertEquals("10 00 03 41 6E 61 00", frame.copyOfRange(2, frame.size - 10).hex())
        assertEquals(0x02.toByte(), frame[0])
    }

    @Test
    fun theNavigationStripKeepsItsBytes() = runTest {
        start()
        while (requestIds.nextId() != 6) Unit
        projector.showPopUp(PopUpFunction.NAVIGATION, strip).getOrThrow()

        val icon = "%02X".format(IconId.DA_TURN_LEFT.id)
        assertEquals("02 07 06 $icon 00 05 32 30 30 20 6D 00", written.single().hex())
    }

    @Test
    fun aPopUpThatCoversThePageMakesItBeWrittenAgain() = runTest {
        start()
        projector.updateBaseScreen(page).getOrThrow()

        projector.showPopUp(PopUpFunction.NAVIGATION, strip).getOrThrow()
        projector.updateBaseScreen(page).getOrThrow()
        assertEquals("the strip leaves the page in sight", 1, pages())

        for ((times, popUp) in listOf(PopUpFunction.CALL to call, PopUpFunction.VOICE_INPUT to listening).withIndex()) {
            projector.showPopUp(popUp.first, popUp.second).getOrThrow()
            projector.updateBaseScreen(page).getOrThrow()
            assertEquals("${popUp.first}", 2 + times, pages())
        }
    }

    @Test
    fun aPageWrittenBehindACallIsWrittenAgainWhenAStripTakesItsPlace() = runTest {
        start()
        projector.showPopUp(PopUpFunction.CALL, call).getOrThrow()
        projector.updateBaseScreen(page).getOrThrow()

        projector.showPopUp(PopUpFunction.NAVIGATION, strip).getOrThrow()
        projector.updateBaseScreen(page).getOrThrow()

        assertEquals(2, pages())
    }

    @Test
    fun renderStateFollowsTheTable() = runTest {
        start()
        projector.updateBaseScreen(page).getOrThrow()

        projector.showPopUp(PopUpFunction.NAVIGATION, strip).getOrThrow()
        assertEquals(null, shown)
        projector.showPopUp(PopUpFunction.CALL, call).getOrThrow()
        assertEquals(call, shown)
        projector.showPopUp(PopUpFunction.NAVIGATION, strip).getOrThrow()
        assertEquals(null, shown)
        projector.showPopUp(PopUpFunction.VOICE_INPUT, listening).getOrThrow()
        assertEquals(listening, shown)
        projector.clearPopUp().getOrThrow()
        assertEquals(RenderState.Projecting(page), projector.renderState.value)
    }

    @Test
    fun aStripWithNoPageBehindItLeavesTheStateIdle() = runTest {
        start()
        projector.showPopUp(PopUpFunction.NAVIGATION, strip).getOrThrow()
        assertEquals(RenderState.Idle, projector.renderState.value)
    }

    @Test
    fun clearingAStripLeavesThePageAlone() = runTest {
        start()
        projector.updateBaseScreen(page).getOrThrow()
        projector.showPopUp(PopUpFunction.NAVIGATION, strip).getOrThrow()
        projector.clearPopUp().getOrThrow()
        projector.updateBaseScreen(page).getOrThrow()

        assertEquals(1, pages())
        assertEquals(0x02.toByte(), written.last()[0])
    }

    /** With no answer it may be up or not, so taking it down makes the page be written again all the same. */
    @Test
    fun aCallThatWasNotAnsweredForMayBeCoveringThePage() = runTest {
        start()
        answers = false
        projector.showPopUp(PopUpFunction.CALL, call)
        answers = true
        projector.updateBaseScreen(page).getOrThrow()
        projector.clearPopUp().getOrThrow()
        projector.updateBaseScreen(page).getOrThrow()

        assertEquals(2, pages())
    }

    /** The page was on its way when the call came in: its Receipt does not say that it can be read. */
    @Test
    fun aPageInFlightWhenACallComesInIsWrittenAgain() = runTest {
        start()
        answers = false
        val writing = backgroundScope.launch { projector.updateBaseScreen(page) }
        runCurrent()
        answers = true
        projector.showPopUp(PopUpFunction.CALL, call).getOrThrow()
        writing.join()
        projector.updateBaseScreen(page).getOrThrow()

        assertEquals(2, pages())
    }
}
