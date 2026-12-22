package com.opensab.domain.ai

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Hard limits enforced across prompts, parsing and cluster projection. */
object AiLimits {
    const val MIN_SUMMARY_CHARS: Int = 280
    const val MAX_SUMMARY_CHARS: Int = 160
    const val MAX_MESSAGE_PROMPT_CHARS: Int = 600
    const val MAX_QUICK_REPLY_BYTES: Int = 28
    const val MIN_QUICK_REPLIES: Int = 2
    const val MAX_QUICK_REPLIES: Int = 4
    const val MAX_RIDE_TITLE_CHARS: Int = 48
    const val MAX_RIDE_NOTE_CHARS: Int = 220
    const val QUICK_REPLIES_TIMEOUT_MS: Long = 1_500L
    const val MESSAGE_SUMMARY_TIMEOUT_MS: Long = 2_500L
    const val RIDE_SUMMARY_TIMEOUT_MS: Long = 20_000L

    /**
     * Upper bound for the rider waiting on a ride summary: queueing behind a message inference, a
     * cold load, [RIDE_SUMMARY_TIMEOUT_MS] of generation and the engine's cancel grace all fit in it.
     */
    const val RIDE_SUMMARY_UI_TIMEOUT_MS: Long = 60_000L
    const val MIN_AVAILABLE_RAM_BYTES: Long = 512L * 1024L * 1024L
    const val MEMORY_HEADROOM_BYTES: Long = 384L * 1024L * 1024L
    const val IDLE_UNLOAD_MS: Long = 120_000L
}

sealed interface AiModelState {
    data object NotInstalled : AiModelState
    data class Installed(val fileName: String, val sizeBytes: Long) : AiModelState
    data object Loading : AiModelState
    data class Ready(val fileName: String, val sizeBytes: Long) : AiModelState
    data object LowMemory : AiModelState
    data object UnsupportedDevice : AiModelState
    data class Error(val reason: String) : AiModelState
}

data class RideSummarySuggestion(
    val title: String,
    val note: String,
) {
    override fun toString(): String = "RideSummarySuggestion(titleChars=${title.length}, noteChars=${note.length})"
}

/**
 * Pure domain contract for local on-device LLM inference. Every method degrades gracefully to
 * `null` (or `emptyList()`) on timeout, missing model, low memory or parse failure so callers
 * never block cluster projection or TTS.
 */
interface LocalAiEngine {
    val modelState: StateFlow<AiModelState>

    suspend fun summarizeMessage(sender: String, body: String): String?

    suspend fun suggestQuickReplies(sender: String, body: String): List<String>?

    suspend fun summarizeRide(input: RideAiInput, languageTag: String): RideSummarySuggestion?

    /**
     * Runs a minimal on-device inference to verify the model loads and responds.
     * Returns elapsed latency in milliseconds, or `null` if unavailable/failed.
     */
    suspend fun healthCheck(): Long?

    /**
     * Non-blocking hint to warm up the installed model in RAM (e.g. when a BLE session starts
     * with local AI enabled), so the first incoming message does not pay cold-load latency.
     */
    fun requestPreload()

    /**
     * Marks whether a BLE riding session is active. While active, idle timeout unload is paused
     * so the model stays warm between messages; memory pressure still unloads immediately.
     */
    fun setSessionActive(active: Boolean)

    /**
     * Non-blocking request to release the native model from RAM. Safe to call from session
     * teardown and Android memory trim callbacks.
     */
    fun requestUnload()
}

/** Used when local AI is disabled or no native runtime is bound. */
object NoOpLocalAiEngine : LocalAiEngine {
    private val _state = MutableStateFlow<AiModelState>(AiModelState.NotInstalled)
    override val modelState: StateFlow<AiModelState> = _state.asStateFlow()

    override suspend fun summarizeMessage(sender: String, body: String): String? = null

    override suspend fun suggestQuickReplies(sender: String, body: String): List<String>? = null

    override suspend fun summarizeRide(input: RideAiInput, languageTag: String): RideSummarySuggestion? = null

    override suspend fun healthCheck(): Long? = null

    override fun requestPreload() = Unit

    override fun setSessionActive(active: Boolean) = Unit

    override fun requestUnload() = Unit
}
