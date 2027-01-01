package com.opensab.app.source.ai

import android.app.ActivityManager
import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.opensab.domain.ai.AiLimits
import com.opensab.domain.ai.AiModelCatalog
import com.opensab.domain.ai.AiModelState
import com.opensab.domain.ai.AiPrompts
import com.opensab.domain.ai.AiResponseParser
import com.opensab.domain.ai.LocalAiEngine
import com.opensab.domain.ai.PromptFormat
import com.opensab.domain.ai.RideAiInput
import com.opensab.domain.ai.RideSummarySuggestion
import com.opensab.logging.Log
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Seam around the native LLM runtime so [LiteRtLocalAiEngine] is testable on the JVM. */
internal interface LocalAiBackend {
    fun openModel(modelPath: String, maxTokens: Int): LoadedLocalAiModel
}

internal interface LoadedLocalAiModel : AutoCloseable {
    fun createSession(temperature: Float, topK: Int): LocalAiSession
}

internal interface LocalAiSession : AutoCloseable {
    fun generateAsync(prompt: String): CompletableFuture<String>
    fun cancel()
}

internal fun interface MemoryAvailabilityReader {
    fun availableMemoryBytes(): Long
}

internal class AndroidMemoryAvailabilityReader(
    private val context: Context,
) : MemoryAvailabilityReader {
    override fun availableMemoryBytes(): Long {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return Long.MAX_VALUE
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return info.availMem
    }
}

/**
 * The single LiteRT-LM runtime binding in the repository for `.litertlm` model bundles.
 */
internal class LiteRtLmLocalAiBackend(
    private val context: Context,
) : LocalAiBackend {

    override fun openModel(modelPath: String, maxTokens: Int): LoadedLocalAiModel {
        val cacheDir = java.io.File(context.cacheDir, LocalModelStore.LITERTLM_CACHE_DIR_NAME).apply { mkdirs() }
        val config = EngineConfig(
            modelPath = modelPath,
            backend = Backend.CPU(),
            maxNumTokens = maxTokens,
            cacheDir = cacheDir.absolutePath,
        )
        val engine = Engine(config)
        try {
            engine.initialize()
        } catch (t: Throwable) {
            try {
                engine.close()
            } catch (_: Throwable) {
                // Best-effort cleanup on failed native init.
            }
            throw t
        }
        return object : LoadedLocalAiModel {
            override fun createSession(temperature: Float, topK: Int): LocalAiSession {
                val convConfig = ConversationConfig(
                    samplerConfig = SamplerConfig(
                        topK = topK,
                        topP = 0.95,
                        temperature = temperature.toDouble(),
                    ),
                )
                val conversation = engine.createConversation(convConfig)
                return object : LocalAiSession {
                    override fun generateAsync(prompt: String): CompletableFuture<String> {
                        val future = CompletableFuture<String>()
                        val buffer = StringBuilder()
                        conversation.sendMessageAsync(
                            prompt,
                            object : MessageCallback {
                                override fun onMessage(message: Message) {
                                    message.contents.contents
                                        .filterIsInstance<Content.Text>()
                                        .forEach { buffer.append(it.text) }
                                }

                                override fun onDone() {
                                    future.complete(buffer.toString())
                                }

                                override fun onError(throwable: Throwable) {
                                    future.completeExceptionally(throwable)
                                }
                            },
                        )
                        return future
                    }

                    override fun cancel() {
                        try {
                            conversation.cancelProcess()
                        } catch (_: Exception) {
                            // Best-effort cancellation on native handle.
                        }
                    }

                    override fun close() {
                        conversation.close()
                    }
                }
            }

            override fun close() {
                engine.close()
            }
        }
    }
}

/**
 * On-device [LocalAiEngine] backed by LiteRT-LM.
 *
 * **Owner:** the singleton DI container (`AiModule`), which owns this engine, its [stateScope],
 * and its dedicated single-thread [executor] (`ai-inference`) for the process lifetime.
 *
 * Concurrency invariants:
 * - All native model loading, session creation, cancellation, and closing run exclusively on
 *   [executor], so `cancel()` and `close()` never race across threads.
 * - [inferenceMutex] is held until the active native session has finished and been closed
 *   (awaited inside `NonCancellable`), so two native sessions never run at once and the model is
 *   never closed under a live session.
 * - That wait is always bounded. Every executor task completes its caller even when the native
 *   layer throws an `Error`, and a session that does not stop within [cancelGraceMs] of being
 *   cancelled is abandoned: the caller gets `null`, the engine reports
 *   [AiModelState.Error] and refuses new work, and the model stays open until the abandoned
 *   session returns, because closing it underneath would be a use-after-free.
 * - Per-operation inference timeouts start only after acquiring [inferenceMutex] and loading the
 *   model, so cold loads or queued requests never eat the generation budget.
 * - Privacy invariant: prompts, message bodies, senders, and raw model outputs are never logged.
 */
