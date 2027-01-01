package com.opensab.app.source.ai

import com.opensab.domain.ai.AiModelState
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

enum class ModelSlot { OFFICIAL, IMPORTED }

data class ImportedModel(val installId: String, val descriptor: ActiveModelDescriptor)

data class LocalModels(
    val official: ActiveModelDescriptor? = null,
    val approved: ImportedModel? = null,
    /** Copied, and not yet known to load on this phone. Never in use. */
    val candidate: ImportedModel? = null,
    val active: ModelSlot? = null,
    val generation: Long = 0L,
)

/** One import: a folder of its own, whose name is the identity of the model in it. */
class ModelInstall(val installId: String, val store: LocalModelStore)

/** `models.json`: the only place that says which model was chosen. */
@Serializable
private data class StoredModels(
    val active: String = ACTIVE_OFFICIAL,
    val approved: String? = null,
    val candidate: String? = null,
) {
    fun names(installId: String): Boolean = installId == approved || installId == candidate
}

private const val ACTIVE_OFFICIAL = "official"
private const val ACTIVE_IMPORTED = "imported"

/**
 * Decides which local model is in use: the official one, in [directory] as it has always been, or
 * an imported one, each in a folder of its own under `imported/`.
 *
 * Every transition is one atomic write of `models.json`, followed by the deletion of what it left
 * behind, so a process death leaves the old state or the new one. A write that fails changes
 * nothing. What is in use is resolved again on every question, so a file that goes away on its own
 * counts as a change too, and the generation tells the engine.
 *
 * **Owner:** the singleton DI container (`AiModule`), for the process lifetime.
 */
