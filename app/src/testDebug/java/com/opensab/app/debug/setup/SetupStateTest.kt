package com.opensab.app.debug.setup

import com.opensab.app.ui.permissions.PermissionId
import com.opensab.domain.nav.NavigationApp
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.SosProblem
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.VoiceVerbosity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupStateTest {

    private val everything = PermissionId.entries.toSet()
    private val customized = AppSettings(
        ridingProfile = RidingProfile.MOUNT,
        keepScreenOnWhileRiding = false,
        voiceVerbosity = VoiceVerbosity.NONE,
        inboundCallMode = InboundCallMode.IGNORE,
        autoResumeMusicOnConnect = true,
        safety = CrashAlertSettings(enabled = true, emergencyContactPhone = "600000000"),
    )

    private fun start(settings: AppSettings = AppSettings(), granted: Set<PermissionId> = emptySet()) =
        SetupState.start(settings, granted, sdk = 36)

    @Test
    fun `going through without touching anything changes nothing, by next or by skip`() {
        for (settings in listOf(AppSettings(), customized)) {
            for (move in listOf(SetupState::next, SetupState::skip)) {
                val end = generateSequence(start(settings), move).first { it.isSummary }
                assertEquals(settings, end.saved)
            }
        }
    }

    @Test
    fun `skipping drops what was touched in the step`() {
        val touched = start().open(SetupStep.MUSIC).edit { it.copy(autoResumeMusicOnConnect = true) }

        assertTrue(touched.next().saved.autoResumeMusicOnConnect)
        assertFalse(touched.skip().saved.autoResumeMusicOnConnect)
    }

    @Test
    fun `crash detection stays off unless its switch is turned on`() {
        val withContact = AppSettings(safety = CrashAlertSettings(emergencyContactPhone = "600000000"))
        val end = generateSequence(start(withContact)) { it.next() }.first { it.isSummary }

        assertFalse(end.saved.safety.enabled)
        assertEquals(emptyList<SosProblem>(), end.sosProblems)
    }

    @Test
    fun `what is already granted is not asked for, and bluetooth has no page then`() {
        val state = start(granted = everything)

        assertFalse(SetupStep.CONNECTION in state.steps)
        assertEquals(emptyList<SetupAsk>(), state.steps.flatMap { state.asks(it) })
        assertEquals(SetupStep.CONNECTION, start().steps.first())
    }

    @Test
    fun `choosing the navigation app only appears once there are two`() {
        assertFalse(SetupStep.NAVIGATION in start().steps)
        val two = SetupState.start(AppSettings(), emptySet(), 36, List(2) { NavigationApp.GOOGLE_MAPS })
        assertTrue(SetupStep.NAVIGATION in two.steps)
    }

    @Test
    fun `a refused permission lets the step go on and the summary says so once`() {
        var state = start().open(SetupStep.MUSIC).answer(SetupAsk.MUSIC_ACCESS, isGranted = false).next()
        assertEquals(SetupStep.CALLS, state.step)
        assertFalse(SetupAsk.CALLS_ACCESS in state.asks(SetupStep.CALLS))

        state = state.next().next()
        assertTrue(state.isSummary)
        assertEquals(1, state.pending.count { PermissionId.NOTIFICATION_ACCESS in it.permissions })
    }

    @Test
    fun `sms and the place are asked for only with crash detection on`() {
        val step = start().open(SetupStep.CRASH)
        assertEquals(emptyList<SetupAsk>(), step.asks(SetupStep.CRASH))

        val on = step.edit { it.copy(safety = it.safety.copy(enabled = true)) }
        assertEquals(listOf(SetupAsk.SOS, SetupAsk.SOS_PLACE), on.asks(SetupStep.CRASH))
        assertEquals(listOf(SosProblem.NO_CONTACT, SosProblem.SMS_NOT_ALLOWED), on.next().sosProblems)
    }

    @Test
    fun `the way of carrying the phone changes what it announces and never gives a silenced voice back`() {
        val pocket = { state: SetupState -> state.open(SetupStep.PHONE).edit { it.copy(ridingProfile = RidingProfile.POCKET) }.next().saved }

        assertFalse(pocket(start()).keepScreenOnWhileRiding)
        assertEquals(VoiceVerbosity.NONE, pocket(start(customized)).voiceVerbosity)
    }
}