class LiteRtLocalAiEngine internal constructor(
    private val modelStore: ActiveModelSource,
    private val backend: LocalAiBackend,
    private val memoryReader: MemoryAvailabilityReader,
    private val minAvailableMemoryBytes: Long,
    private val idleUnloadMs: Long,
    private val maxTokens: Int,
    private val cancelGraceMs: Long,
    private val executor: ScheduledExecutorService,
    private val promptFormatResolver: (String?) -> PromptFormat,
    private val trialTimeoutMs: Long = HEALTH_CHECK_TIMEOUT_MS,
) : LocalAiEngine, ModelTrialRunner, AutoCloseable {

    constructor(
        context: Context,
        modelStore: ActiveModelSource,
    ) : this(
        modelStore = modelStore,
        backend = LiteRtLmLocalAiBackend(context.applicationContext),
        memoryReader = AndroidMemoryAvailabilityReader(context.applicationContext),
        minAvailableMemoryBytes = AiLimits.MIN_AVAILABLE_RAM_BYTES,
        idleUnloadMs = AiLimits.IDLE_UNLOAD_MS,
        maxTokens = DEFAULT_MAX_TOKENS,
        cancelGraceMs = DEFAULT_CANCEL_GRACE_MS,
        executor = createInferenceExecutor(),
        promptFormatResolver = AiModelCatalog::promptFormatFor,
    )

    private val stateScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val _runtimeState = MutableStateFlow<Pair<Long, AiModelState>?>(null)

    override val modelState: StateFlow<AiModelState> = combine(modelStore.state, _runtimeState) { stored, runtime ->
        val runtimeState = runtime?.second
        when {
            runtimeState is AiModelState.UnsupportedDevice -> runtimeState
            stored is AiModelState.NotInstalled -> AiModelState.NotInstalled
            runtime != null && runtime.first == modelStore.currentGeneration() -> runtime.second
            else -> stored
        }
    }.stateIn(stateScope, SharingStarted.Eagerly, modelStore.state.value)

    private val inferenceMutex = Mutex()

    @Volatile
    private var unsupportedDevice: Boolean = false

    /** Whoever waits for one turn of the engine, and the signal that the next turn may start. */
    private class Caller<T>(
        private val cont: CancellableContinuation<T>,
        private val sessionFinished: CompletableDeferred<Unit>,
    ) {
        val isActive: Boolean get() = cont.isActive

        fun finish(result: T) {
            sessionFinished.complete(Unit)
            if (cont.isActive) cont.resume(result)
        }
    }

    private sealed interface RunEnd {
        data class Answered(val text: String) : RunEnd

        /** The model threw, or took longer than it had. */
        data object Failed : RunEnd

        /** Something other than the model stopped it: an unload, or the caller leaving. */
        data object Interrupted : RunEnd
    }

    /** One native session and how to tell its [caller]. Touched only on [executor]. */
    private class ActiveRun(
        val session: LocalAiSession,
        val caller: Caller<*>,
        /** The model under trial, closed with its session. Null when the model in use answers. */
        val candidate: LoadedLocalAiModel?,
        val onEnd: (RunEnd) -> Unit,
    ) {
        /** Set once its cancellation is asked for, and then how it ends whatever it still answers. */
        var cancelledAs: RunEnd? = null
        var abandoned: Boolean = false
        var timeout: ScheduledFuture<*>? = null
        var watchdog: ScheduledFuture<*>? = null
    }

    // Accessed exclusively on [executor].
    private var pendingUnload: Boolean = false
    private var preloadAfterTrial: Boolean = false
    private var sessionActive: Boolean = false
    private var activeRun: ActiveRun? = null
    private var stuckRun: ActiveRun? = null
    private var loadedModel: LoadedLocalAiModel? = null

    /** What [loadedModel] was opened from. Its prompt format goes with it, whatever is in use by then. */
    private var loadedDescriptor: ActiveModelDescriptor? = null
    private var idleUnloadFuture: ScheduledFuture<*>? = null

    private val loadedGeneration: Long get() = loadedDescriptor?.generation ?: -1L

    private val nativeBusy: Boolean get() = activeRun != null || stuckRun != null

    private val trialActive: Boolean get() = (activeRun ?: stuckRun)?.candidate != null

    override suspend fun summarizeMessage(sender: String, body: String): String? {
        val raw = runPrompt(
            promptBuilder = { format -> AiPrompts.messageSummary(sender, body, format) },
            temperature = 0.2f,
            topK = 20,
            timeoutMs = AiLimits.MESSAGE_SUMMARY_TIMEOUT_MS,
        ) ?: return null
        return AiResponseParser.parseMessageSummary(raw, originalLength = body.length)
    }

    override suspend fun suggestQuickReplies(sender: String, body: String): List<String>? {
        val raw = runPrompt(
            promptBuilder = { format -> AiPrompts.quickReplies(sender, body, format) },
            temperature = 0.3f,
            topK = 25,
            timeoutMs = AiLimits.QUICK_REPLIES_TIMEOUT_MS,
        ) ?: return null
        return AiResponseParser.parseQuickReplies(raw)
    }

    override suspend fun summarizeRide(input: RideAiInput, languageTag: String): RideSummarySuggestion? {
        val raw = runPrompt(
            promptBuilder = { format -> AiPrompts.rideSummary(input, languageTag, format) },
            temperature = 0.4f,
            topK = 30,
            timeoutMs = AiLimits.RIDE_SUMMARY_TIMEOUT_MS,
        ) ?: return null
        return AiResponseParser.parseRideSummary(raw, input)
    }

    override suspend fun healthCheck(): Long? {
        val startNs = System.nanoTime()
        val raw = runPrompt(
            promptBuilder = { HEALTH_CHECK_PROMPT },
            temperature = 0.0f,
            topK = 1,
            timeoutMs = HEALTH_CHECK_TIMEOUT_MS,
        ) ?: return null
        if (raw.isBlank()) return null
        return elapsedMsSince(startNs).coerceAtLeast(1L)
    }

    override suspend fun tryModel(candidate: ActiveModelDescriptor, allowed: () -> Boolean): ModelTrialResult =
        takeTurn<ModelTrialResult>(rejected = ModelTrialResult.Interrupted, failed = ModelTrialResult.Failed) { caller ->
            startTrialOnExecutor(candidate, allowed, caller)
        }

    override fun requestPreload() {
        if (unsupportedDevice) return
        executeQuietly {
            if (trialActive) preloadAfterTrial = true else preloadOnExecutor()
        }
    }

    private fun preloadOnExecutor() {
        if (nativeBusy || pendingUnload || unsupportedDevice) return
        if (loadedModel != null && loadedGeneration == modelStore.currentGeneration()) return
        val loaded = ensureLoadedOnExecutor()
        if (loaded != null && !sessionActive) {
            scheduleIdleUnloadOnExecutor()
        }
    }

    override fun setSessionActive(active: Boolean) {
        executeQuietly {
            sessionActive = active
            if (active) {
                cancelIdleUnloadOnExecutor()
            } else if (loadedModel != null && !nativeBusy) {
                scheduleIdleUnloadOnExecutor()
            }
        }
    }

    override fun requestUnload() {
        executeQuietly {
            pendingUnload = true
            val run = activeRun
            if (run != null) {
                requestCancelOnExecutor(run, RunEnd.Interrupted)
            } else {
                drainUnloadOnExecutor()
            }
        }
    }

    override fun close() {
        requestUnload()
        stateScope.cancel()
        executor.shutdown()
    }

    private suspend fun runPrompt(
        promptBuilder: (PromptFormat) -> String,
        temperature: Float,
        topK: Int,
        timeoutMs: Long,
    ): String? {
        if (unsupportedDevice) return null
        return takeTurn<String?>(rejected = null, failed = null) { caller ->
            startPromptOnExecutor(promptBuilder, temperature, topK, timeoutMs, caller)
        }
    }

    /**
     * Runs [start] on [executor] with the engine to itself, and returns once its native session is
     * over. [rejected] is the answer of an engine already closed; [failed], that of a [start] that threw.
     */
    private suspend fun <T> takeTurn(rejected: T, failed: T, start: (Caller<T>) -> Unit): T =
        inferenceMutex.withLock {
            val sessionFinished = CompletableDeferred<Unit>()
            try {
                suspendCancellableCoroutine { cont ->
                    val caller = Caller(cont, sessionFinished)
                    cont.invokeOnCancellation {
                        executeQuietly {
                            activeRun?.takeIf { it.caller === caller }?.let { requestCancelOnExecutor(it, RunEnd.Interrupted) }
                        }
                    }
                    val accepted = executeQuietly {
                        try {
                            start(caller)
                        } catch (t: Throwable) {
                            Log.w("Local AI prompt task failed: ${t.javaClass.simpleName}")
                            val run = activeRun
                            if (run != null && run.caller === caller) {
                                requestCancelOnExecutor(run, RunEnd.Failed)
                            } else {
                                caller.finish(failed)
                            }
                        }
                    }
                    if (!accepted) caller.finish(rejected)
                }
            } finally {
                withContext(NonCancellable) {
                    sessionFinished.await()
                }
            }
        }

    private fun startPromptOnExecutor(
        promptBuilder: (PromptFormat) -> String,
        temperature: Float,
        topK: Int,
        timeoutMs: Long,
        caller: Caller<String?>,
    ) {
        if (stuckRun != null) {
            caller.finish(null)
            return
        }

        if (pendingUnload) {
            drainUnloadOnExecutor()
        }

        if (!caller.isActive || unsupportedDevice) {
            if (loadedModel != null) scheduleIdleUnloadOnExecutor()
            caller.finish(null)
            return
        }

        cancelIdleUnloadOnExecutor()

        val model = ensureLoadedOnExecutor()
        if (model == null) {
            caller.finish(null)
            return
        }

        if (pendingUnload || !caller.isActive) {
            settleOnExecutor()
            caller.finish(null)
            return
        }

        val prompt = promptBuilder(promptFormatResolver(loadedDescriptor?.catalogId))
        generateOnExecutor(model, isCandidate = false, prompt, temperature, topK, timeoutMs, caller) { end ->
            caller.finish((end as? RunEnd.Answered)?.text)
        }
    }

    /**
     * Opens [candidate] beside the model in use, never as it: [loadedModel] and [modelState] do not
     * learn about it. The model in use is closed first, because two do not fit in RAM, and comes back
     * with the next prompt.
     */
    private fun startTrialOnExecutor(
        candidate: ActiveModelDescriptor,
        allowed: () -> Boolean,
        caller: Caller<ModelTrialResult>,
    ) {
        if (stuckRun != null) {
            caller.finish(ModelTrialResult.Interrupted)
            return
        }
        if (pendingUnload) drainUnloadOnExecutor()
        if (!caller.isActive) {
            caller.finish(ModelTrialResult.Interrupted)
            return
        }
        if (unsupportedDevice) {
            caller.finish(ModelTrialResult.UnsupportedDevice)
            return
        }
        // Asked here too, so a bike that is already connected keeps its model loaded.
        if (sessionActive || !allowed()) {
            caller.finish(ModelTrialResult.BikeConnected)
            return
        }

        if (loadedModel != null) drainUnloadOnExecutor()
        if (!hasMemoryFor(candidate)) {
            caller.finish(ModelTrialResult.LowMemory)
            return
        }
        val startNs = System.nanoTime()
        val model = try {
            if (sessionActive || !allowed()) {
                caller.finish(ModelTrialResult.BikeConnected)
                return
            }
            Log.i("Opening the candidate model")
            backend.openModel(candidate.file.absolutePath, maxTokens)
        } catch (_: UnsatisfiedLinkError) {
            markUnsupportedOnExecutor(modelStore.currentGeneration())
            caller.finish(ModelTrialResult.UnsupportedDevice)
            return
        } catch (t: Throwable) {
            Log.w("Candidate model load failed: ${t.javaClass.simpleName}")
            caller.finish(ModelTrialResult.Failed)
            return
        }
        Log.i("Candidate model opened in ${elapsedMsSince(startNs)}ms (${candidate.sizeBytes / BYTES_PER_MB} MB)")

        if (!caller.isActive) {
            runQuietly { model.close() }
            caller.finish(ModelTrialResult.Interrupted)
            return
        }
        generateOnExecutor(
            model, isCandidate = true, HEALTH_CHECK_PROMPT, temperature = 0.0f, topK = 1, trialTimeoutMs, caller,
        ) { end ->
            caller.finish(
                when {
                    end is RunEnd.Interrupted -> ModelTrialResult.Interrupted
                    end is RunEnd.Answered && end.text.isNotBlank() ->
                        ModelTrialResult.Passed(elapsedMsSince(startNs).coerceAtLeast(1L))
                    else -> ModelTrialResult.Failed
                }
            )
        }
    }

    /** Starts one native session on [model]. [onEnd] hears how it ended once everything is settled. */
    private fun generateOnExecutor(
        model: LoadedLocalAiModel,
        isCandidate: Boolean,
        prompt: String,
        temperature: Float,
        topK: Int,
        timeoutMs: Long,
        caller: Caller<*>,
        onEnd: (RunEnd) -> Unit,
    ) {
        val startNs = System.nanoTime()
        fun failBeforeRunning(what: String, t: Throwable) {
            Log.w("Local AI $what failed: ${t.javaClass.simpleName}")
            if (isCandidate) runQuietly { model.close() }
            settleOnExecutor()
            onEnd(RunEnd.Failed)
        }

        val session = try {
            model.createSession(temperature, topK)
        } catch (t: Throwable) {
            failBeforeRunning("session creation", t)
            return
        }

        val future = try {
            session.generateAsync(prompt)
        } catch (t: Throwable) {
            runQuietly { session.close() }
            failBeforeRunning("generation start", t)
            return
        }

        val run = ActiveRun(session, caller, model.takeIf { isCandidate }, onEnd)
        activeRun = run
        if (timeoutMs > 0L) {
            run.timeout = executor.schedule({ requestCancelOnExecutor(run, RunEnd.Failed) }, timeoutMs, TimeUnit.MILLISECONDS)
        }

        future.whenComplete { result, error ->
            val accepted = executeQuietly { onRunCompletedOnExecutor(run, result, error, startNs) }
            if (!accepted) run.onEnd(RunEnd.Interrupted)
        }
    }

    private fun onRunCompletedOnExecutor(run: ActiveRun, result: String?, error: Throwable?, startNs: Long) {
        try {
            run.timeout?.cancel(false)
            run.watchdog?.cancel(false)
            runQuietly { run.session.close() }
            run.candidate?.let { runQuietly { it.close() } }
            val elapsedMs = elapsedMsSince(startNs)

            if (run.abandoned) {
                stuckRun = null
                Log.i("Abandoned local AI session returned after ${elapsedMs}ms; engine available again")
                if (!unsupportedDevice && run.candidate == null) _runtimeState.value = null
            } else {
                if (activeRun === run) activeRun = null
                if (error != null) {
                    Log.w("Local AI inference ended without result (${elapsedMs}ms): ${error.javaClass.simpleName}")
                } else if (run.cancelledAs != null) {
                    Log.i("Local AI inference cancelled after ${elapsedMs}ms")
                } else {
                    Log.i("Local AI inference completed in ${elapsedMs}ms")
                }
            }
            settleOnExecutor()
        } finally {
            run.onEnd(
                run.cancelledAs ?: if (error == null && result != null) RunEnd.Answered(result) else RunEnd.Failed
            )
        }
    }

    /** Attends what was asked for while the engine was busy. */
    private fun settleOnExecutor() {
        val preload = preloadAfterTrial
        preloadAfterTrial = false
        when {
            pendingUnload -> drainUnloadOnExecutor()
            preload -> preloadOnExecutor()
            else -> scheduleIdleUnloadOnExecutor()
        }
    }

    private fun requestCancelOnExecutor(run: ActiveRun, end: RunEnd) {
        if (activeRun !== run || run.cancelledAs != null) return
        run.cancelledAs = end
        runQuietly { run.session.cancel() }
        run.watchdog = try {
            executor.schedule({ abandonIfStuckOnExecutor(run) }, cancelGraceMs, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            abandonIfStuckOnExecutor(run)
            null
        }
    }

    private fun abandonIfStuckOnExecutor(run: ActiveRun) {
        if (activeRun !== run) return
        Log.w("Local AI session ignored cancel for ${cancelGraceMs}ms; abandoning it and refusing new work")
        run.timeout?.cancel(false)
        run.abandoned = true
        activeRun = null
        stuckRun = run
        // A candidate says nothing about the model in use, which has not failed.
        if (run.candidate == null) _runtimeState.value = loadedGeneration to AiModelState.Error(STUCK_SESSION_REASON)
        run.onEnd(RunEnd.Interrupted)
    }

    private fun ensureLoadedOnExecutor(): LoadedLocalAiModel? {
        val descriptor = modelStore.activeModelDescriptor()
        if (descriptor == null) {
            drainUnloadOnExecutor()
            _runtimeState.value = null
            return null
        }

        val current = loadedModel
        if (current != null && loadedGeneration == descriptor.generation) {
            return current
        }

        if (current != null) {
            runQuietly { current.close() }
            loadedModel = null
            loadedDescriptor = null
        }

        if (!hasMemoryFor(descriptor)) {
            _runtimeState.value = descriptor.generation to AiModelState.LowMemory
            return null
        }

        _runtimeState.value = descriptor.generation to AiModelState.Loading
        val startNs = System.nanoTime()
        return try {
            val loaded = backend.openModel(descriptor.file.absolutePath, maxTokens)
            loadedModel = loaded
            loadedDescriptor = descriptor
            _runtimeState.value = descriptor.generation to AiModelState.Ready(descriptor.displayName, descriptor.sizeBytes)
            Log.i("Local AI model loaded in ${elapsedMsSince(startNs)}ms (${descriptor.sizeBytes / BYTES_PER_MB} MB)")
            loaded
        } catch (_: UnsatisfiedLinkError) {
            markUnsupportedOnExecutor(descriptor.generation)
            null
        } catch (t: Throwable) {
            _runtimeState.value = descriptor.generation to AiModelState.Error(t.javaClass.simpleName)
            Log.w("Local AI model load failed: ${t.javaClass.simpleName}")
            null
        }
    }

    private fun hasMemoryFor(model: ActiveModelDescriptor): Boolean {
        val requiredBytes = maxOf(minAvailableMemoryBytes, model.sizeBytes + AiLimits.MEMORY_HEADROOM_BYTES)
        val availBytes = memoryReader.availableMemoryBytes()
        if (availBytes >= requiredBytes) return true
        Log.w(
            "Skipping local AI load due to low memory (${availBytes / BYTES_PER_MB} MB free, need ${requiredBytes / BYTES_PER_MB} MB)"
        )
        return false
    }

    private fun markUnsupportedOnExecutor(generation: Long) {
        unsupportedDevice = true
        _runtimeState.value = generation to AiModelState.UnsupportedDevice
        Log.w("Local AI native runtime unsupported on this device")
    }

    private fun elapsedMsSince(startNs: Long): Long = (System.nanoTime() - startNs) / 1_000_000L

    private fun drainUnloadOnExecutor() {
        cancelIdleUnloadOnExecutor()
        if (stuckRun != null) {
            // The abandoned session may still be running on this model: unload once it returns.
            pendingUnload = true
            return
        }
        val current = loadedModel
        if (current != null) {
            runQuietly { current.close() }
            loadedModel = null
            loadedDescriptor = null
            Log.i("Local AI model unloaded")
        }
        pendingUnload = false
        if (!unsupportedDevice) {
            _runtimeState.value = null
        }
    }

    private fun scheduleIdleUnloadOnExecutor() {
        cancelIdleUnloadOnExecutor()
        if (sessionActive || idleUnloadMs <= 0L || loadedModel == null) return
        idleUnloadFuture = try {
            executor.schedule(
                {
                    if (!nativeBusy && !sessionActive) {
                        drainUnloadOnExecutor()
                    }
                },
                idleUnloadMs,
                TimeUnit.MILLISECONDS,
            )
        } catch (_: RejectedExecutionException) {
            null
        }
    }

    private fun cancelIdleUnloadOnExecutor() {
        idleUnloadFuture?.cancel(false)
        idleUnloadFuture = null
    }

    /** Posts [block] to [executor]; `false` once the executor has been shut down by [close]. */
    private fun executeQuietly(block: () -> Unit): Boolean = try {
        executor.execute(block)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    private inline fun runQuietly(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // A native close or cancel failure must never take the inference executor down with it.
        }
    }

    companion object {
        private const val BYTES_PER_MB = 1024L * 1024L
        const val DEFAULT_MAX_TOKENS: Int = 1024
        const val DEFAULT_CANCEL_GRACE_MS: Long = 5_000L
        private const val HEALTH_CHECK_TIMEOUT_MS: Long = 10_000L
        private const val HEALTH_CHECK_PROMPT = "Reply with OK."
        private const val STUCK_SESSION_REASON = "NativeSessionStuck"

        internal fun createInferenceExecutor(): ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "ai-inference").apply { isDaemon = true }
            }
    }
}
