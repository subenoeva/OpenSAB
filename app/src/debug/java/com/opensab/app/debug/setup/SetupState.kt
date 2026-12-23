package com.opensab.app.debug.setup

import com.opensab.app.ui.permissions.PermissionCatalog
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.shouldAutoResume
import com.opensab.domain.nav.NavigationApp
import com.opensab.domain.safety.SosProblem
import com.opensab.domain.safety.sosProblems
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.RidingProfilePolicy
import com.opensab.domain.settings.VoiceVerbosity

/** The switch alone starts nothing: there has to be an app to start. */
internal val AppSettings.startsMusic: Boolean get() = shouldAutoResume(autoResumeMusicOnConnect, favoriteMediaPackage, PlaybackStatus.PAUSED)

/** The pages of the assistant, in order. */
enum class SetupStep { CONNECTION, PHONE, MUSIC, NAVIGATION, CALLS, RIDES, CRASH }

/** One question about permissions: what is asked for together, because it serves one purpose. */
enum class SetupAsk(val step: SetupStep, val permissions: Set<PermissionId>) {
    BLUETOOTH(SetupStep.CONNECTION, setOf(PermissionId.BLUETOOTH, PermissionId.BLUETOOTH_ENABLED)),
    STATUS(SetupStep.CONNECTION, setOf(PermissionId.NOTIFICATIONS)),
    BATTERY(SetupStep.PHONE, setOf(PermissionId.BATTERY_UNRESTRICTED)),
    MUSIC_ACCESS(SetupStep.MUSIC, setOf(PermissionId.NOTIFICATION_ACCESS)),
    MUSIC_START(SetupStep.MUSIC, setOf(PermissionId.DRAW_OVERLAYS)),
    CALLS_ACCESS(SetupStep.CALLS, setOf(PermissionId.NOTIFICATION_ACCESS)),
    CALLING(SetupStep.CALLS, setOf(PermissionId.CONTACTS, PermissionId.PLACE_CALLS)),
    DICTATION(SetupStep.CALLS, setOf(PermissionId.MICROPHONE)),
    RIDES(SetupStep.RIDES, setOf(PermissionId.LOCATION_WEATHER, PermissionId.LOCATION_RIDES, PermissionId.LOCATION_SERVICES)),
    SOS(SetupStep.CRASH, setOf(PermissionId.SEND_SMS)),
    SOS_PLACE(SetupStep.CRASH, setOf(PermissionId.LOCATION_RIDES, PermissionId.LOCATION_SERVICES)),
}

/**
 * What the assistant shows and what it has decided. [saved] is what is in force; [draft] is the step
 * in view, and only [next] turns it into [saved], so leaving or going back changes nothing.
 *
 * @param page 0 is the welcome, then one per step of [steps], and the last is the summary.
 */
