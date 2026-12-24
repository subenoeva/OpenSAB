package com.opensab.app.ui.setup

import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.isAnsweringBlocked
import com.opensab.domain.music.PlaybackStatus
import com.opensab.domain.music.shouldAutoResume
import com.opensab.domain.safety.SosProblem
import com.opensab.domain.safety.sosProblems
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.RidingProfilePolicy
import com.opensab.domain.settings.VoiceVerbosity
import kotlinx.serialization.Serializable

/** The switch alone starts nothing: there has to be an app to start. */
internal val AppSettings.startsMusic: Boolean get() = shouldAutoResume(autoResumeMusicOnConnect, favoriteMediaPackage, PlaybackStatus.PAUSED)

/** The pages of the assistant, in order. Their names are saved: see [SetupState.placeName]. */
@Serializable
enum class SetupStep { CONNECTION, PHONE, MUSIC, NAVIGATION, CALLS, RIDES, CRASH }

/** One question about permissions: what is asked for together, because it serves one purpose. */
@Serializable
enum class SetupAsk(val step: SetupStep, val permissions: Set<PermissionId>) {
    BLUETOOTH(SetupStep.CONNECTION, setOf(PermissionId.BLUETOOTH, PermissionId.BLUETOOTH_ENABLED)),
    STATUS(SetupStep.CONNECTION, setOf(PermissionId.NOTIFICATIONS)),
    BATTERY(SetupStep.PHONE, setOf(PermissionId.BATTERY_UNRESTRICTED)),
    MUSIC_ACCESS(SetupStep.MUSIC, setOf(PermissionId.NOTIFICATION_ACCESS)),
    MUSIC_START(SetupStep.MUSIC, setOf(PermissionId.DRAW_OVERLAYS)),
    CALLS_ACCESS(SetupStep.CALLS, setOf(PermissionId.NOTIFICATION_ACCESS)),
    ANSWERING(SetupStep.CALLS, setOf(PermissionId.ANSWER_CALLS)),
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
 * @param missing what this phone could grant and has not.
 * @param canReadCalls whether this version of Android tells of the phone's calls to who may answer them.
 * @param page 0 is the welcome, then one per step of [steps], and the last is the summary.
 */
internal data class SetupState(
    val steps: List<SetupStep>,
    val missing: Set<PermissionId>,
    val saved: AppSettings,
    val draft: AppSettings = saved,
    val answers: Map<SetupAsk, Boolean> = emptyMap(),
    val page: Int = 0,
    /** Chosen by hand in this step, so a profile no longer proposes one. */
    val isVoiceChosen: Boolean = false,
    /** For somebody who already uses the app, who is shown what they have. */
    val isReview: Boolean = false,
    val canReadCalls: Boolean = true,
) {
    val step: SetupStep? get() = steps.getOrNull(page - 1)
    val isSummary: Boolean get() = page > steps.size

    /**
     * The questions of [step] with what is chosen in it now: a feature that is off asks for nothing.
     * One asked for here stays in sight once granted, also from outside; one granted before is never mentioned.
     */
    fun asks(step: SetupStep, settings: AppSettings = draft): List<SetupAsk> = SetupAsk.entries.filter { ask ->
        ask.step == step && (!isGranted(ask) || ask in answers) && when (ask) {
            SetupAsk.MUSIC_START -> settings.startsMusic
            SetupAsk.CALLS_ACCESS -> settings.isInterrupted
            SetupAsk.ANSWERING -> settings.inboundCallMode == InboundCallMode.ALERT
            SetupAsk.SOS, SetupAsk.SOS_PLACE -> settings.safety.enabled
            else -> true
        }
    }

    fun isGranted(ask: SetupAsk): Boolean = ask.permissions.none(missing::contains)

    /** Refused here or in an earlier step that asked for the same. */
    fun isRefused(ask: SetupAsk): Boolean =
        !isGranted(ask) && answers.any { (other, isGranted) -> !isGranted && other.permissions == ask.permissions }

    /** An approximate place is enough for the weather, and not for the ride log. */
    val hasForecast: Boolean get() = PermissionId.LOCATION_WEATHER !in missing && PermissionId.LOCATION_SERVICES !in missing

    val isAnsweringBlocked: Boolean get() = isAnsweringBlocked(missing)

    /** The phone itself tells that it rings, and only a notification says who it is. */
    val hasOnlyNamelessCalls: Boolean
        get() = canReadCalls && PermissionId.ANSWER_CALLS !in missing && PermissionId.NOTIFICATION_ACCESS in missing

    /**
     * What the summary lists as missing, the worst first: only what stops something that is in force. The
     * rest has its place in the list of all the permissions.
     */
    val pending: List<SetupAsk>
        get() = listOfNotNull(
            SetupAsk.BLUETOOTH,
            SetupAsk.SOS.takeIf { saved.safety.enabled },
            SetupAsk.SOS_PLACE.takeIf { saved.safety.enabled },
            SetupAsk.BATTERY.takeIf { saved.safety.enabled },
            SetupAsk.MUSIC_ACCESS.takeIf { saved.startsMusic || saved.isInterrupted || saved.interceptGpsNotifications },
            SetupAsk.ANSWERING.takeIf { saved.inboundCallMode == InboundCallMode.ALERT && isAnsweringBlocked },
            SetupAsk.MUSIC_START.takeIf { saved.startsMusic },
            SetupAsk.BATTERY.takeIf { saved.ridingProfile == RidingProfile.POCKET },
        ).distinct().filterNot(::isGranted)

    val lacksContact: Boolean get() = SosProblem.NO_CONTACT in sosProblems

    val sosProblems: List<SosProblem>
        get() = if (saved.safety.enabled) saved.safety.sosProblems(PermissionId.SEND_SMS !in missing) else emptyList()

    fun edit(change: (AppSettings) -> AppSettings): SetupState = copy(draft = change(draft))

    /** Shows at once what [profile] proposes, still to be changed or accepted. */
    fun choose(profile: RidingProfile): SetupState {
        val proposed = RidingProfilePolicy.apply(saved, profile, shown = saved)
        return copy(draft = if (isVoiceChosen) proposed.copy(voiceVerbosity = draft.voiceVerbosity) else proposed)
    }

    fun choose(voice: VoiceVerbosity): SetupState = copy(draft = draft.copy(voiceVerbosity = voice), isVoiceChosen = true)

    fun next(): SetupState = copy(saved = draft, page = page + 1, isVoiceChosen = false)

    fun back(): SetupState = copy(draft = saved, isVoiceChosen = false, page = (page - 1).coerceAtLeast(0))

    /** A step that had nothing to ask at first may have something by now. */
    fun open(target: SetupStep): SetupState {
        val steps = SetupStep.entries.filter { it in steps || it == target }
        return copy(steps = steps, draft = saved, isVoiceChosen = false, page = steps.indexOf(target) + 1)
    }

    fun answer(ask: SetupAsk, isGranted: Boolean): SetupState = copy(answers = answers + (ask to isGranted))

    /** The settings changed under the assistant: what was touched in the step in view stays touched. */
    fun settingsAre(now: AppSettings): SetupState = copy(saved = now, draft = now.with(shown = saved, chosen = draft))

    /** The page, as it is kept for the next time the app opens; null is the welcome. */
    val placeName: String? get() = if (isSummary) SUMMARY else step?.name

    /** At [placeName], or at the first step after it if that one has nothing left to say. */
    fun at(placeName: String?): SetupState {
        if (placeName == SUMMARY) return copy(page = steps.size + 1)
        val left = SetupStep.entries.find { it.name == placeName } ?: return this
        val index = steps.indexOfFirst { it >= left }
        return copy(page = if (index < 0) steps.size + 1 else index + 1)
    }

    private val AppSettings.isInterrupted: Boolean
        get() = inboundCallMode != InboundCallMode.IGNORE || inboundMessageMode != InboundMessageMode.IGNORE

    companion object {
        private const val SUMMARY = "SUMMARY"

        fun start(settings: AppSettings, missing: Set<PermissionId>, isReview: Boolean = false, canReadCalls: Boolean = true): SetupState {
            val steps = SetupStep.entries.filter { step ->
                when (step) {
                    // Nothing in them to choose: they are there for what they ask.
                    SetupStep.CONNECTION, SetupStep.RIDES ->
                        SetupAsk.entries.any { it.step == step && it.permissions.any(missing::contains) }
                    else -> true
                }
            }
            return SetupState(steps, missing, saved = settings, isReview = isReview, canReadCalls = canReadCalls)
        }
    }
}
