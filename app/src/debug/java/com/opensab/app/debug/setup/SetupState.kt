package com.opensab.app.debug.setup

import com.opensab.app.ui.permissions.PermissionCatalog
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.domain.nav.NavigationApp
import com.opensab.domain.safety.SosProblem
import com.opensab.domain.safety.sosProblems
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.InboundMessageMode
import com.opensab.domain.settings.RidingProfilePolicy
import com.opensab.domain.settings.RidingSetting

/** The pages of the assistant, in order. */
enum class SetupStep { CONNECTION, PHONE, MUSIC, NAVIGATION, CALLS, CRASH }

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
    SOS(SetupStep.CRASH, setOf(PermissionId.SEND_SMS)),
    SOS_PLACE(SetupStep.CRASH, setOf(PermissionId.LOCATION_RIDES, PermissionId.LOCATION_SERVICES)),
}

/**
 * What the assistant shows and what it has decided. [saved] is what is in force; [draft] is the step
 * in view, and only [next] turns it into [saved], so leaving, skipping or going back changes nothing.
 *
 * @param page 0 is the welcome, then one per step of [steps], and the last is the summary.
 */
data class SetupState(
    val initial: AppSettings,
    val sdk: Int,
    val steps: List<SetupStep>,
    val granted: Set<PermissionId>,
    /** Held before starting: nothing about them is ever shown. */
    val heldBefore: Set<PermissionId> = granted,
    val refused: Set<SetupAsk> = emptySet(),
    val saved: AppSettings = initial,
    val draft: AppSettings = initial,
    val page: Int = 0,
    val skipped: Set<SetupStep> = emptySet(),
) {
    val step: SetupStep? get() = steps.getOrNull(page - 1)
    val isSummary: Boolean get() = page > steps.size
    val hasChanges: Boolean get() = draft != saved

    /** The questions of [step] with what is chosen in it now: a feature that is off asks for nothing. */
    fun asks(step: SetupStep, settings: AppSettings = draft): List<SetupAsk> = SetupAsk.entries.filter { ask ->
        ask.step == step && missingAtStart(ask).isNotEmpty() && when (ask) {
            SetupAsk.MUSIC_START -> settings.autoResumeMusicOnConnect
            SetupAsk.CALLS_ACCESS -> SetupAsk.MUSIC_ACCESS !in refused &&
                (settings.inboundCallMode != InboundCallMode.IGNORE || settings.inboundMessageMode != InboundMessageMode.IGNORE)
            SetupAsk.SOS, SetupAsk.SOS_PLACE -> settings.safety.enabled
            else -> true
        }
    }

    fun isGranted(ask: SetupAsk): Boolean = missing(ask).isEmpty()

    /** What the summary lists as missing: asked for by what is in force, and still not granted. */
    val pending: List<SetupAsk>
        get() = steps.flatMap { asks(it, saved) }.filterNot(::isGranted).distinctBy { it.permissions }

    val sosProblems: List<SosProblem>
        get() = if (saved.safety.enabled) saved.safety.sosProblems(PermissionId.SEND_SMS in granted) else emptyList()

    fun edit(change: (AppSettings) -> AppSettings): SetupState = copy(draft = change(draft))

    /** Applies what was touched in this step, and only that. */
    fun next(): SetupState {
        val accepted = if (step == SetupStep.PHONE && hasChanges) {
            RidingProfilePolicy.apply(saved, draft.ridingProfile, PROFILE_OFFERS, shown = saved)
        } else {
            draft
        }
        return copy(saved = accepted, draft = accepted, page = page + 1, skipped = skipped - setOfNotNull(step))
    }

    fun skip(): SetupState = copy(draft = saved, page = page + 1, skipped = skipped + setOfNotNull(step))

    fun back(): SetupState = copy(draft = saved, page = (page - 1).coerceAtLeast(0))

    fun open(target: SetupStep): SetupState = copy(draft = saved, page = steps.indexOf(target) + 1)

    fun answer(ask: SetupAsk, isGranted: Boolean): SetupState = if (isGranted) {
        copy(granted = granted + ask.permissions, refused = refused - ask)
    } else {
        copy(refused = refused + ask)
    }

    private fun missing(ask: SetupAsk) = available(ask) - granted
    private fun missingAtStart(ask: SetupAsk) = available(ask) - heldBefore
    private fun available(ask: SetupAsk) = ask.permissions intersect idsOf(sdk)

    companion object {
        /** What a profile proposes once riding mode no longer opens by itself. */
        val PROFILE_OFFERS = listOf(RidingSetting.SCREEN_ON, RidingSetting.VOICE)

        fun start(
            settings: AppSettings,
            granted: Set<PermissionId>,
            sdk: Int,
            navigationApps: List<NavigationApp> = NavigationApp.entries,
        ): SetupState {
            val missing = idsOf(sdk) - granted
            val steps = SetupStep.entries.filter { step ->
                when (step) {
                    SetupStep.CONNECTION -> SetupAsk.entries.any { it.step == step && it.permissions.any(missing::contains) }
                    SetupStep.NAVIGATION -> navigationApps.size > 1
                    else -> true
                }
            }
            return SetupState(initial = settings, sdk = sdk, steps = steps, granted = granted)
        }

        private fun idsOf(sdk: Int): Set<PermissionId> = PermissionCatalog.entriesFor(sdk).map { it.id }.toSet()
    }
}
