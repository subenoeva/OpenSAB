package com.opensab.app.debug.setup

import com.opensab.cluster.safety.CrashAlertController
import com.opensab.cluster.safety.CrashCountdownPageProvider
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.sab.protocol.projection.ActiveIndicator
import com.opensab.sab.protocol.projection.ProjectionBuffer
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupDashTest {

    private fun at(step: SetupStep, settings: AppSettings = AppSettings()) =
        SetupState.start(settings, emptySet(), sdk = 36).open(step)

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
        assertNull("Nothing is said of it either", message.spoken ?: call.spoken)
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
    fun `the copied countdown is the one the motorcycle gets`() = runTest {
        val settings = CrashAlertSettings(enabled = true, emergencyContactPhone = "600000000")
        val alert = CrashAlertController(backgroundScope, NoSms, NoCuePlayer, { settings }, { 0L })
        alert.startCountdown()

        assertEquals(CrashCountdownPageProvider(alert).render(0), frame(DashPage.COUNTDOWN, settings.normalizedCountdownSeconds()))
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

    private object NoSms : SmsSender {
        override suspend fun send(recipientNumber: String, text: String) = error("a preview sends nothing")
    }

    private fun frame(page: DashPage, seconds: Int = 15) = frameOf(page, seconds, { it.name.take(12) }, { it.name })
}
