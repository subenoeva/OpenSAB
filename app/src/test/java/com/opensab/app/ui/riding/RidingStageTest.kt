package com.opensab.app.ui.riding

import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.projection.PopUpPriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RidingStageTest {

    private val connected = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1)

    private val open = MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY)
    private val back = MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT)
    private val menu = MirrorAction(MirrorActionToken.OPEN_ROOT_MENU, FunctionId.MENU, MirrorSlot.HEADER)
    private val up = MirrorAction(MirrorActionToken.VOLUME_UP, FunctionId.PREVIOUS, MirrorSlot.UP)
    private val down = MirrorAction(MirrorActionToken.VOLUME_DOWN, FunctionId.NEXT, MirrorSlot.DOWN)
    private val mute = MirrorAction(MirrorActionToken.VOLUME_MUTE, FunctionId.VOLUME_MUTE, MirrorSlot.RIGHT)

    private fun live(
        vararg actions: MirrorAction,
        trail: List<String> = listOf("RootMenu", "Page"),
        popUp: MirrorPopUp? = null,
        content: MirrorContent = MirrorContent.Lines,
        delivery: MirrorDelivery = MirrorDelivery.Confirmed
    ) = MirrorState.Projecting(
        page = MirrorPage("Page", "Title", emptyList(), ColorId.BLUE, actions.toList(), content),
        popUp = popUp,
        trail = trail,
        delivery = delivery,
        renderToken = 7
    )

    private fun items(selected: Int = 0) = MirrorContent.Items(
        List(3) { MirrorItem(title = "Entry $it", accent = ColorId.BLUE) }, selected
    )

    // --- Which state the rider is told about ---

    @Test
    fun `without a session the last page is not shown as live`() {
        assertEquals(RidingStage.Disconnected, ridingStageOf(SabSessionState.Disconnected, live(open)))
        assertEquals(RidingStage.Disconnected, ridingStageOf(SabSessionState.Error(Exception()), live(open)))
        assertEquals(
            RidingStage.Connecting,
            ridingStageOf(SabSessionState.Connecting(ConnectionStep.WAITING_TO_RETRY), live(open))
        )
    }

    @Test
    fun `the three ways of being connected without the screen are told apart`() {
        assertEquals(RidingStage.Connecting, ridingStageOf(connected, MirrorState.Idle))
        assertEquals(
            RidingStage.DashKeepsScreen(overdue = false),
            ridingStageOf(connected, MirrorState.ClusterOwnsScreen())
        )
        assertEquals(
            RidingStage.DashKeepsScreen(overdue = true),
            ridingStageOf(connected, MirrorState.ClusterOwnsScreen(grantOverdue = true))
        )
        assertEquals(
            RidingStage.WaitingForDash,
            ridingStageOf(connected, MirrorState.ClusterOwnsScreen(handoverPending = true))
        )
    }

    @Test
    fun `a mounted page is live`() {
        val mirror = live(open)
        assertEquals(RidingStage.Live(mirror), ridingStageOf(connected, mirror))
    }

    // --- The system back gesture ---

    @Test
    fun `back presses the action that leaves the page`() {
        assertEquals(
            RidingBack.Press(FunctionId.BACK, 7),
            RidingStage.Live(live(open, back, menu)).back()
        )
    }

    @Test
    fun `back at the root of the carousel closes the screen`() {
        assertEquals(RidingBack.Close, RidingStage.Live(live(open, menu, trail = listOf("RootMenu"))).back())
    }

    /** On the music page BACK is play/pause, and on a call it hangs up: neither is a way out. */
    @Test
    fun `back goes to the menu when BACK does something else`() {
        val pause = MirrorAction(MirrorActionToken.PAUSE, FunctionId.BACK, MirrorSlot.PRIMARY)
        val hangUp = MirrorAction(MirrorActionToken.HANG_UP, FunctionId.BACK, MirrorSlot.LEFT)

        assertEquals(RidingBack.Press(FunctionId.MENU, 7), RidingStage.Live(live(pause, menu)).back())
        assertEquals(RidingBack.Press(FunctionId.MENU, 7), RidingStage.Live(live(hangUp, menu)).back())
    }

    @Test
    fun `back dismisses the notice before touching the page`() {
        val dismiss = MirrorAction(MirrorActionToken.DISMISS, FunctionId.SELECT, MirrorSlot.RIGHT)
        val popUp = MirrorPopUp("p", "Hi", PopUpPriority.SYSTEM_NOTIFICATION, listOf(dismiss))

        assertEquals(RidingBack.Press(FunctionId.SELECT, 7), RidingStage.Live(live(back, popUp = popUp)).back())
    }

    @Test
    fun `back never traps the rider`() {
        assertEquals(RidingBack.Close, RidingStage.Live(live()).back())
        assertEquals(RidingBack.Close, RidingStage.Disconnected.back())
        assertEquals(RidingBack.Close, RidingStage.WaitingForDash.back())
    }

    // --- Touching an entry of a list ---

    @Test
    fun `touching another entry selects it`() {
        assertEquals(RidingTap.Select(2), live(open, content = items(selected = 0)).tapOn(2))
    }

    @Test
    fun `touching the active entry opens it`() {
        assertEquals(RidingTap.Press(FunctionId.SELECT), live(open, content = items(1)).tapOn(1))
        assertNull(live(open.copy(enabled = false), content = items(1)).tapOn(1))
    }

    /** A second touch on a name or a phrase must not call or send: that takes the labelled button. */
    @Test
    fun `touching the active entry neither calls nor sends`() {
        val call = open.copy(token = MirrorActionToken.PLACE_CALL)
        val send = open.copy(token = MirrorActionToken.SEND_MESSAGE)

        assertNull(live(call, content = items(1)).tapOn(1))
        assertNull(live(send, content = items(1)).tapOn(1))
    }

    @Test
    fun `a notice makes the list inert`() {
        val popUp = MirrorPopUp("p", "Hi", PopUpPriority.SYSTEM_NOTIFICATION, emptyList())
        assertNull(live(open, content = items(0), popUp = popUp).tapOn(2))
    }

    // --- The button pad ---

    @Test
    fun `the pad keeps every action of the page, volume apart and in a fixed order`() {
        val pad = ridingPadOf(live(up, open, back, down, mute, menu).page)

        assertEquals(open, pad.primary)
        assertEquals(listOf(back), pad.side)
        assertEquals(listOf(down, mute, up), pad.volume)
    }

    /** On the volume page mute is the main action, not one more of the row. */
    @Test
    fun `the primary action is never repeated in a row`() {
        val primaryMute = mute.copy(slot = MirrorSlot.PRIMARY)
        val pad = ridingPadOf(live(up, down, primaryMute).page)

        assertEquals(primaryMute, pad.primary)
        assertEquals(listOf(down, up), pad.volume)
    }

    @Test
    fun `previous and next leave the pad only when the list itself can be touched`() {
        val previous = up.copy(token = MirrorActionToken.CAROUSEL_PREVIOUS)

        assertEquals(emptyList<MirrorAction>(), ridingPadOf(live(previous, content = items()).page).side)
        assertEquals(listOf(previous), ridingPadOf(live(previous).page).side)
    }

    @Test
    fun `the menu button is hidden at the root and under a notice`() {
        val popUp = MirrorPopUp("p", "Hi", PopUpPriority.SYSTEM_NOTIFICATION, emptyList())

        assertEquals(menu, live(open, menu).menuAction())
        assertNull(live(open, menu, trail = listOf("RootMenu")).menuAction())
        assertNull(live(open, menu, popUp = popUp).menuAction())
    }
}
