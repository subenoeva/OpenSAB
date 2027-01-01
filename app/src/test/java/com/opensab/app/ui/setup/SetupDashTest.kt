package com.opensab.app.ui.setup

import com.opensab.app.ui.common.DpadDirection
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.cluster.text.englishRouteWriter
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.ProjectionBuffer
import com.opensab.sab.protocol.projection.ProjectionFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupDashTest {

    private fun at(step: SetupStep, settings: AppSettings = AppSettings()) =
        SetupState.start(settings, missing = PermissionId.entries.toSet()).open(step)

    private fun SetupState.pageFor(interruption: Interruption = Interruption.MESSAGE) = scene(interruption)?.page

    @Test
    fun `the dash follows what is chosen for messages and calls`() {
        val calls = at(SetupStep.CALLS)
        fun messages(mode: InboundMessageMode) = calls.edit { it.copy(inboundMessageMode = mode) }

        assertEquals(DashPage.MESSAGE_ASKED, messages(InboundMessageMode.PROMPT).pageFor())
        assertEquals(DashPage.MESSAGE_READ, messages(InboundMessageMode.READ_DIRECTLY).pageFor())
        assertEquals(DashPage.CALL, calls.pageFor(Interruption.CALL))
    }

    @Test
    fun `what is not let through keeps the page and lights its icon`() {
        val quiet = at(SetupStep.CALLS, AppSettings(inboundCallMode = InboundCallMode.IGNORE, inboundMessageMode = InboundMessageMode.IGNORE))

        val message = quiet.scene(Interruption.MESSAGE)!!
        val call = quiet.scene(Interruption.CALL)!!
        assertEquals(listOf(DashPage.MUSIC, DashPage.MUSIC), listOf(message.page, call.page))
        assertTrue(ActiveIndicator.MESSAGE in message.indicators && ActiveIndicator.PHONE in call.indicators)
    }

    @Test
    fun `a refused permission empties the page that needed it`() {
        assertEquals(DashPage.MUSIC_UNKNOWN, at(SetupStep.MUSIC).answer(SetupAsk.MUSIC_ACCESS, isGranted = false).pageFor())
        assertEquals(DashPage.WEATHER_EMPTY, at(SetupStep.RIDES).answer(SetupAsk.RIDES, isGranted = false).pageFor())
    }

    @Test
    fun `music that starts by itself needs an app to start`() {
        val on = at(SetupStep.MUSIC, AppSettings(autoResumeMusicOnConnect = true))

        assertEquals(DashPage.MUSIC_PAUSED, on.pageFor())
        assertEquals(DashPage.MUSIC, on.edit { it.copy(favoriteMediaPackage = "com.example.player") }.pageFor())
    }

    @Test
    fun `the countdown is only seen with crash detection on`() {
        assertEquals(DashPage.MUSIC, at(SetupStep.CRASH).pageFor())
        assertEquals(DashPage.COUNTDOWN, at(SetupStep.CRASH, AppSettings(safety = CrashAlertSettings(enabled = true))).pageFor())
    }

    @Test
    fun `an approximate place still gives a forecast`() {
        val rough = at(SetupStep.RIDES).answer(SetupAsk.RIDES, isGranted = false).copy(missing = setOf(PermissionId.LOCATION_RIDES))
        assertEquals(DashPage.WEATHER, rough.pageFor())
    }

    @Test
    fun `the turns are seen unless they are off or cannot arrive`() {
        val step = at(SetupStep.NAVIGATION)

        assertEquals(DashPage.ROUTE, step.pageFor())
        assertEquals(DashPage.MUSIC_UNKNOWN, step.answer(SetupAsk.MUSIC_ACCESS, isGranted = false).pageFor())
        assertEquals(DashPage.MUSIC, step.edit { it.copy(interceptGpsNotifications = false) }.pageFor())
    }

    @Test
    fun `a call that Android will not let it answer does not say right answers`() {
        val refused = at(SetupStep.CALLS).answer(SetupAsk.ANSWERING, isGranted = false)

        assertEquals(DpadDirection.LEFT, refused.scene(Interruption.CALL)?.key)
        val overlay = refused.copy(missing = refused.missing - PermissionId.DRAW_OVERLAYS)
        assertEquals("the phone app can open its screen", DpadDirection.RIGHT, overlay.scene(Interruption.CALL)?.key)
    }

    /** The motorcycle rejects or cuts what does not fit, and the preview would be showing something it cannot. */
    @Test
    fun `every page is one the motorcycle can be sent, with its samples whole`() {
        for (page in DashPage.entries) {
            val frame = frame(page)
            assertTrue(page.name, frame.encode().isNotEmpty())
            val lines = when (frame) {
                is ProjectionFrame.LiveScreen -> listOf(frame.contentTextLine1, frame.contentTextLine2)
                is ProjectionFrame.MenuScreen -> listOf(frame.contentTextLine1, frame.contentTextLine2)
                else -> error("$page is not a page")
            }
            for (line in lines) assertTrue("$page: $line", (line.orEmpty().toByteArray().size) <= ProjectionBuffer.MAX_TEXT_BYTES)
        }
    }

    private val samples = DashSamples("Shall we stop for fuel?", "High Street")

    private fun frame(page: DashPage) = frameOf(page, 15, samples, { it.name.take(12) }, { it.name }, englishRouteWriter)
}
