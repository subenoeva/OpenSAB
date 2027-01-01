package com.opensab.app.ui.riding

import com.opensab.app.ui.dashboard.mirror.actionOn
import com.opensab.app.ui.dashboard.mirror.drawingFor
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.AlertRunId
import com.opensab.domain.call.CallStatus
import com.opensab.domain.nav.ManeuverType
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.projection.PopUpFunction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

    private val cancelCrash = MirrorAction(
        MirrorActionToken.DISMISS, FunctionId.SELECT, MirrorSlot.PRIMARY, purpose = MirrorPurpose.CancelCrash
    )

    private fun live(
        vararg actions: MirrorAction,
        trail: List<String> = listOf("RootMenu", "Page"),
        popUp: MirrorPopUp? = null,
        content: MirrorContent = MirrorContent.Lines,
        delivery: MirrorDelivery = MirrorDelivery.Confirmed,
        alertRun: AlertRunId? = null,
        mount: Any = "page"
    ) = MirrorState.Projecting(
        page = MirrorPage("Page", "Title", emptyList(), ColorId.BLUE, actions.toList(), content, alertRun),
        popUp = popUp,
        trail = trail,
        delivery = delivery,
        renderToken = 7,
        mount = mount
    )

    private fun items(selected: Int = 0) = MirrorContent.Items(
        List(3) { MirrorItem(title = "Entry $it", accent = ColorId.BLUE, subject = it) }, selected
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
            RidingStage.DashKeepsScreen(overdue = false, refused = true),
            ridingStageOf(connected, MirrorState.ClusterOwnsScreen(refused = true))
        )
        assertEquals(
            RidingStage.DashKeepsScreen(overdue = false, unanswered = true),
            ridingStageOf(connected, MirrorState.ClusterOwnsScreen(unanswered = true))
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
    fun `back at the root of the carousel is the app's`() {
        assertEquals(RidingBack.Leave, RidingStage.Live(live(open, menu, trail = listOf("RootMenu"))).back())
    }

    /** On the music page BACK is play/pause, which is not a way out. */
    @Test
    fun `back goes to the menu when BACK does something else`() {
        val pause = MirrorAction(MirrorActionToken.PAUSE, FunctionId.BACK, MirrorSlot.PRIMARY)

        assertEquals(RidingBack.Press(FunctionId.MENU, 7), RidingStage.Live(live(pause, menu)).back())
    }

    @Test
    fun `back on a crash alert does nothing, cancellable or not`() {
        val popUp = MirrorPopUp("p", "Hi", PopUpFunction.VOICE_INPUT, listOf(back))

        val run = AlertRunId("run")
        assertEquals(RidingBack.Stay, RidingStage.Live(live(cancelCrash, menu, alertRun = run)).back())
        assertEquals(RidingBack.Stay, RidingStage.Live(live(alertRun = run)).back())
        assertEquals(RidingBack.Stay, RidingStage.Live(live(cancelCrash, popUp = popUp, alertRun = run)).back())
    }

    @Test
    fun `back does nothing under an alert the cluster does not show`() {
        for (stage in listOf(RidingStage.Disconnected, RidingStage.WaitingForDash, RidingStage.Live(live(back, menu)))) {
            assertEquals("$stage", RidingBack.Stay, stage.back(alertUp = true))
        }
    }

    @Test
    fun `back sends a live call away and does nothing while it rings`() {
        assertEquals(RidingBack.Stay, RidingStage.Live(live(reject, accept, menu, content = call(CallStatus.RINGING))).back())
        assertEquals(
            RidingBack.Press(FunctionId.BACK, 7),
            RidingStage.Live(live(back, hangUp, menu, content = call(CallStatus.ACTIVE))).back()
        )
        assertEquals(
            RidingBack.Press(FunctionId.MENU, 7),
            RidingStage.Live(live(menu, content = call(CallStatus.DISCONNECTED))).back()
        )
    }

    @Test
    fun `back dismisses the notice before touching the page`() {
        val dismiss = MirrorAction(MirrorActionToken.DISMISS, FunctionId.SELECT, MirrorSlot.RIGHT)
        val popUp = MirrorPopUp("p", "Hi", PopUpFunction.VOICE_INPUT, listOf(dismiss))

        assertEquals(RidingBack.Press(FunctionId.SELECT, 7), RidingStage.Live(live(back, popUp = popUp)).back())
    }

    @Test
    fun `back never traps the rider`() {
        assertEquals(RidingBack.Leave, RidingStage.Live(live()).back())
        assertEquals(RidingBack.Leave, RidingStage.Disconnected.back())
        assertEquals(RidingBack.Leave, RidingStage.WaitingForDash.back())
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
    fun `touching an entry that opens a door does nothing`() {
        val garage = open.copy(purpose = MirrorPurpose.TriggerGarage(com.opensab.cluster.garage.GarageReference()))

        assertNull(live(garage, content = items(1)).tapOn(1))
    }

    @Test
    fun `an entry that is not there cannot be touched`() {
        assertNull(live(open, content = items(1)).tapOn(3))
        assertNull(live(open, content = items(1)).tapOn(-1))
    }

    @Test
    fun `a notice makes the list inert`() {
        val popUp = MirrorPopUp("p", "Hi", PopUpFunction.VOICE_INPUT, emptyList())
        assertNull(live(open, content = items(0), popUp = popUp).tapOn(2))
    }

    // --- What a finger already on the glass may still do ---

    @Test
    fun `a redraw that changes nothing the rider aimed at keeps the touch`() {
        val far = MirrorContent.Navigation(ManeuverType.TURN_LEFT, "300 m", "Turn left", "Main Street", null)

        assertEquals(live(open, content = far).targetOf(open), live(open, content = far.copy(distance = "290 m")).targetOf(open))
    }

    /** The touch names the drawing it was made on, and the engine knows whose call that was. */
    @Test
    fun `what answers a call keeps the touch when another comes in or it is answered`() {
        val hangUp = MirrorAction(MirrorActionToken.HANG_UP, FunctionId.SELECT, MirrorSlot.PRIMARY, subject = "Ana")
        val reject = MirrorAction(MirrorActionToken.REJECT_CALL, FunctionId.BACK, MirrorSlot.LEFT, subject = "Luis")
        val answer = MirrorAction(MirrorActionToken.ACCEPT_CALL, FunctionId.SELECT, MirrorSlot.PRIMARY, subject = "Ana")

        assertEquals(live(hangUp).targetOf(hangUp), live(answer.copy(subject = "Luis")).targetOf(answer))
        assertNotEquals(live(hangUp).targetOf(hangUp), live(hangUp, mount = "another page").targetOf(hangUp))
        assertNotEquals(live(reject).targetOf(reject), live(hangUp).targetOf(hangUp))
        assertEquals(listOf(1L, 1L), listOf(hangUp, answer).map { it.drawingFor(touched = 1, latest = 2) })
        assertEquals(2L, open.drawingFor(touched = 1, latest = 2))
    }

    /** Two messages can read the same, and so can two pages. */
    @Test
    fun `another action, page, object or notice voids the touch, whatever they say`() {
        val music = open.copy(subject = "Music")
        val aimed = live(music).targetOf(music)
        val popUp = MirrorPopUp("p", "Hi", PopUpFunction.VOICE_INPUT, emptyList())

        assertNotEquals(aimed, live(music).targetOf(music.copy(token = MirrorActionToken.SEND_MESSAGE)))
        assertNotEquals(aimed, live(music, mount = "the same page, gone and back").targetOf(music))
        assertNotEquals(aimed, live(music).targetOf(music.copy(subject = "Volume")))
        assertNotEquals(aimed, live(music, popUp = popUp).targetOf(music))
    }

    // --- A list turned away from its cursor ---

    @Test
    fun `nothing acts on the entry under the cursor while it is out of sight`() {
        val send = open.copy(token = MirrorActionToken.SEND_MESSAGE, subject = "Yes")
        val page = live(send, back, content = items()).page

        assertEquals(send, ridingPadOf(page, focusInSight = true).primary)
        assertEquals(send.copy(enabled = false), ridingPadOf(page, focusInSight = false).primary)
        assertEquals("the way out stays", listOf(back), ridingPadOf(page, focusInSight = false).side)
    }

    /** Choosing a contact, Back names the contacts it would leave, and it is still the way out. */
    @Test
    fun `the way out stays also when it says what it is about`() {
        val leave = back.copy(subject = "these contacts")
        val again = back.copy(token = MirrorActionToken.RETRY_DICTATION, subject = "these contacts")
        for (exit in listOf(leave, again)) {
            val page = live(open, exit, content = items()).page

            assertEquals(listOf(exit), ridingPadOf(page, focusInSight = false).side)
        }
    }

    @Test
    fun `sending again is not offered either while what it sends is out of sight`() {
        val resend = back.copy(token = MirrorActionToken.RETRY_DICTATION, commitsHere = true, subject = "Yes")

        val page = live(resend, content = items()).page

        assertEquals(listOf(resend.copy(enabled = false)), ridingPadOf(page, focusInSight = false).side)
    }

    // --- Which action a press reaches ---

    @Test
    fun `a press reaches only an enabled action of the layer on top`() {
        val dismiss = MirrorAction(MirrorActionToken.DISMISS, FunctionId.BACK, MirrorSlot.LEFT)
        val popUp = MirrorPopUp("p", "Hi", PopUpFunction.VOICE_INPUT, listOf(dismiss))

        assertEquals(open, live(open).actionOn(FunctionId.SELECT))
        assertNull(live(open.copy(enabled = false)).actionOn(FunctionId.SELECT))
        assertNull(live(open).actionOn(FunctionId.NEXT))
        assertNull(live(open, popUp = popUp).actionOn(FunctionId.SELECT))
        assertEquals(dismiss, live(open, popUp = popUp).actionOn(FunctionId.BACK))
    }

    // --- The button pad ---

    @Test
    fun `the pad never offers a door nor the cancelling of an alert`() {
        val garage = open.copy(purpose = MirrorPurpose.TriggerGarage(com.opensab.cluster.garage.GarageReference()))

        assertNull(ridingPadOf(live(garage, back).page).primary)
        assertEquals(listOf(back), ridingPadOf(live(garage, back).page).side)
        assertNull(ridingPadOf(live(cancelCrash).page).primary)
    }

    @Test
    fun `the pad keeps every action of the page, volume apart and in a fixed order`() {
        val pad = ridingPadOf(live(up, open, back, down, mute, menu).page)

        assertEquals(open, pad.primary)
        assertEquals(listOf(back), pad.side)
        assertEquals(listOf(down, mute, up), pad.volume)
    }

    @Test
    fun `a ringing call offers answering and rejecting and nothing else`() {
        val pad = ridingPadOf(live(reject, accept, up, mute, down, menu, content = call(CallStatus.RINGING)).page)

        assertEquals(accept, pad.primary)
        assertEquals(listOf(reject), pad.side)
        assertEquals(emptyList<MirrorAction>(), pad.volume)
    }

    @Test
    fun `a call in progress offers hanging up, the way back and the volume`() {
        val pad = ridingPadOf(live(back, hangUp, up, mute, down, menu, content = call(CallStatus.ACTIVE)).page)

        assertEquals(hangUp, pad.primary)
        assertEquals(listOf(back), pad.side)
        assertEquals(listOf(down, mute, up), pad.volume)
    }

    @Test
    fun `no call left means no telephone buttons`() {
        for (content in listOf(call(CallStatus.IDLE), call(CallStatus.DISCONNECTED), MirrorContent.Lines)) {
            val pad = ridingPadOf(live(hangUp, accept.copy(enabled = false), menu, content = content).page)

            assertNull(pad.primary)
            assertEquals(emptyList<MirrorAction>(), pad.side)
        }
    }

    @Test
    fun `volume keys the page ignores are not drawn, and mute stays`() {
        val pad = ridingPadOf(live(up.copy(enabled = false), mute, down.copy(enabled = false)).page)

        assertEquals(listOf(mute), pad.volume)
    }

    @Test
    fun `a list is opened by its own entry and not by a second button`() {
        val pad = ridingPadOf(live(open, back, content = items()).page)

        assertNull(pad.primary)
        assertEquals(listOf(back), pad.side)
    }

    private val accept = MirrorAction(MirrorActionToken.ACCEPT_CALL, FunctionId.SELECT, MirrorSlot.PRIMARY)
    private val reject = MirrorAction(MirrorActionToken.REJECT_CALL, FunctionId.BACK, MirrorSlot.LEFT)
    private val hangUp = MirrorAction(MirrorActionToken.HANG_UP, FunctionId.SELECT, MirrorSlot.PRIMARY)

    private fun call(status: CallStatus) = MirrorContent.Call("Alice", "1", status)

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
    fun `the header offers the menu during a call and not while it rings`() {
        assertNull(live(reject, accept, menu, content = call(CallStatus.RINGING)).menuButton())
        assertEquals(menu, live(back, hangUp, menu, content = call(CallStatus.ACTIVE)).menuButton())
        assertEquals(menu, live(open, menu).menuButton())
    }

    @Test
    fun `the menu button is hidden at the root and under a notice`() {
        val popUp = MirrorPopUp("p", "Hi", PopUpFunction.VOICE_INPUT, emptyList())

        assertEquals(menu, live(open, menu).menuAction())
        assertNull(live(open, menu, trail = listOf("RootMenu")).menuAction())
        assertNull(live(open, menu, popUp = popUp).menuAction())
    }
}
