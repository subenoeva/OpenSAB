package com.opensab.domain.ai

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Configurable test double for [LocalAiEngine]. **Owner: the test that constructs it.** */
class FakeLocalAiEngine(
    initialState: AiModelState = AiModelState.Ready("test-model.task", 600_000_000L),
) : LocalAiEngine {
    val state = MutableStateFlow(initialState)
    override val modelState: StateFlow<AiModelState> = state.asStateFlow()

    var summaryResult: String? = null
    var quickRepliesResult: List<String>? = null
    var rideSummaryResult: RideSummarySuggestion? = null
    var healthCheckResult: Long? = 100L
    var summaryDelayMs: Long = 0L
    var quickRepliesDelayMs: Long = 0L
    var rideSummaryDelayMs: Long = 0L

    var summarizeMessageCalls: Int = 0
        private set
    var suggestQuickRepliesCalls: Int = 0
        private set
    var summarizeRideCalls: Int = 0
        private set
    var preloadRequests: Int = 0
        private set
    var sessionActive: Boolean = false
        private set
    var unloadRequests: Int = 0
        private set
    var lastRideInput: RideAiInput? = null
        private set
    var lastLanguageTag: String? = null
        private set

    override suspend fun summarizeMessage(sender: String, body: String): String? {
        summarizeMessageCalls++
        if (summaryDelayMs > 0) delay(summaryDelayMs)
        return summaryResult
    }

    override suspend fun suggestQuickReplies(sender: String, body: String): List<String>? {
        suggestQuickRepliesCalls++
        if (quickRepliesDelayMs > 0) delay(quickRepliesDelayMs)
        return quickRepliesResult
    }

    override suspend fun summarizeRide(input: RideAiInput, languageTag: String): RideSummarySuggestion? {
        summarizeRideCalls++
        lastRideInput = input
        lastLanguageTag = languageTag
        if (rideSummaryDelayMs > 0) delay(rideSummaryDelayMs)
        return rideSummaryResult
    }

    override suspend fun healthCheck(): Long? = healthCheckResult

    override fun requestPreload() {
        preloadRequests++
    }

    override fun setSessionActive(active: Boolean) {
        sessionActive = active
    }

    override fun requestUnload() {
        unloadRequests++
    }
}
