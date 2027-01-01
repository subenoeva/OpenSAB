package com.opensab.app.source.ai

import com.opensab.domain.ai.LocalAiEngine
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/** Result of the on-device model self-test triggered from Settings. */
sealed interface AiModelTestStatus {
    data object Running : AiModelTestStatus
    data class Passed(val latencyMs: Long) : AiModelTestStatus
    data object Failed : AiModelTestStatus
}

enum class ModelOperation { DOWNLOADING, IMPORTING, TESTING, SWITCHING, DELETING }

sealed interface ModelOperationResult {
    data object Busy : ModelOperationResult
    data object Cancelled : ModelOperationResult

    /** What the screen showed is no longer there. */
    data object Gone : ModelOperationResult

    /** In use, and it answered. */
    data object Activated : ModelOperationResult

    /** An imported model stays out of use, and what was in use stays in. */
    data class NotActivated(val reason: ModelTrialResult) : ModelOperationResult
    data class ImportFailed(val problem: ModelImportProblem) : ModelOperationResult
    data object DownloadFailed : ModelOperationResult

    /** The choice could not be written: what was in use still is, and nothing was tested. */
    data object NotSaved : ModelOperationResult
    data class Tested(val answered: Boolean) : ModelOperationResult
    data object Deleted : ModelOperationResult
}

/**
 * The only one that changes the local models, one operation at a time in the whole app: a second
 * one is refused, not queued. The screens ask for operations and watch [operation], whoever started it.
 *
 * The work runs in the coroutine of whoever asks for it, and stops with it.
 *
 * **Owner:** the singleton DI container (`AiModule`).
 */
class LocalModelCoordinator(
    private val library: LocalModelLibrary,
    private val importer: LocalModelImporter,
    private val downloader: LocalModelDownloader,
    private val engine: LocalAiEngine,
    private val trialRunner: ModelTrialRunner,
    private val sabSessions: SabSessions,
    private val settingsRepository: SettingsRepository,
) {
    private val running = Mutex()

    private val _operation = MutableStateFlow<ModelOperation?>(null)

    /** What is running, whichever screen asked for it. */
    val operation: StateFlow<ModelOperation?> = _operation.asStateFlow()

    val importState: StateFlow<ModelImportState> = importer.state

    private val _testStatus = MutableStateFlow<AiModelTestStatus?>(null)
    val testStatus: StateFlow<AiModelTestStatus?> = _testStatus.asStateFlow()

    suspend fun importModel(document: String): ModelOperationResult = exclusively(ModelOperation.IMPORTING) {
        when (val outcome = importer.importDocument(document)) {
            is ModelImportOutcome.Imported -> activateImported(outcome.installId)
            is ModelImportOutcome.Failed -> ModelOperationResult.ImportFailed(outcome.problem)
            ModelImportOutcome.Cancelled -> ModelOperationResult.Cancelled
        }
    }

    /** Puts a model in use. An imported one has to pass its trial first; the official one is only checked. */
    suspend fun use(slot: ModelSlot, installId: String? = null): ModelOperationResult =
        exclusively(ModelOperation.SWITCHING) {
            when (slot) {
                ModelSlot.OFFICIAL -> activateOfficial()
                ModelSlot.IMPORTED -> activateImported(installId)
            }
        }

    /** Reaches a copy started from any screen. */
    fun cancel() {
        importer.cancel()
    }

    private suspend fun activateImported(installId: String?): ModelOperationResult {
        library.refresh()
        val model = library.models.value.run { listOfNotNull(approved, candidate) }
            .firstOrNull { installId == null || it.installId == installId }
            ?: return ModelOperationResult.Gone
        startTesting()
        val result = tryWithoutBike(model.descriptor)
        if (result !is ModelTrialResult.Passed) {
            // Interrupted or with the bike there, nothing is known about the model.
            val knownBad = result is ModelTrialResult.Failed || result is ModelTrialResult.LowMemory
            _testStatus.value = AiModelTestStatus.Failed.takeIf { knownBad }
            return ModelOperationResult.NotActivated(result)
        }
        return withContext(NonCancellable) {
            if (library.approve(model.installId)) {
                engine.requestUnload()
                setAiEnabled(true)
                _testStatus.value = AiModelTestStatus.Passed(result.latencyMs)
                ModelOperationResult.Activated
            } else {
                _testStatus.value = null
                ModelOperationResult.NotSaved
            }
        }
    }

    /** Selects it before testing it, or the test would be that of the imported model. */
    private suspend fun activateOfficial(): ModelOperationResult {
        library.refresh()
        if (library.models.value.official == null) return ModelOperationResult.Gone
        val selected = withContext(NonCancellable) {
            library.useOfficial().also { if (it) engine.requestUnload() }
        }
        if (!selected) return ModelOperationResult.NotSaved
        startTesting()
        val latencyMs = engine.healthCheck()
        setAiEnabled(latencyMs != null)
        finishTesting(latencyMs)
        return if (latencyMs != null) ModelOperationResult.Activated else ModelOperationResult.Tested(answered = false)
    }

    /** A crash of the native runtime would take the connection with it, so the bike ends the trial. */
    private suspend fun tryWithoutBike(model: ActiveModelDescriptor): ModelTrialResult = coroutineScope {
        val bikeCame = AtomicBoolean(false)
        val trial = async { trialRunner.tryModel(model) { !sabSessions.state.value.blocksModelChanges } }
        val watch = launch {
            sabSessions.state.first { it.blocksModelChanges }
            bikeCame.set(true)
            trial.cancel()
        }
        try {
            trial.await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!bikeCame.get()) throw e
            ModelTrialResult.BikeConnected
        } finally {
            watch.cancel()
        }
    }

    private fun startTesting() {
        _operation.value = ModelOperation.TESTING
        _testStatus.value = AiModelTestStatus.Running
    }

    private fun finishTesting(latencyMs: Long?) {
        _testStatus.value = latencyMs?.let { AiModelTestStatus.Passed(it) } ?: AiModelTestStatus.Failed
    }

    private suspend fun setAiEnabled(enabled: Boolean) {
        settingsRepository.updateSettings { it.copy(ai = it.ai.copy(enabled = enabled)) }
    }

    private suspend fun exclusively(
        first: ModelOperation,
        block: suspend () -> ModelOperationResult,
    ): ModelOperationResult {
        if (!running.tryLock()) return ModelOperationResult.Busy
        try {
            _operation.value = first
            _testStatus.value = null
            return block()
        } finally {
            _testStatus.compareAndSet(AiModelTestStatus.Running, null)
            _operation.value = null
            running.unlock()
        }
    }
}

/** An attempt that failed left no bike behind, and its state stays until the next one. */
internal val SabSessionState.blocksModelChanges: Boolean
    get() = this is SabSessionState.Connecting || this is SabSessionState.Connected
