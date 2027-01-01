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
) : LocalAiEngine, AutoCloseable {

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

    /** One prompt's native session and the two parties waiting on it. Touched only on [executor]. */
    private class ActiveRun(
        val session: LocalAiSession,
        val sessionFinished: CompletableDeferred<Unit>,
        val cont: CancellableContinuation<String?>,
    ) {
        var cancelRequested: Boolean = false
        var abandoned: Boolean = false
        var timeout: ScheduledFuture<*>? = null
        var watchdog: ScheduledFuture<*>? = null
    }

    // Accessed exclusively on [executor].
    private var pendingUnload: Boolean = false
    private var sessionActive: Boolean = false
    private var activeRun: ActiveRun? = null
    private var stuckRun: ActiveRun? = null
    private var loadedModel: LoadedLocalAiModel? = null

    /** What [loadedModel] was opened from. Its prompt format goes with it, whatever is in use by then. */
    private var loadedDescriptor: ActiveModelDescriptor? = null
    private var idleUnloadFuture: ScheduledFuture<*>? = null

    private val loadedGeneration: Long get() = loadedDescriptor?.generation ?: -1L

    private val nativeBusy: Boolean get() = activeRun != null || stuckRun != null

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
            promptBuilder = { "Reply with OK." },
            temperature = 0.0f,
            topK = 1,
            timeoutMs = HEALTH_CHECK_TIMEOUT_MS,
        ) ?: return null
        if (raw.isBlank()) return null
        return ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
    }

    override fun requestPreload() {
        if (unsupportedDevice) return
        executeQuietly {
            if (nativeBusy || pendingUnload || unsupportedDevice) return@executeQuietly
            if (loadedModel != null && loadedGeneration == modelStore.currentGeneration()) return@executeQuietly
            val loaded = ensureLoadedOnExecutor()
            if (loaded != null && !sessionActive) {
                scheduleIdleUnloadOnExecutor()
            }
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
                requestCancelOnExecutor(run)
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
        return inferenceMutex.withLock {
            val sessionFinished = CompletableDeferred<Unit>()
            try {
                runPromptSerialized(promptBuilder, temperature, topK, timeoutMs, sessionFinished)
            } finally {
                withContext(NonCancellable) {
                    sessionFinished.await()
                }
            }
        }
    }

    private suspend fun runPromptSerialized(
        promptBuilder: (PromptFormat) -> String,
        temperature: Float,
        topK: Int,
        timeoutMs: Long,
        sessionFinished: CompletableDeferred<Unit>,
    ): String? = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            executeQuietly {
                activeRun?.takeIf { it.cont === cont }?.let(::requestCancelOnExecutor)
            }
        }

        val accepted = executeQuietly {
            try {
                startPromptOnExecutor(promptBuilder, temperature, topK, timeoutMs, sessionFinished, cont)
            } catch (t: Throwable) {
                Log.w("Local AI prompt task failed: ${t.javaClass.simpleName}")
                val run = activeRun
                if (run != null && run.sessionFinished === sessionFinished) {
                    requestCancelOnExecutor(run)
                } else {
                    finish(sessionFinished, cont, null)
                }
            }
        }
        if (!accepted) finish(sessionFinished, cont, null)
    }

    private fun startPromptOnExecutor(
        promptBuilder: (PromptFormat) -> String,
        temperature: Float,
        topK: Int,
        timeoutMs: Long,
        sessionFinished: CompletableDeferred<Unit>,
        cont: CancellableContinuation<String?>,
    ) {
        if (stuckRun != null) {
            finish(sessionFinished, cont, null)
            return
        }

        if (pendingUnload) {
            drainUnloadOnExecutor()
        }

        if (!cont.isActive || unsupportedDevice) {
            if (loadedModel != null) scheduleIdleUnloadOnExecutor()
            finish(sessionFinished, cont, null)
            return
        }

        cancelIdleUnloadOnExecutor()

        val model = ensureLoadedOnExecutor()
        if (model == null) {
            finish(sessionFinished, cont, null)
            return
        }

        if (pendingUnload || !cont.isActive) {
            if (pendingUnload) drainUnloadOnExecutor() else scheduleIdleUnloadOnExecutor()
            finish(sessionFinished, cont, null)
            return
        }

        val prompt = promptBuilder(promptFormatResolver(loadedDescriptor?.catalogId))

        val startNs = System.nanoTime()
        val session = try {
            model.createSession(temperature, topK)
        } catch (t: Throwable) {
            Log.w("Local AI session creation failed: ${t.javaClass.simpleName}")
            if (pendingUnload) drainUnloadOnExecutor() else scheduleIdleUnloadOnExecutor()
            finish(sessionFinished, cont, null)
            return
        }

        val future = try {
            session.generateAsync(prompt)
        } catch (t: Throwable) {
            runQuietly { session.close() }
            Log.w("Local AI generation start failed: ${t.javaClass.simpleName}")
            if (pendingUnload) drainUnloadOnExecutor() else scheduleIdleUnloadOnExecutor()
            finish(sessionFinished, cont, null)
            return
        }

        val run = ActiveRun(session, sessionFinished, cont)
        activeRun = run
        if (timeoutMs > 0L) {
            run.timeout = executor.schedule({ requestCancelOnExecutor(run) }, timeoutMs, TimeUnit.MILLISECONDS)
        }

        future.whenComplete { result, error ->
            val accepted = executeQuietly { onRunCompletedOnExecutor(run, result, error, startNs) }
            if (!accepted) finish(run.sessionFinished, run.cont, null)
        }
    }

    private fun onRunCompletedOnExecutor(run: ActiveRun, result: String?, error: Throwable?, startNs: Long) {
        try {
            run.timeout?.cancel(false)
            run.watchdog?.cancel(false)
            runQuietly { run.session.close() }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            if (run.abandoned) {
                stuckRun = null
                Log.i("Abandoned local AI session returned after ${elapsedMs}ms; engine available again")
                if (!unsupportedDevice) _runtimeState.value = null
            } else {
                if (activeRun === run) activeRun = null
                if (error != null) {
                    Log.w("Local AI inference ended without result (${elapsedMs}ms): ${error.javaClass.simpleName}")
                } else if (run.cancelRequested) {
                    Log.i("Local AI inference cancelled after ${elapsedMs}ms")
                } else {
                    Log.i("Local AI inference completed in ${elapsedMs}ms")
                }
            }

            if (pendingUnload) {
                drainUnloadOnExecutor()
            } else {
                scheduleIdleUnloadOnExecutor()
            }
        } finally {
            finish(
                run.sessionFinished,
                run.cont,
                if (error == null && !run.abandoned && !run.cancelRequested) result else null,
            )
        }
    }

    private fun requestCancelOnExecutor(run: ActiveRun) {
        if (activeRun !== run || run.cancelRequested) return
        run.cancelRequested = true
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
        _runtimeState.value = loadedGeneration to AiModelState.Error(STUCK_SESSION_REASON)
        finish(run.sessionFinished, run.cont, null)
    }

    private fun finish(
        sessionFinished: CompletableDeferred<Unit>,
        cont: CancellableContinuation<String?>,
        result: String?,
    ) {
        sessionFinished.complete(Unit)
        if (cont.isActive) cont.resume(result)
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

        val requiredBytes = maxOf(minAvailableMemoryBytes, descriptor.sizeBytes + AiLimits.MEMORY_HEADROOM_BYTES)
        val availBytes = memoryReader.availableMemoryBytes()
        if (availBytes < requiredBytes) {
            Log.w(
                "Skipping local AI load due to low memory (${availBytes / BYTES_PER_MB} MB free, need ${requiredBytes / BYTES_PER_MB} MB)"
            )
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
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
            Log.i("Local AI model loaded in ${elapsedMs}ms (${descriptor.sizeBytes / BYTES_PER_MB} MB)")
            loaded
        } catch (_: UnsatisfiedLinkError) {
            unsupportedDevice = true
            _runtimeState.value = descriptor.generation to AiModelState.UnsupportedDevice
            Log.w("Local AI native runtime unsupported on this device")
            null
        } catch (t: Throwable) {
            _runtimeState.value = descriptor.generation to AiModelState.Error(t.javaClass.simpleName)
            Log.w("Local AI model load failed: ${t.javaClass.simpleName}")
            null
        }
    }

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
        private const val STUCK_SESSION_REASON = "NativeSessionStuck"

        internal fun createInferenceExecutor(): ScheduledExecutorService =
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "ai-inference").apply { isDaemon = true }
            }
    }
}
