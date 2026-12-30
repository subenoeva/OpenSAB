package com.opensab.sab.session.projection

import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.FirmwareVersion
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleFramePolicyTest {

    private val policy = VehicleFramePolicy(AsciiFoldingTextSanitizer())

    private val segments = VehicleCapabilities(segmentDisplay = true)

    private val colour = VehicleCapabilities.Permissive

    @Test
    fun `folds every background to pure black on a segment cluster`() {
        val frame = TestFrames.music(1, "Music", "Title", "Artist", playing = true)

        val adapted = policy.adapt(frame, segments) as ProjectionFrame.LiveScreen

        assertEquals(ColorId.PURE_BLACK, adapted.headerBgColorId)
        assertEquals(ColorId.PURE_BLACK, adapted.bodyBgColorId)
        assertEquals(ColorId.PURE_BLACK, adapted.contentBgColorId)
    }

    @Test
    fun `folds every foreground to pure white on a segment cluster`() {
        val frame = TestFrames.music(1, "Music", "Title", "Artist", playing = true)

        val adapted = policy.adapt(frame, segments) as ProjectionFrame.LiveScreen

        assertEquals(ColorId.PURE_WHITE, adapted.contentTextColorIdLine1)
        // GREY_LIGHT in the preset. Folding it by luminance would send it to black on a black
        // background and the artist line would vanish; role decides, not brightness.
        assertEquals(ColorId.PURE_WHITE, adapted.contentTextColorIdLine2)
        assertEquals(ColorId.PURE_WHITE, adapted.leftActionContentIconTintColorId)
    }

    @Test
    fun `preserves an absent optional colour instead of inventing one`() {
        val frame = TestFrames.idle(1)

        val adapted = policy.adapt(frame, segments) as ProjectionFrame.LiveScreen

        // putIdOrOmit makes an absent optional disappear from the buffer entirely, so turning a
        // null into PURE_WHITE would shift every field after it and the BTU would reject the frame.
        assertNull(adapted.leftActionBgColorId)
        assertNull(adapted.rightActionContentIconTintColorId)
    }

    @Test
    fun `leaves a colour panel frame byte for byte identical`() {
        val frame = TestFrames.music(7, "Music", "Café Tacvba", "Ingrata", playing = false)

        val adapted = policy.adapt(frame, colour)

        assertEquals(frame, adapted)
    }

    @Test
    fun `sanitises every text field of a live screen on a segment cluster`() {
        val frame = TestFrames.music(1, "Music", "Café Tacvba", "Ingratá", playing = true)

        val adapted = policy.adapt(frame, segments) as ProjectionFrame.LiveScreen

        assertEquals("Cafe Tacvba", adapted.contentTextLine1)
        assertEquals("Ingrata", adapted.contentTextLine2)
    }

    @Test
    fun `nulls the colour when text is empty or absent`() {
        val frame = TestFrames.idle(1)

        val adapted = policy.adapt(frame, segments) as ProjectionFrame.LiveScreen

        assertEquals("", adapted.contentTextLine1)
        assertNull(adapted.contentTextColorIdLine1)
        assertEquals("", adapted.contentTextLine2)
        assertNull(adapted.contentTextColorIdLine2)
    }

    @Test
    fun `an idle frame still encodes instead of throwing`() {
        val frame = TestFrames.idle(1)

        val adapted = policy.adapt(frame, segments)

        // putTlvText requires the ColorId to be absent exactly when the text is. Without pairing
        // the two, an empty string with a color blows up the encoder mid-render.
        adapted.encode()
    }

    @Test
    fun `folds a menu screen the same way`() {
        val frame = ProjectionFrame.MenuScreen(
            requestId = 3,
            headerBgColorId = ColorId.BLUE_DARK,
            headerText = "Menú",
            headerTextColorId = ColorId.PURE_WHITE,
            bodyBgColorId = ColorId.GREY_DARK,
            upActionIconId = IconId.IC_NONE,
            upActionIconTintColorId = ColorId.ORANGE_LIGHT,
            downActionIconId = IconId.IC_NONE,
            downActionIconTintColorId = null,
            leftActionIconId = IconId.IC_NONE,
            leftActionIconTintColorId = null,
            rightActionIconId = IconId.IC_NONE,
            rightActionIconTintColorId = null,
            contentIconId = IconId.IC_NONE,
            contentIconTintColorId = null,
            contentTextLine1 = "Música",
            contentTextColorIdLine1 = ColorId.GREEN_LIGHT,
            contentTextLine2 = null,
            contentTextColorIdLine2 = null
        )

        val adapted = policy.adapt(frame, segments) as ProjectionFrame.MenuScreen

        assertEquals("Menu", adapted.headerText)
        assertEquals("Musica", adapted.contentTextLine1)
        assertEquals(ColorId.PURE_BLACK, adapted.headerBgColorId)
        assertEquals(ColorId.PURE_BLACK, adapted.bodyBgColorId)
        assertEquals(ColorId.PURE_WHITE, adapted.upActionIconTintColorId)
        assertEquals(ColorId.PURE_WHITE, adapted.contentTextColorIdLine1)
        assertNull(adapted.downActionIconTintColorId)
    }

    @Test
    fun `folds a popup screen to monochrome and ascii`() {
        val frame = ProjectionFrame.PopUp(
            requestId = 4,
            bgColorId = ColorId.BLUE_DARK,
            iconId = IconId.INCOMING_CALL,
            iconTintColorId = ColorId.GREEN_LIGHT,
            text = "Llamada de José",
            textColorId = ColorId.PURE_WHITE
        )

        val adapted = policy.adapt(frame, segments) as ProjectionFrame.PopUp

        assertEquals("Llamada de Jose", adapted.text)
        assertEquals(ColorId.PURE_BLACK, adapted.bgColorId)
        assertEquals(ColorId.PURE_WHITE, adapted.iconTintColorId)
        assertEquals(ColorId.PURE_WHITE, adapted.textColorId)
    }

    @Test
    fun `leaves control packets alone`() {
        val indicators = ProjectionFrame.ActiveIndicators(requestId = 9, indicatorMask = 0x05)
        val sabMode = ProjectionFrame.RequestSabMode(requestId = 10)
        val dismiss = ProjectionFrame.DismissModal(requestId = 11)

        assertEquals(indicators, policy.adapt(indicators, segments))
        assertEquals(sabMode, policy.adapt(sabMode, segments))
        assertEquals(dismiss, policy.adapt(dismiss, segments))
    }

    @Test
    fun `sanitizeMessage folds popup text for a segment cluster only`() {
        assertEquals("Cafe", policy.sanitizeMessage("Café", segments))
        assertEquals("Café", policy.sanitizeMessage("Café", colour))
    }

    @Test
    fun `hands the frame's text to the sanitizer with the cluster's segment flag`() {
        val observedFlags = mutableListOf<Boolean>()
        val customSanitizer = TextSanitizer { text, segmentDisplay ->
            observedFlags.add(segmentDisplay)
            text
        }
        val customPolicy = VehicleFramePolicy(customSanitizer)
        val frame = TestFrames.music(1, "Music", "Café Tacvba", "Ingratá", playing = true)

        customPolicy.adapt(frame, segments)

        assertEquals(listOf(true, true, true), observedFlags)
    }

    private val measured = VehicleCapabilities.from(
        KnownVehicle(
            macAddress = "02:00:00:12:34:56",
            displayName = "test",
            vehicleInfo = VehicleInformation(
                0x01, byteArrayOf(0x07), SwitchType.TYPE_B, 0x01, "0536", DestinationId.EU
            ),
            firmwareVersion = FirmwareVersion("10", "01")
        )
    )

    private fun ProjectionFrame.LiveScreen.withLines(
        line1: String?,
        line2: String?,
        icon: IconId = IconId.IC_NONE
    ) = copy(
        contentIconId = icon,
        contentIconTintColorId = ColorId.PURE_WHITE.takeIf { icon != IconId.IC_NONE },
        contentTextLine1 = line1,
        contentTextColorIdLine1 = ColorId.PURE_WHITE.takeIf { !line1.isNullOrEmpty() },
        contentTextLine2 = line2,
        contentTextColorIdLine2 = ColorId.GREY_LIGHT.takeIf { !line2.isNullOrEmpty() }
    )

    @Test
    fun `a measured cluster gets composed accents and no glyph it cannot paint`() {
        val frame = TestFrames.music(1, "Mu\u0301sica", "Cafe\u0301 ⇨ Bar", "A\nB", playing = true)

        val adapted = policy.adapt(frame, measured) as ProjectionFrame.LiveScreen

        assertEquals("M\u00FAsica", adapted.headerText)
        assertEquals("Caf\u00E9 → Bar", adapted.contentTextLine1)
        assertEquals("A B", adapted.contentTextLine2)
        assertEquals(frame.headerBgColorId, adapted.headerBgColorId)
    }

    @Test
    fun `a colour cluster nobody measured keeps receiving the text as it was written`() {
        val frame = TestFrames.music(1, "Mu\u0301sica", "Cafe\u0301 ⇨ Bar", "A\nB", playing = true)

        assertEquals(frame, policy.adapt(frame, colour))
    }

    @Test
    fun `a second line without a first one moves up on any cluster`() {
        val frame = TestFrames.idle(1).withLines(line1 = "", line2 = "Artist")

        for (caps in listOf(measured, colour, segments)) {
            val adapted = policy.adapt(frame, caps) as ProjectionFrame.LiveScreen

            assertEquals("Artist", adapted.contentTextLine1)
            assertEquals(if (caps.supportsColor) ColorId.GREY_LIGHT else ColorId.PURE_WHITE, adapted.contentTextColorIdLine1)
            assertNull(adapted.contentTextLine2)
            assertNull(adapted.contentTextColorIdLine2)
            adapted.encode()
        }
    }

    @Test
    fun `a first line emptied by the clean-up gives its place to the second`() {
        val frame = TestFrames.idle(1).withLines(line1 = "\u0301", line2 = "Artist")

        val adapted = policy.adapt(frame, measured) as ProjectionFrame.LiveScreen

        assertEquals("Artist", adapted.contentTextLine1)
        assertNull(adapted.contentTextLine2)
    }

    @Test
    fun `a menu never sends a second line alone either`() {
        val frame = ProjectionFrame.MenuScreen(
            requestId = 3,
            headerBgColorId = ColorId.BLUE,
            headerText = "Menu",
            headerTextColorId = ColorId.PURE_WHITE,
            bodyBgColorId = ColorId.BLUE,
            upActionIconId = IconId.IC_NONE,
            upActionIconTintColorId = null,
            downActionIconId = IconId.IC_NONE,
            downActionIconTintColorId = null,
            leftActionIconId = IconId.IC_NONE,
            leftActionIconTintColorId = null,
            rightActionIconId = IconId.IC_NONE,
            rightActionIconTintColorId = null,
            contentIconId = IconId.IC_NONE,
            contentIconTintColorId = null,
            contentTextLine1 = null,
            contentTextColorIdLine1 = null,
            contentTextLine2 = "Status",
            contentTextColorIdLine2 = ColorId.PURE_WHITE
        )

        val adapted = policy.adapt(frame, measured) as ProjectionFrame.MenuScreen

        assertEquals("Status", adapted.contentTextLine1)
        assertEquals(ColorId.PURE_WHITE, adapted.contentTextColorIdLine1)
        assertNull(adapted.contentTextLine2)
        assertNull(adapted.contentTextColorIdLine2)
    }

    @Test
    fun `accents are composed before the thirty bytes are counted`() {
        val frame = TestFrames.idle(1).withLines(line1 = "e\u0301".repeat(20), line2 = null)

        val encoded = policy.adapt(frame, measured).encode()

        // Fifteen two-byte letters fill the line exactly; decomposed, only ten would have fitted.
        assertTrue(String(encoded, Charsets.UTF_8).contains("\u00E9".repeat(15)))
        assertFalse(String(encoded, Charsets.UTF_8).contains("\u00E9".repeat(16)))
    }

    @Test
    fun `a popup is cut at ninety bytes without splitting a letter`() {
        val frame = ProjectionFrame.PopUp(
            requestId = 4,
            bgColorId = ColorId.PURE_BLACK,
            iconId = IconId.DA_TURN_LEFT,
            iconTintColorId = ColorId.PURE_WHITE,
            text = "a" + "\u00E9".repeat(60),
            textColorId = ColorId.PURE_WHITE
        )

        val encoded = policy.adapt(frame, measured).encode()

        // One byte of "a" leaves 89: forty-four whole letters, and the odd byte stays unused.
        assertEquals(89, encoded[5].toInt())
        assertEquals("a" + "\u00E9".repeat(44), String(encoded, 6, 89, Charsets.UTF_8))
    }

    @Test
    fun `a popup drops the icon its slot leaves blank`() {
        fun popUp(icon: IconId) = ProjectionFrame.PopUp(
            requestId = 4,
            bgColorId = ColorId.PURE_BLACK,
            iconId = icon,
            iconTintColorId = ColorId.PURE_WHITE,
            text = "Text",
            textColorId = ColorId.PURE_WHITE
        )

        val blank = policy.adapt(popUp(IconId.INCOMING_CALL), measured) as ProjectionFrame.PopUp
        val drawn = policy.adapt(popUp(IconId.DA_FLAG_B), measured)

        assertEquals(IconId.IC_NONE, blank.iconId)
        assertNull(blank.iconTintColorId)
        assertEquals(popUp(IconId.DA_FLAG_B), drawn)
        assertEquals(popUp(IconId.INCOMING_CALL), policy.adapt(popUp(IconId.INCOMING_CALL), colour))
    }

    @Test
    fun `no direction mark reaches any cluster`() {
        val live = TestFrames.music(1, "\u200EMusic", "\u2068Title\u2069", "\u202AArtist\u202C", playing = true)
        val popUp = ProjectionFrame.PopUp(
            requestId = 4,
            bgColorId = ColorId.PURE_BLACK,
            iconId = IconId.DA_TURN_LEFT,
            iconTintColorId = ColorId.PURE_WHITE,
            text = "\u2067Text\u2069",
            textColorId = ColorId.PURE_WHITE
        )

        for (caps in listOf(measured, colour, segments)) {
            val adapted = policy.adapt(live, caps) as ProjectionFrame.LiveScreen

            assertEquals("Music", adapted.headerText)
            assertEquals("Title", adapted.contentTextLine1)
            assertEquals("Artist", adapted.contentTextLine2)
            assertEquals("Text", (policy.adapt(popUp, caps) as ProjectionFrame.PopUp).text)
        }
    }

    @Test
    fun `direction marks take none of the thirty bytes`() {
        val letters = "abcdefghijklmnopqrstuvwxyzABCD"
        val frame = TestFrames.idle(1).withLines(line1 = "\u2068$letters\u2069", line2 = null)

        val encoded = String(policy.adapt(frame, colour).encode(), Charsets.UTF_8)

        assertEquals(letters, encoded.filter { it in letters })
    }

    @Test
    fun `a line made only of direction marks counts as empty`() {
        val frame = TestFrames.idle(1).withLines(line1 = "\u2068\u2069", line2 = "Artist")

        val adapted = policy.adapt(frame, colour) as ProjectionFrame.LiveScreen

        assertEquals("Artist", adapted.contentTextLine1)
        assertNull(adapted.contentTextLine2)
    }
}
