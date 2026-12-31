package com.opensab.sab.session.projection


import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.CommandId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.FirmwareVersion
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PolicyScreenProjectorTest {

    private val delegate = RecordingScreenProjector()
    private val holder = VehicleCapabilitiesHolder()
    private val projector = PolicyScreenProjector(
        delegate = delegate,
        policy = VehicleFramePolicy(AsciiFoldingTextSanitizer()),
        holder = holder
    )

    private fun connect(
        cluster: ClusterDisplay,
        seriesCode: String = "0583",
        firmware: FirmwareVersion? = null,
        displayCapability: ByteArray = byteArrayOf(0x07)
    ) {
        holder.adopt(
            KnownVehicle(
                macAddress = "02:00:00:12:34:56",
                displayName = "test",
                vehicleInfo = VehicleInformation(
                    vehicleType = 0x01,
                    displayCapability = displayCapability,
                    switchType = SwitchType.TYPE_B,
                    categoryId = 0x01,
                    seriesCode = seriesCode,
                    destinationId = DestinationId.EU
                ),
                firmwareVersion = firmware,
                clusterDisplay = cluster
            )
        )
    }

    @Test
    fun `degrades the frame before the delegate ever sees it`() = runBlocking {
        connect(ClusterDisplay.SEGMENT)

        projector.updateBaseScreen(TestFrames.music(1, "Music", "Café", "Artist", playing = true))

        val written = delegate.frames.single() as ProjectionFrame.LiveScreen
        assertEquals("Cafe", written.contentTextLine1)
        assertEquals(ColorId.PURE_BLACK, written.headerBgColorId)
    }

    @Test
    fun `passes a colour cluster frame through untouched`() = runBlocking {
        connect(ClusterDisplay.COLOR)
        val frame = TestFrames.music(1, "Music", "Café", "Artist", playing = true)

        projector.updateBaseScreen(frame)

        assertEquals(frame, delegate.frames.single())
    }

    @Test
    fun `a cluster without pages is written none`() = runBlocking {
        connect(ClusterDisplay.COLOR, displayCapability = byteArrayOf(0x01))

        val result = projector.updateBaseScreen(TestFrames.music(1, "Music", "Café", "Artist", playing = true))

        assertEquals(true, result.exceptionOrNull() is UnsupportedByClusterException)
        assertEquals(emptyList<ProjectionFrame>(), delegate.frames)
    }

    @Test
    fun `a cluster that declares nothing is written pages`() = runBlocking {
        connect(ClusterDisplay.COLOR, displayCapability = byteArrayOf())

        val result = projector.updateBaseScreen(TestFrames.music(1, "Music", "Café", "Artist", playing = true))

        assertEquals(true, result.isSuccess)
        assertEquals(1, delegate.frames.size)
    }

    @Test
    fun `it passes both supersede calls on`() {
        projector.supersedeBaseScreen()
        projector.supersedePopUp()

        assertEquals(1, delegate.supersededBaseScreens)
        assertEquals(1, delegate.supersededPopUps)
    }

    /** From the projector down to the wire: each call reaches its own command and no other. */
    @Test
    fun `the real projector supersedes the page and the popup separately`() {
        val gateway = object : ControlPointGateway by DefaultControlPointGateway() {
            val superseded = mutableListOf<CommandId>()
            override fun supersede(commandId: CommandId) {
                superseded += commandId
            }
        }
        val real = DefaultScreenProjector(RequestIdGenerator(), gateway)

        real.supersedeBaseScreen()
        real.supersedePopUp()

        assertEquals(listOf(CommandId.MYSTERY_BOX, CommandId.POP_UP), gateway.superseded)
    }

    @Test
    fun `the bottom strip is adapted to the cluster like any other frame`() = runBlocking {
        connect(ClusterDisplay.COLOR, seriesCode = "0536", firmware = FirmwareVersion("10", "01"))
        val strip = ProjectionFrame.PopUp(
            requestId = 1,
            bgColorId = ColorId.GREEN_DARK,
            iconId = IconId.NAVIGATION,
            iconTintColorId = ColorId.PURE_WHITE,
            text = "200 m ▶",
            textColorId = ColorId.PURE_WHITE
        )

        projector.showBottomStrip(strip)

        assertEquals(strip.copy(iconId = IconId.IC_NONE, iconTintColorId = null, text = "200 m >"), delegate.strips.single())
    }

    @Test
    fun `degrades nothing before a motorcycle has been adopted`() = runBlocking {
        val frame = TestFrames.music(1, "Music", "Café", "Artist", playing = true)

        projector.updateBaseScreen(frame)

        assertEquals(frame, delegate.frames.single())
    }

    @Test
    fun `sanitises the message of a popup it still forwards`() = runBlocking {
        connect(ClusterDisplay.SEGMENT)

        projector.postPopUp(QueuedPopUp(id = "p1", message = "Llamada de José", icon = IconId.INCOMING_CALL))

        // The decorator only cleans the text. Whether a segment cluster gets a modal at all is
        // PopupManager's call, because that is where the modal's lifetime lives.
        assertEquals("Llamada de Jose", delegate.popUps.single().message)
    }

    @Test
    fun `forwards everything else to the delegate unchanged`() = runBlocking {
        connect(ClusterDisplay.SEGMENT)

        projector.updateActiveIndicators(0x05)
        projector.dismissActivePopUp()

        assertEquals(listOf(0x05), delegate.indicatorMasks)
        assertEquals(1, delegate.dismissCount)
    }

    @Test
    fun `a color cluster projects frame without throwing and keeps original text and colors`() = runBlocking {
        connect(ClusterDisplay.COLOR, seriesCode = "ZZZZ")

        val frame = TestFrames.music(1, "Music", "Canción de Prueba", "Artista", playing = true)
        projector.updateBaseScreen(frame)

        val written = delegate.frames.single() as ProjectionFrame.LiveScreen
        assertEquals("Canción de Prueba", written.contentTextLine1)
        assertEquals("Artista", written.contentTextLine2)
        assertEquals(frame.headerBgColorId, written.headerBgColorId)
    }

    @Test
    fun `a color cluster keeps popup message diacritics intact without throwing`() = runBlocking {
        connect(ClusterDisplay.COLOR, seriesCode = "9999")
        projector.postPopUp(QueuedPopUp(id = "p-test", message = "Presión de Aceite", icon = IconId.DFU_WARNING))
        assertEquals("Presión de Aceite", delegate.popUps.single().message)
    }

    @Test
    fun `a popup icon the measured cluster leaves blank is not sent`() = runBlocking {
        connect(ClusterDisplay.COLOR, seriesCode = "0536", firmware = FirmwareVersion("10", "01"))

        projector.postPopUp(QueuedPopUp(id = "call", message = "Jose\u0301", icon = IconId.INCOMING_CALL))
        projector.postPopUp(QueuedPopUp(id = "turn", message = "Left", icon = IconId.DA_TURN_LEFT))

        assertEquals(listOf(false, true), delegate.popUps.map { it.iconVisible })
        assertEquals("Jos\u00E9", delegate.popUps.first().message)
    }

    @Test
    fun `an unmeasured cluster is still sent every popup icon`() = runBlocking {
        connect(ClusterDisplay.COLOR)

        projector.postPopUp(QueuedPopUp(id = "call", message = "José", icon = IconId.INCOMING_CALL))

        assertEquals(true, delegate.popUps.single().iconVisible)
    }

    @Test
    fun `a segment cluster is greeted without colours or accents`() = runBlocking {
        connect(ClusterDisplay.SEGMENT)

        assertEquals(true, projector.showWelcome(welcomeScreen(1, "Verbindung läuft")).isSuccess)

        val welcome = delegate.welcomes.single() as ProjectionFrame.MenuScreen
        assertEquals(ColorId.PURE_BLACK, welcome.headerBgColorId)
        assertEquals(ColorId.PURE_BLACK, welcome.bodyBgColorId)
        assertEquals("OpenSAB", welcome.contentTextLine1)
        assertEquals(true, welcome.contentTextLine2.orEmpty().let { it.startsWith("Verbindung l") && it.all { c -> c.code < 128 } })
        assertEquals(emptyList<ProjectionFrame>(), delegate.frames)
    }

    @Test
    fun `a cluster without pages is not greeted`() = runBlocking {
        connect(ClusterDisplay.COLOR, displayCapability = byteArrayOf(0x01))

        val result = projector.showWelcome(welcomeScreen(1, "Connecting"))

        assertEquals(true, result.exceptionOrNull() is UnsupportedByClusterException)
        assertEquals(emptyList<ProjectionFrame>(), delegate.welcomes)
    }

    private val popUp = PopUpContent(
        text = "Jose\u0301 \u200E",
        background = ColorId.GREY_LIGHT,
        icon = IconId.INCOMING_CALL,
        left = PopUpButton(IconId.POPUP_HANGUP, ColorId.NEGATIVE)
    )

    @Test
    fun `a popup is cleaned and loses the icon the cluster leaves blank`() = runBlocking {
        connect(ClusterDisplay.COLOR, seriesCode = "0536", firmware = FirmwareVersion("10", "01"))

        assertEquals(true, projector.showPopUp(PopUpFunction.CALL, popUp).isSuccess)
        assertEquals(true, projector.showPopUp(PopUpFunction.NAVIGATION, popUp.copy(text = "Left", icon = IconId.DA_TURN_LEFT)).isSuccess)

        val (call, turn) = delegate.shownPopUps.map { it!! }
        assertEquals(PopUpFunction.CALL, call.first)
        assertEquals("Jos\u00E9", call.second.text.trim())
        assertEquals(IconId.IC_NONE, call.second.icon)
        assertEquals(popUp.left, call.second.left)
        assertEquals(IconId.DA_TURN_LEFT, turn.second.icon)
    }

    @Test
    fun `an unmeasured cluster is sent the popup with its accents and its icon`() = runBlocking {
        connect(ClusterDisplay.COLOR)

        projector.showPopUp(PopUpFunction.CALL, popUp.copy(text = "Jos\u00E9"))

        assertEquals(popUp.copy(text = "Jos\u00E9"), delegate.shownPopUps.single()?.second)
    }

    @Test
    fun `a popup with nothing left to read is not written`() = runBlocking {
        connect(ClusterDisplay.COLOR)

        val result = projector.showPopUp(PopUpFunction.CALL, popUp.copy(text = "\u200E\u200F"))

        assertEquals(true, result.isFailure)
        assertEquals(emptyList<Any?>(), delegate.shownPopUps)
    }
}
