package com.opensab.app.ui.setup

import com.opensab.app.R
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.safety.SosProblem
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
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
        SetupState.start(settings, missing = everything - granted)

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

        assertEquals(listOf(SetupStep.PHONE, SetupStep.MUSIC, SetupStep.NAVIGATION, SetupStep.CALLS, SetupStep.CRASH), state.steps)
        assertEquals(emptyList<SetupAsk>(), state.steps.flatMap { state.asks(it) })
        assertEquals(SetupStep.CONNECTION, start().steps.first())
    }

    @Test
    fun `a refused permission lets the step go on, and the next one that needs it knows`() {
        val state = start().open(SetupStep.MUSIC).answer(SetupAsk.MUSIC_ACCESS, isGranted = false).next()

        assertEquals(SetupStep.NAVIGATION, state.step)
        assertTrue(state.isRefused(SetupAsk.CALLS_ACCESS))
    }

    @Test
    fun `what was granted in a step stays there as granted and is not asked for again`() {
        val state = start(granted = SetupAsk.RIDES.permissions - PermissionId.LOCATION_RIDES).open(SetupStep.RIDES).copy(missing = everything - SetupAsk.RIDES.permissions).answer(SetupAsk.RIDES, isGranted = true)
        assertEquals(listOf(SetupAsk.RIDES), state.asks(SetupStep.RIDES))

        val crash = state.next().edit { it.copy(safety = it.safety.copy(enabled = true)) }
        assertEquals(listOf(SetupAsk.SOS), crash.asks(SetupStep.CRASH))
    }

    @Test
    fun `the summary only misses what something in force needs, the worst first`() {
        assertEquals(listOf(SetupAsk.BLUETOOTH, SetupAsk.MUSIC_ACCESS, SetupAsk.ANSWERING), start().toSummary().pending)
        assertEquals(
            listOf(SetupAsk.BLUETOOTH, SetupAsk.SOS, SetupAsk.SOS_PLACE, SetupAsk.BATTERY, SetupAsk.MUSIC_ACCESS, SetupAsk.MUSIC_START),
            start(customized).toSummary().pending,
        )
        assertEquals(emptyList<SetupAsk>(), start(customized, everything).toSummary().pending)
    }

    @Test
    fun `a restricted battery is missed once, for the crashes or for the pocket`() {
        val granted = everything - PermissionId.BATTERY_UNRESTRICTED
        fun end(profile: RidingProfile, crashes: Boolean) =
            start(AppSettings(ridingProfile = profile, safety = CrashAlertSettings(enabled = crashes)), granted).toSummary()

        assertEquals(emptyList<SetupAsk>(), end(RidingProfile.MOUNT, crashes = false).pending)
        for ((profile, crashes) in listOf(RidingProfile.MOUNT to true, RidingProfile.POCKET to true, RidingProfile.POCKET to false)) {
            assertEquals(listOf(SetupAsk.BATTERY), end(profile, crashes).pending)
        }
        assertEquals(R.string.settings_safety_battery_title, end(RidingProfile.POCKET, crashes = true).costOf(SetupAsk.BATTERY))
        assertEquals(R.string.setup_cost_battery, end(RidingProfile.POCKET, crashes = false).costOf(SetupAsk.BATTERY))
    }

    @Test
    fun `without the notifications the calls of the phone still get through, where Android tells of them`() {
        fun texts(state: SetupState) = state.open(SetupStep.CALLS).answer(SetupAsk.CALLS_ACCESS, isGranted = false)
            .run { listOf(costOf(SetupAsk.MUSIC_ACCESS), costOf(SetupAsk.CALLS_ACCESS), scene(Interruption.CALL)!!.caption) }
        val nothing = listOf(R.string.setup_cost_access, R.string.setup_cost_access, R.string.setup_scene_nothing_arrives)
        val answering = setOf(PermissionId.ANSWER_CALLS)

        assertEquals(List(3) { R.string.setup_only_nameless_calls }, texts(start(granted = answering)))
        assertEquals(nothing, texts(start()))
        assertEquals("before Android 12", nothing, texts(start(granted = answering).copy(canReadCalls = false)))
        val hidden = start(AppSettings(inboundCallMode = InboundCallMode.IGNORE), granted = answering)
        assertEquals(R.string.setup_scene_nothing_arrives, texts(hidden).last())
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

    @Test
    fun `answering calls is asked for while they are shown, and missed only if nothing else will do`() {
        val calls = start().open(SetupStep.CALLS)
        assertTrue(SetupAsk.ANSWERING in calls.asks(SetupStep.CALLS))
        assertFalse(SetupAsk.ANSWERING in calls.edit { it.copy(inboundCallMode = InboundCallMode.IGNORE) }.asks(SetupStep.CALLS))
        assertFalse(SetupAsk.ANSWERING in start(granted = setOf(PermissionId.DRAW_OVERLAYS)).toSummary().pending)
    }

    @Test
    fun `it goes on from the page it was left on, or from the next one that has something to say`() {
        val pages = generateSequence(start()) { it.next() }.take(start().steps.size + 2).toList()
        for (page in pages) assertEquals(page.page, start().at(page.placeName).page)
        assertEquals("granted meanwhile", SetupStep.PHONE, start(granted = everything).at("CONNECTION").step)
        assertEquals("granted meanwhile", SetupStep.CRASH, start(granted = everything).at("RIDES").step)
        assertEquals("of another version", 0, start().at("GARAGE").page)
    }

    @Test
    fun `the summary promises of the rides only what the location gives now`() {
        fun summary(vararg missing: PermissionId) = SetupState.start(AppSettings(), missing.toSet()).ridesSummary

        assertEquals(R.string.setup_sum_rides, summary())
        assertEquals(R.string.setup_sum_rides_rough, summary(PermissionId.LOCATION_RIDES))
        assertEquals("allowed, with the location of the phone off", R.string.setup_sum_rides_none, summary(PermissionId.LOCATION_SERVICES))
        assertEquals(R.string.setup_sum_rides_none, summary(PermissionId.LOCATION_RIDES, PermissionId.LOCATION_WEATHER))
    }

    @Test
    fun `what changes elsewhere is taken without losing what was touched here`() {
        val touched = start().open(SetupStep.CALLS).edit { it.copy(inboundCallMode = InboundCallMode.IGNORE) }
        val now = touched.settingsAre(AppSettings(autoConnect = false, inboundMessageMode = InboundMessageMode.IGNORE))

        assertEquals(InboundCallMode.ALERT, now.saved.inboundCallMode)
        assertEquals(AppSettings(autoConnect = false, inboundMessageMode = InboundMessageMode.IGNORE, inboundCallMode = InboundCallMode.IGNORE), now.next().saved)
    }

    @Test
    fun `every setting it can change is told apart by itself`() {
        val here = AppSettings(autoConnect = false, quickReplies = listOf("On my way"))
        val changes = listOf<(AppSettings) -> AppSettings>(
            { it.copy(ridingProfile = RidingProfile.POCKET) },
            { it.copy(keepScreenOnWhileRiding = false) },
            { it.copy(voiceVerbosity = VoiceVerbosity.NONE) },
            { it.copy(favoriteMediaPackage = "com.example.player") },
            { it.copy(autoResumeMusicOnConnect = !it.autoResumeMusicOnConnect) },
            { it.copy(interceptGpsNotifications = !it.interceptGpsNotifications) },
            { it.copy(inboundMessageMode = InboundMessageMode.IGNORE) },
            { it.copy(inboundCallMode = InboundCallMode.IGNORE) },
            { it.copy(safety = it.safety.copy(enabled = true)) },
            { it.copy(safety = it.safety.copy(emergencyContactName = "Ana")) },
            { it.copy(safety = it.safety.copy(emergencyContactPhone = "112")) },
        )
        for ((index, change) in changes.withIndex()) {
            assertEquals("change $index", change(here), here.with(shown = AppSettings(), chosen = change(AppSettings())))
        }
    }
}
