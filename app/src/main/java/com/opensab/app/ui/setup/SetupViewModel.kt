package com.opensab.app.ui.setup

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.opensab.app.source.music.FavoriteMediaRepository
import com.opensab.app.source.music.MediaAppScanner
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionKind
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.app.ui.permissions.missing
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.session.vehicle.VehicleRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject

/**
 * The setup assistant. It belongs to the activity and not to its screen, so a motorcycle that puts the
 * screen aside loses nothing of the step in view.
 *
 * Each step is written to the settings as it is accepted, and only what was touched in it. The page goes
 * with it, for whoever closes the app halfway; the rest of the step in view is in the saved state.
 */
@HiltViewModel
internal class SetupViewModel @Inject constructor(
    private val savedState: SavedStateHandle,
    private val settings: SettingsRepository,
    private val vehicles: VehicleRepository,
    private val favoritePlayer: FavoriteMediaRepository,
    private val playerScanner: MediaAppScanner,
    private val permissions: List<PermissionEntry>,
    private val statusReader: PermissionStatusReader,
) : BaseViewModel<SetupUiState, SetupUiIntent, SetupUiEvent>(SetupUiState()) {

    /** The question Android is being asked. */
    private var asking: SetupAsk? = null

    /** Finished: the next time it is opened, it starts over. */
    private var isOver = true
    private var settingsWatch: Job? = null

    /** At once, or the cursor of a text field would lag behind what is typed. */
    override fun handleAtOnce(intent: SetupUiIntent): Boolean {
        when (intent) {
            is SetupUiIntent.Edit -> move { edit(intent.change) }
            is SetupUiIntent.ChooseProfile -> move { choose(intent.profile) }
            is SetupUiIntent.ChooseVoice -> move { choose(intent.voice) }
            else -> return false
        }
        return true
    }

    override suspend fun handleIntent(intent: SetupUiIntent) {
        when (intent) {
            SetupUiIntent.Open -> open()
            SetupUiIntent.Refresh -> move { copy(missing = missing()) }
            is SetupUiIntent.Next -> at(intent.page)?.let { next(it) }
            is SetupUiIntent.Back -> at(intent.page)?.let { if (it.page == 0) leave(isDone = true) else turnTo(it.back()) }
            is SetupUiIntent.GoTo -> currentState.assistant?.let { turnTo(it.open(intent.step)) }
            is SetupUiIntent.Ask -> {
                asking = intent.ask
                request(intent.ask)
            }
            is SetupUiIntent.Answered -> answered()
            SetupUiIntent.Pause -> leave(isDone = false)
            SetupUiIntent.Finish -> leave(isDone = true)
            SetupUiIntent.SeePermissions -> sendEvent(SetupUiEvent.NavigateToPermissions)
            is SetupUiIntent.Edit, is SetupUiIntent.ChooseProfile, is SetupUiIntent.ChooseVoice -> Unit
        }
    }

    private suspend fun open() {
        if (!isOver) {
            move { copy(missing = missing()) }
            return
        }
        updateState { copy(assistant = null) }
        val now = settings.getSettings()
        val fresh = SetupState.start(
            settings = now,
            missing = missing(),
            isReview = now.setupSeen || vehicles.getAllVehicles().isNotEmpty(),
            canReadCalls = permissions.none { it.id == PermissionId.ANSWER_CALLS && statusReader.statusOf(it) == PermissionStatus.UNSUPPORTED },
        )
        val memory = savedState.get<String>(MEMORY)?.let(::decode)
        asking = memory?.asking
        isOver = false
        val players = playerScanner.getInstalledMediaApps()
        updateState { copy(assistant = memory?.over(fresh) ?: fresh.at(now.setupPage), players = players) }
        settingsWatch?.cancel()
        settingsWatch = viewModelScope.launch { settings.settingsFlow.collect { now -> move { settingsAre(now) } } }
        // Android's screen outlived the process: what it was left with is the answer.
        answered()
    }

    private suspend fun next(from: SetupState) {
        val to = from.next()
        settings.updateSettings { it.with(shown = from.saved, chosen = from.draft).copy(setupPage = to.placeName) }
        if (from.draft.favoriteMediaPackage != from.saved.favoriteMediaPackage) favoritePlayer.setFavoritePackage(from.draft.favoriteMediaPackage)
        move { copy(saved = to.saved, draft = to.draft, page = to.page, isVoiceChosen = to.isVoiceChosen) }
    }

    private suspend fun turnTo(to: SetupState) {
        settings.updateSettings { it.copy(setupPage = to.placeName) }
        move { to }
    }

    private suspend fun leave(isDone: Boolean) {
        settings.updateSettings { it.copy(setupSeen = true, setupPage = if (isDone) null else currentState.assistant?.placeName) }
        if (isDone) {
            isOver = true
            settingsWatch?.cancel()
            savedState.remove<String>(MEMORY)
        }
        sendEvent(SetupUiEvent.Leave)
    }

    /** The first thing [ask] lacks. What a dialog grants goes first, all in one; a screen of Android's, by itself. */
    private fun request(ask: SetupAsk) {
        val lacking = lacking(ask)
        val runtime = lacking.filter { it.kind == PermissionKind.RUNTIME }
        when {
            lacking.isEmpty() -> answered()
            runtime.isEmpty() -> sendEvent(SetupUiEvent.Ask(listOf(lacking.first().id)))
            else -> sendEvent(SetupUiEvent.Ask(runtime.map { it.id }))
        }
        remember()
    }

    /** What is left of the same question is asked next, unless this part was refused. */
    private fun answered() {
        val ask = asking ?: return
        val before = lacking(ask, currentState.assistant?.missing.orEmpty())
        val left = lacking(ask)
        val isPartGranted = before.isNotEmpty() && left.isNotEmpty() && left.size < before.size && left.none { it.kind == PermissionKind.RUNTIME }
        if (!isPartGranted) asking = null
        move { copy(missing = missing()).let { if (isPartGranted) it else it.answer(ask, isGranted = left.isEmpty()) } }
        if (isPartGranted) request(ask)
    }

    private fun lacking(ask: SetupAsk, missing: Set<PermissionId> = missing()): List<PermissionEntry> =
        permissions.filter { it.id in ask.permissions && it.id in missing }

    private fun missing(): Set<PermissionId> = statusReader.missing(permissions)

    private fun at(page: Int): SetupState? = currentState.assistant?.takeIf { it.page == page }

    private fun move(change: SetupState.() -> SetupState) {
        updateState { copy(assistant = assistant?.change()) }
        remember()
    }

    private fun remember() {
        val now = currentState.assistant?.takeUnless { isOver } ?: return
        savedState[MEMORY] = Json.encodeToString(
            Memory.serializer(),
            Memory(now.steps, now.page, SetupChoices.of(now.saved), SetupChoices.of(now.draft), now.answers, now.isVoiceChosen, now.isReview, asking),
        )
    }

    private fun decode(text: String): Memory? = try {
        Json.decodeFromString(Memory.serializer(), text)
    } catch (_: SerializationException) {
        null
    }

    /**
     * All that a process that ends takes with it. [draft] goes with the [saved] it was made over: the settings
     * may change before it is opened again, and only what was touched may be written over them.
     */
    @Serializable
    private data class Memory(
        val steps: List<SetupStep>,
        val page: Int,
        val saved: SetupChoices,
        val draft: SetupChoices,
        val answers: Map<SetupAsk, Boolean>,
        val isVoiceChosen: Boolean,
        val isReview: Boolean,
        val asking: SetupAsk?,
    ) {
        fun over(fresh: SetupState): SetupState = fresh.copy(
            steps = steps,
            page = page,
            draft = fresh.saved.with(before = saved, after = draft),
            answers = answers,
            isVoiceChosen = isVoiceChosen,
            isReview = isReview,
        )
    }

    private companion object {
        const val MEMORY = "setup"
    }
}
