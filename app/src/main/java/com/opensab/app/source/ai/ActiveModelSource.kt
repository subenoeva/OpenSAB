package com.opensab.app.source.ai

import com.opensab.domain.ai.AiModelState
import kotlinx.coroutines.flow.StateFlow

/** What the engine needs to know about the model in use. */
interface ActiveModelSource {
    val state: StateFlow<AiModelState>

    /** Changes whenever the model in use does, also when its file goes away on its own. */
    fun currentGeneration(): Long

    fun activeModelDescriptor(): ActiveModelDescriptor?
}
