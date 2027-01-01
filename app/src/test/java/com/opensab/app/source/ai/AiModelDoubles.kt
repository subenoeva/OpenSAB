package com.opensab.app.source.ai

import com.opensab.domain.ai.AiModelState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.util.Collections
import java.util.concurrent.CompletableFuture

/**
 * Records the order of opens and closes, and lets a test hold an open or a reply. Models go by file
 * name, or by their path under [root] when only the folder tells them apart.
 */
internal class RecordingAiBackend(private val root: File? = null) : LocalAiBackend {
    val events: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())

    /** May block or throw. */
    @Volatile
    var onOpen: (path: String) -> Unit = {}

    @Volatile
    var onPrompt: (path: String, prompt: String) -> CompletableFuture<String> =
        { _, _ -> CompletableFuture.completedFuture("Ok") }

    @Volatile
    var onCancel: (path: String) -> Unit = {}

    fun eventLog(): List<String> = synchronized(events) { events.toList() }

    private fun nameOf(path: String): String =
        root?.let { File(path).relativeTo(it.absoluteFile).invariantSeparatorsPath } ?: File(path).name

    override fun openModel(modelPath: String, maxTokens: Int): LoadedLocalAiModel {
        events += "open ${nameOf(modelPath)}"
        onOpen(modelPath)
        return object : LoadedLocalAiModel {
            override fun createSession(temperature: Float, topK: Int): LocalAiSession = object : LocalAiSession {
                override fun generateAsync(prompt: String): CompletableFuture<String> {
                    events += "prompt ${nameOf(modelPath)}"
                    return onPrompt(modelPath, prompt)
                }

                override fun cancel() = onCancel(modelPath)

                override fun close() = Unit
            }

            override fun close() {
                events += "close ${nameOf(modelPath)}"
            }
        }
    }
}

internal class FakeActiveModelSource : ActiveModelSource {
    private val _state = MutableStateFlow<AiModelState>(AiModelState.NotInstalled)
    override val state: StateFlow<AiModelState> = _state

    @Volatile
    private var inUse: Pair<Long, ActiveModelDescriptor?> = 0L to null

    fun use(file: File?, generation: Long, catalogId: String? = null) {
        val descriptor = file?.let { ActiveModelDescriptor(it, it.name, it.length(), generation, catalogId) }
        inUse = generation to descriptor
        _state.value = descriptor?.let { AiModelState.Installed(it.displayName, it.sizeBytes) } ?: AiModelState.NotInstalled
    }

    override fun currentGeneration(): Long = inUse.first

    override fun activeModelDescriptor(): ActiveModelDescriptor? = inUse.second
}

/** The real minimum is 1 MiB, which would refuse every payload of these tests. */
internal fun testModelStore(
    directory: File,
    moveFile: (File, File) -> Boolean = { from, to -> from.renameTo(to) },
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
): LocalModelStore = LocalModelStore(directory, minValidBytes = 16L, ioDispatcher = dispatcher, moveFile = moveFile)

internal fun liteRtLmBytes(size: Int = 64, fill: Byte = 0x11): ByteArray = ByteArray(size) { fill }.apply {
    "LITERTLM".toByteArray(Charsets.US_ASCII).copyInto(this)
}

internal fun taskBytes(size: Int = 64): ByteArray = ByteArray(size) { 0x42 }.apply {
    byteArrayOf(0x50, 0x4B, 0x03, 0x04).copyInto(this)
}