class LocalModelLibrary(
    private val directory: File,
    private val official: LocalModelStore,
    private val openStore: (File) -> LocalModelStore = { LocalModelStore(it) },
    private val newInstallId: () -> String = { UUID.randomUUID().toString() },
    private val replaceFile: (from: File, to: File) -> Unit = ::replaceAtomically,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ActiveModelSource {
    private val importedDirectory = File(directory, IMPORTED_DIR_NAME)
    private val selectionFile = File(directory, SELECTION_FILE_NAME)

    /** What is in use, told apart even from a model with the same name and size. */
    private data class Identity(val slot: ModelSlot, val install: String, val path: String)

    // Guards everything below. Reentrant on purpose: an emission asks for the generation again.
    private val lock = Any()
    private var stored = StoredModels()
    private var identity: Identity? = null
    private var generation = 0L

    /** One store per folder: opening another would delete the staging file of a copy in progress. */
    private val stores = mutableMapOf<String, LocalModelStore>()

    /** Created by this process and not registered yet. */
    private val unregistered = mutableSetOf<String>()

    private val _models = MutableStateFlow(LocalModels())
    val models: StateFlow<LocalModels> = _models.asStateFlow()

    private val _state = MutableStateFlow<AiModelState>(AiModelState.NotInstalled)
    override val state: StateFlow<AiModelState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    init {
        synchronized(lock) {
            val selection = readSelection()
            if (selection != null) {
                stored = selection
                deleteOrphansLocked()
            } else {
                // Any of the folders may be the rider's model: they stay until the next choice is saved.
                Log.w("The choice of local AI model could not be read")
                stored = StoredModels(candidate = newestInstallLocked())
            }
        }
        scope.launch { official.state.collect { refresh() } }
    }

    override fun currentGeneration(): Long = synchronized(lock) { resolveLocked().generation }

    override fun activeModelDescriptor(): ActiveModelDescriptor? = synchronized(lock) { resolveLocked().inUse }

    fun refresh() {
        synchronized(lock) { resolveLocked() }
    }

    /** A new folder that nothing names yet: the next start deletes it unless it is registered. */
    fun createInstall(): ModelInstall = synchronized(lock) {
        val installId = newInstallId()
        unregistered += installId
        ModelInstall(installId, storeLocked(installId))
    }

    /** Makes a finished copy the candidate. The candidate it replaces is deleted. */
    suspend fun register(installId: String): Boolean = transition {
        if (importedLocked(installId) == null) return@transition false
        saveLocked(stored.copy(candidate = installId))
    }

    /** Drops a copy that did not become a candidate. */
    suspend fun discard(installId: String) {
        transition {
            if (isInstallId(installId) && !stored.names(installId)) deleteInstallLocked(installId)
            true
        }
    }

    /** Puts the candidate in use, or the approved model again. The approved one it replaces is deleted. */
    suspend fun approve(installId: String): Boolean = transition {
        when {
            !stored.names(installId) || importedLocked(installId) == null -> false
            installId == stored.candidate ->
                saveLocked(StoredModels(active = ACTIVE_IMPORTED, approved = installId))
            else -> saveLocked(stored.copy(active = ACTIVE_IMPORTED))
        }
    }

    /** Puts the official model in use. The approved one is kept. */
    suspend fun useOfficial(): Boolean = transition {
        official.activeModelDescriptor() != null && saveLocked(stored.copy(active = ACTIVE_OFFICIAL))
    }

    /**
     * Deletes the official model, or the imported one called [installId] (by default, the approved
     * one). `false`, with nothing changed, if it is not there or the choice could not be written.
     */
    suspend fun delete(slot: ModelSlot, installId: String? = null): Boolean = when (slot) {
        // Nothing to write: an approved model is in use only if it already was.
        ModelSlot.OFFICIAL -> official.activeModelDescriptor() != null && official.delete().also { refresh() }
        ModelSlot.IMPORTED -> transition {
            when (installId ?: stored.approved) {
                null -> false
                stored.approved -> saveLocked(stored.copy(active = ACTIVE_OFFICIAL, approved = null))
                stored.candidate -> saveLocked(stored.copy(candidate = null))
                else -> false
            }
        }
    }

    private suspend fun transition(change: () -> Boolean): Boolean = withContext(ioDispatcher) {
        synchronized(lock) { change().also { resolveLocked() } }
    }

    /** Writes, then remembers, then deletes. Nothing has changed if the write fails. */
    private fun saveLocked(next: StoredModels): Boolean {
        if (next == stored) return true
        val staged = File(directory, "$SELECTION_FILE_NAME.tmp")
        try {
            directory.mkdirs()
            staged.writeText(selectionJson.encodeToString(StoredModels.serializer(), next))
            replaceFile(staged, selectionFile)
        } catch (e: IOException) {
            staged.delete()
            Log.w("The choice of local AI model could not be saved: ${e.javaClass.simpleName}")
            return false
        }
        stored = next
        listOfNotNull(next.approved, next.candidate).forEach { unregistered -= it }
        deleteOrphansLocked()
        return true
    }

    private fun resolveLocked(): LocalModels {
        val officialModel = official.activeModelDescriptor()
        val approved = stored.approved?.let(::importedLocked)
        val candidate = stored.candidate?.let(::importedLocked)
        val now = when {
            stored.active == ACTIVE_IMPORTED && approved != null ->
                Identity(ModelSlot.IMPORTED, approved.installId, approved.descriptor.file.path)
            officialModel != null ->
                Identity(ModelSlot.OFFICIAL, officialModel.generation.toString(), officialModel.file.path)
            else -> null
        }
        if (now != identity) {
            identity = now
            generation++
        }
        val resolved = LocalModels(
            official = officialModel?.copy(generation = generation),
            approved = approved?.let { it.copy(descriptor = it.descriptor.copy(generation = generation)) },
            candidate = candidate,
            active = now?.slot,
            generation = generation,
        )
        _models.value = resolved
        _state.value = resolved.inUse?.let { AiModelState.Installed(it.displayName, it.sizeBytes) }
            ?: AiModelState.NotInstalled
        return resolved
    }

    private val LocalModels.inUse: ActiveModelDescriptor?
        get() = when (active) {
            ModelSlot.OFFICIAL -> official
            ModelSlot.IMPORTED -> approved?.descriptor
            null -> null
        }

    private fun importedLocked(installId: String): ImportedModel? {
        if (!installFolder(installId).isDirectory) return null
        return storeLocked(installId).activeModelDescriptor()?.let { ImportedModel(installId, it) }
    }

    private fun storeLocked(installId: String): LocalModelStore =
        stores.getOrPut(installId) { openStore(installFolder(installId)) }

    private fun installFolder(installId: String): File = File(importedDirectory, installId)

    private fun deleteInstallLocked(installId: String) {
        unregistered -= installId
        stores -= installId
        installFolder(installId).deleteRecursively()
    }

    private fun deleteOrphansLocked() {
        importedDirectory.list().orEmpty()
            .filter { !stored.names(it) && it !in unregistered }
            .forEach(::deleteInstallLocked)
    }

    private fun newestInstallLocked(): String? = importedDirectory.list().orEmpty()
        .filter(::isInstallId)
        .mapNotNull(::importedLocked)
        .maxByOrNull { it.descriptor.file.lastModified() }
        ?.installId

    /** Null if there is a file and it makes no sense. */
    private fun readSelection(): StoredModels? {
        if (!selectionFile.exists()) return StoredModels()
        return try {
            selectionJson.decodeFromString(StoredModels.serializer(), selectionFile.readText())
                .takeIf { listOfNotNull(it.approved, it.candidate).all(::isInstallId) }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private companion object {
        const val IMPORTED_DIR_NAME = "imported"
        const val SELECTION_FILE_NAME = "models.json"
        val selectionJson = Json { ignoreUnknownKeys = true }

        /** The name of a folder, and never a path out of `imported/`. */
        fun isInstallId(name: String): Boolean =
            name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '-' || it == '_' }
    }
}

/** Takes the place of [to] even where a plain rename refuses an existing target. */
internal fun replaceAtomically(from: File, to: File) {
    Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}