data class SetupState(
    val initial: AppSettings,
    val sdk: Int,
    val steps: List<SetupStep>,
    val granted: Set<PermissionId>,
    val answers: Map<SetupAsk, Boolean> = emptyMap(),
    val saved: AppSettings = initial,
    val draft: AppSettings = initial,
    val page: Int = 0,
    /** Chosen by hand in this step, so a profile no longer proposes one. */
    val isVoiceChosen: Boolean = false,
) {
    val step: SetupStep? get() = steps.getOrNull(page - 1)
    val isSummary: Boolean get() = page > steps.size

    /**
     * The questions of [step] with what is chosen in it now: a feature that is off asks for nothing.
     * One granted here stays in sight as granted; one granted before is never mentioned.
     */
    fun asks(step: SetupStep, settings: AppSettings = draft): List<SetupAsk> = SetupAsk.entries.filter { ask ->
        ask.step == step && (!isGranted(ask) || answers[ask] == true) && when (ask) {
            SetupAsk.MUSIC_START -> settings.startsMusic
            SetupAsk.CALLS_ACCESS -> settings.isInterrupted
            SetupAsk.SOS, SetupAsk.SOS_PLACE -> settings.safety.enabled
            else -> true
        }
    }

    fun isGranted(ask: SetupAsk): Boolean = missing(ask).isEmpty()

    /** Refused here or in an earlier step that asked for the same. */
    fun isRefused(ask: SetupAsk): Boolean =
        !isGranted(ask) && answers.any { (other, isGranted) -> !isGranted && other.permissions == ask.permissions }

    /**
     * What the summary lists as missing, the worst first: only what stops something that is in force. The
     * rest has its place in the list of all the permissions.
     */
    val pending: List<SetupAsk>
        get() = listOfNotNull(
            SetupAsk.BLUETOOTH,
            SetupAsk.SOS.takeIf { saved.safety.enabled },
            SetupAsk.SOS_PLACE.takeIf { saved.safety.enabled },
            SetupAsk.MUSIC_ACCESS.takeIf { saved.startsMusic || saved.isInterrupted },
            SetupAsk.MUSIC_START.takeIf { saved.startsMusic },
            SetupAsk.BATTERY.takeIf { saved.ridingProfile == RidingProfile.POCKET },
        ).filterNot(::isGranted)

    val lacksContact: Boolean get() = SosProblem.NO_CONTACT in sosProblems

    val sosProblems: List<SosProblem>
        get() = if (saved.safety.enabled) saved.safety.sosProblems(PermissionId.SEND_SMS in granted) else emptyList()

    fun edit(change: (AppSettings) -> AppSettings): SetupState = copy(draft = change(draft))

    /** Shows at once what [profile] proposes, still to be changed or accepted. */
    fun choose(profile: RidingProfile): SetupState {
        val proposed = RidingProfilePolicy.apply(saved, profile, shown = saved)
        return copy(draft = if (isVoiceChosen) proposed.copy(voiceVerbosity = draft.voiceVerbosity) else proposed)
    }

    fun choose(voice: VoiceVerbosity): SetupState = copy(draft = draft.copy(voiceVerbosity = voice), isVoiceChosen = true)

    /** Applies what was touched in this step, and only that. */
    fun next(): SetupState = copy(saved = draft, page = page + 1, isVoiceChosen = false)

    fun back(): SetupState = copy(draft = saved, isVoiceChosen = false, page = (page - 1).coerceAtLeast(0))

    fun open(target: SetupStep): SetupState = copy(draft = saved, isVoiceChosen = false, page = steps.indexOf(target) + 1)

    fun answer(ask: SetupAsk, isGranted: Boolean): SetupState =
        copy(granted = if (isGranted) granted + ask.permissions else granted, answers = answers + (ask to isGranted))

    private fun missing(ask: SetupAsk) = (ask.permissions intersect idsOf(sdk)) - granted

    private val AppSettings.isInterrupted: Boolean
        get() = inboundCallMode != InboundCallMode.IGNORE || inboundMessageMode != InboundMessageMode.IGNORE

    companion object {
        fun start(
            settings: AppSettings,
            granted: Set<PermissionId>,
            sdk: Int,
            navigationApps: List<NavigationApp> = NavigationApp.entries,
        ): SetupState {
            val missing = idsOf(sdk) - granted
            val steps = SetupStep.entries.filter { step ->
                when (step) {
                    // Nothing in them to choose: they are there for what they ask.
                    SetupStep.CONNECTION, SetupStep.RIDES ->
                        SetupAsk.entries.any { it.step == step && it.permissions.any(missing::contains) }
                    SetupStep.NAVIGATION -> navigationApps.size > 1
                    else -> true
                }
            }
            return SetupState(initial = settings, sdk = sdk, steps = steps, granted = granted)
        }

        private fun idsOf(sdk: Int): Set<PermissionId> = PermissionCatalog.entriesFor(sdk).map { it.id }.toSet()
    }
}
