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
        favoriteMediaPackage = "com.example.player",
        autoResumeMusicOnConnect = true,
        safety = CrashAlertSettings(enabled = true, emergencyContactPhone = "600000000"),
    )

    private fun start(settings: AppSettings = AppSettings(), granted: Set<PermissionId> = emptySet()) =
        SetupState.start(settings, granted, sdk = 36)

    private fun SetupState.toSummary() = generateSequence(this) { it.next() }.first { it.isSummary }

    @Test
    fun `going through without touching anything changes nothing`() {
        for (settings in listOf(AppSettings(), customized)) assertEquals(settings, start(settings).toSummary().saved)
    }

    @Test
    fun `going back drops what was touched in the step`() {
        val touched = start().open(SetupStep.MUSIC).edit { it.copy(autoResumeMusicOnConnect = true) }

        assertTrue(touched.next().saved.autoResumeMusicOnConnect)
        assertFalse(touched.back().toSummary().saved.autoResumeMusicOnConnect)
    }

    @Test
    fun `crash detection stays off unless its switch is turned on`() {
        val withContact = AppSettings(safety = CrashAlertSettings(emergencyContactPhone = "600000000"))
        val end = start(withContact).toSummary()

        assertFalse(end.saved.safety.enabled)
        assertEquals(emptyList<SosProblem>(), end.sosProblems)
    }

    @Test
    fun `what is already granted is not asked for, and what only asks has no page then`() {
        val state = start(granted = everything)

        assertEquals(listOf(SetupStep.PHONE, SetupStep.MUSIC, SetupStep.CALLS, SetupStep.CRASH), state.steps)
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
    fun `a refused permission lets the step go on, and the next one that needs it knows`() {
        val state = start().open(SetupStep.MUSIC).answer(SetupAsk.MUSIC_ACCESS, isGranted = false).next()

        assertEquals(SetupStep.CALLS, state.step)
        assertTrue(state.isRefused(SetupAsk.CALLS_ACCESS))
    }

    @Test
    fun `what was granted in a step stays there as granted and is not asked for again`() {
        val state = start().open(SetupStep.RIDES).answer(SetupAsk.RIDES, isGranted = true)
        assertEquals(listOf(SetupAsk.RIDES), state.asks(SetupStep.RIDES))

        val crash = state.next().edit { it.copy(safety = it.safety.copy(enabled = true)) }
        assertEquals(listOf(SetupAsk.SOS), crash.asks(SetupStep.CRASH))
    }

    @Test
    fun `the summary only misses what something in force needs, the worst first`() {
        assertEquals(listOf(SetupAsk.BLUETOOTH, SetupAsk.MUSIC_ACCESS), start().toSummary().pending)
        assertEquals(
            listOf(SetupAsk.BLUETOOTH, SetupAsk.SOS, SetupAsk.SOS_PLACE, SetupAsk.MUSIC_ACCESS, SetupAsk.MUSIC_START),
            start(customized).toSummary().pending,
        )
        assertEquals(emptyList<SetupAsk>(), start(customized, everything).toSummary().pending)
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
        val pocket = { state: SetupState -> state.open(SetupStep.PHONE).choose(RidingProfile.POCKET).next().saved }

        assertFalse(pocket(start()).keepScreenOnWhileRiding)
        assertEquals(VoiceVerbosity.NONE, pocket(start(customized)).voiceVerbosity)
    }

    @Test
    fun `a profile proposes how much it speaks until it is chosen by hand`() {
        val phone = start().open(SetupStep.PHONE).choose(RidingProfile.MOUNT)
        assertEquals(VoiceVerbosity.STANDARD, phone.draft.voiceVerbosity)
        assertEquals(VoiceVerbosity.ADVANCED, phone.choose(RidingProfile.POCKET).draft.voiceVerbosity)

        val silent = phone.choose(VoiceVerbosity.NONE).choose(RidingProfile.POCKET).next()
        assertEquals(VoiceVerbosity.NONE, silent.saved.voiceVerbosity)
        assertFalse(silent.saved.keepScreenOnWhileRiding)
    }
}
