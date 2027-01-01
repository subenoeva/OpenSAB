package com.opensab.app.source.ai

/** Tries a model file without making it the one in use. Implemented by [LiteRtLocalAiEngine]. */
interface ModelTrialRunner {
    /** [allowed] is asked on the engine's thread, right before the native runtime opens the file. */
    suspend fun tryModel(candidate: ActiveModelDescriptor, allowed: () -> Boolean): ModelTrialResult
}

sealed interface ModelTrialResult {
    data class Passed(val latencyMs: Long) : ModelTrialResult
    data object Failed : ModelTrialResult
    data object LowMemory : ModelTrialResult
    data object UnsupportedDevice : ModelTrialResult
    data object BikeConnected : ModelTrialResult

    /** Something else needed the engine: memory pressure, or a session that never let go. */
    data object Interrupted : ModelTrialResult
}
