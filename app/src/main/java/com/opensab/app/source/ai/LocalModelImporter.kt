package com.opensab.app.source.ai

import android.system.ErrnoException
import android.system.OsConstants
import com.opensab.domain.ai.AiLimits
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicReference

/** [name] and [sizeBytes] are what its provider says, which may be nothing or not true. */
class ModelDocument(val name: String?, val sizeBytes: Long?, val stream: InputStream)

/** Opens what the rider picked. The provider is another app and may throw anything. */
fun interface ModelDocumentOpener {
    @Throws(IOException::class)
    fun open(document: String): ModelDocument
}

sealed interface ModelImportState {
    data object Idle : ModelImportState
    data class Copying(val bytesCopied: Long, val totalBytes: Long?) : ModelImportState
}

enum class ModelImportProblem { UNREADABLE, NOT_A_MODEL, INCOMPLETE, TOO_LARGE, NO_SPACE }

/** Carries its reason through `importFrom`, which returns any exception as a failure. */
class ModelImportException(val problem: ModelImportProblem, cause: Throwable? = null) : IOException(cause)

sealed interface ModelImportOutcome {
    data class Imported(val installId: String) : ModelImportOutcome
    data class Failed(val problem: ModelImportProblem) : ModelImportOutcome
    data object Cancelled : ModelImportOutcome
}

/**
 * Copies a picked document into a folder of its own and registers it as the candidate of [library].
 * Whatever goes wrong before that leaves no folder behind, and the other models as they were.
 *
 * The name of the document is only shown: it never reaches a path nor the log.
 *
 * **Owner:** the singleton DI container (`AiModule`). One import at a time, which
 * [LocalModelCoordinator] sees to.
 */
class LocalModelImporter(
    private val library: LocalModelLibrary,
    private val opener: ModelDocumentOpener,
    private val usableSpaceBytes: () -> Long,
    private val totalRamBytes: () -> Long,
    private val isOutOfSpace: (Throwable) -> Boolean = ::isOutOfSpace,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow<ModelImportState>(ModelImportState.Idle)
    val state: StateFlow<ModelImportState> = _state.asStateFlow()

    private val current = AtomicReference<Run?>()

    /** True if it was in time. False with nothing to cancel, or once the copy is being installed. */
    fun cancel(): Boolean = current.get()?.cancel() ?: false

    /**
     * Cancelling the caller cancels the copy on the spot, like [cancel], and until the copy is
     * installed nothing of it is left. From then on it is registered, even for a caller who has gone.
     */
    suspend fun importDocument(document: String): ModelImportOutcome {
        val run = Run()
        val caller = currentCoroutineContext().job
        // A child without a body: cancelling the caller completes it at once, on the cancelling thread,
        // so the blocked read is freed even if it holds the only thread there is.
        val leaving = Job(caller)
        leaving.invokeOnCompletion { cause -> if (cause != null) run.cancel() }
        current.set(run)
        val outcome = try {
            withContext(NonCancellable + ioDispatcher) { copyAndRegister(document, run, caller) }
        } finally {
            current.set(null)
            leaving.complete()
        }
        caller.ensureActive()
        return outcome
    }

    private suspend fun copyAndRegister(document: String, run: Run, caller: Job): ModelImportOutcome {
        val startNs = System.nanoTime()
        var install: ModelInstall? = null
        var copied = 0L
        var registered = false
        // Opening can take long on a cloud provider, so it already counts as copying.
        _state.value = ModelImportState.Copying(0L, null)
        val outcome = try {
            run.ensureCopying()
            val source = open(document)
            closing(source.stream) {
                run.attach(source.stream)
                val declared = source.sizeBytes?.takeIf { it > 0L }
                val limit = maxModelBytes()
                if (declared != null && declared > limit) refuse(ModelImportProblem.TOO_LARGE)
                requireSpaceFor(declared ?: 0L)
                _state.value = ModelImportState.Copying(0L, declared)

                val header = readHeader(source.stream)
                val internalName = internalNameFor(header, source.name)
                val created = library.createInstall().also { install = it }
                created.store.importFrom(
                    displayName = cleanModelName(source.name, internalName),
                    beforePromote = {
                        caller.ensureActive()
                        run.commit()
                        // It cannot be cancelled any more, and the screen stops offering it.
                        _state.value = ModelImportState.Idle
                    },
                ) {
                    CheckedStream(run, header, source.stream, declared, limit) { copied = it }
                }.onFailure { throw it }
                if (!library.register(created.installId)) refuse(ModelImportProblem.UNREADABLE)
                registered = true
                ModelImportOutcome.Imported(created.installId)
            }
        } catch (_: CancellationException) {
            ModelImportOutcome.Cancelled
        } catch (e: Exception) {
            // Closing the stream under a read makes it fail, and that is not the provider's fault.
            if (run.isCancelled) ModelImportOutcome.Cancelled else ModelImportOutcome.Failed(problemOf(e))
        } finally {
            if (!registered) install?.let { library.discard(it.installId) }
            _state.value = ModelImportState.Idle
        }
        val result = when (outcome) {
            is ModelImportOutcome.Imported -> "done"
            is ModelImportOutcome.Failed -> outcome.problem.name
            ModelImportOutcome.Cancelled -> "cancelled"
        }
        Log.i("Model import: $result, $copied bytes in ${(System.nanoTime() - startNs) / 1_000_000L}ms")
        return outcome
    }

    private fun open(document: String): ModelDocument = reading { opener.open(document) }

    private fun maxModelBytes(): Long {
        val ram = totalRamBytes()
        if (ram <= 0L) return MAX_BYTES_WITH_UNKNOWN_RAM
        return (ram - AiLimits.MEMORY_HEADROOM_BYTES).coerceAtLeast(0L)
    }

    /** Zero free bytes means that nobody knows, as in [LocalModelStore]. */
    private fun requireSpaceFor(bytes: Long) {
        val free = usableSpaceBytes()
        if (free > 0L && free < bytes + FREE_SPACE_MARGIN_BYTES) refuse(ModelImportProblem.NO_SPACE)
    }

    private fun readHeader(stream: InputStream): ByteArray = reading {
        val header = ByteArray(LITERTLM_MAGIC.size)
        var filled = 0
        while (filled < header.size) {
            val read = stream.read(header, filled, header.size - filled)
            if (read == -1) break
            filled += read
        }
        header.copyOf(filled)
    }

    /** Any ZIP has the header of a `.task`, so only the name tells it from an APK or a text document. */
    private fun internalNameFor(header: ByteArray, name: String?): String = when {
        header.contentEquals(LITERTLM_MAGIC) -> LocalModelStore.MODEL_LITERTLM_FILE_NAME
        header.size == LITERTLM_MAGIC.size &&
            header.copyOf(ZIP_MAGIC.size).contentEquals(ZIP_MAGIC) &&
            name?.trim()?.endsWith(TASK_EXTENSION, ignoreCase = true) == true -> LocalModelStore.MODEL_FILE_NAME
        else -> refuse(ModelImportProblem.NOT_A_MODEL)
    }

    private fun problemOf(e: Exception): ModelImportProblem = when {
        e is ModelImportException -> e.problem
        e is IllegalArgumentException -> ModelImportProblem.NOT_A_MODEL
        isOutOfSpace(e) -> ModelImportProblem.NO_SPACE
        else -> ModelImportProblem.UNREADABLE
    }

    private fun refuse(problem: ModelImportProblem): Nothing = throw ModelImportException(problem)

    /** Everything the provider throws is the provider's fault, whatever else is going on. */
    private inline fun <T> reading(block: () -> T): T = try {
        block()
    } catch (e: ModelImportException) {
        throw e
    } catch (e: IOException) {
        throw ModelImportException(ModelImportProblem.UNREADABLE, e)
    } catch (e: RuntimeException) {
        throw ModelImportException(ModelImportProblem.UNREADABLE, e)
    }

    private inline fun <T> closing(stream: InputStream, block: () -> T): T = try {
        block()
    } finally {
        closeQuietly(stream)
    }

    private enum class Phase { COPYING, CANCELLED, COMMITTING }

    /** One import. Either it is cancelled or it is committed: the first to ask wins. */
    private class Run {
        private val phase = AtomicReference(Phase.COPYING)
        private val stream = AtomicReference<InputStream?>()

        val isCancelled: Boolean get() = phase.get() == Phase.CANCELLED

        fun cancel(): Boolean {
            if (!phase.compareAndSet(Phase.COPYING, Phase.CANCELLED)) return false
            stream.get()?.let(::closeQuietly)
            return true
        }

        fun commit() {
            if (!phase.compareAndSet(Phase.COPYING, Phase.COMMITTING)) throw CancellationException("Import cancelled")
        }

        fun ensureCopying() {
            if (isCancelled) throw CancellationException("Import cancelled")
        }

        /** Whichever comes last, this or [cancel], sees the other and closes [opened]. */
        fun attach(opened: InputStream) {
            stream.set(opened)
            if (isCancelled) closeQuietly(opened)
            ensureCopying()
        }
    }

    /** The whole document, [header] included, with every check that has to happen as it goes by. */
    private inner class CheckedStream(
        private val run: Run,
        private val header: ByteArray,
        private val source: InputStream,
        private val declaredBytes: Long?,
        private val maxBytes: Long,
        private val onProgress: (Long) -> Unit,
    ) : InputStream() {
        private var passed = 0L
        private var published = 0L
        private var spaceCheckedAt = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val read = if (passed < header.size) {
                minOf(len, header.size - passed.toInt()).also { header.copyInto(b, off, passed.toInt(), passed.toInt() + it) }
            } else {
                reading { source.read(b, off, len) }
            }
            run.ensureCopying()
            if (read == -1) {
                if (declaredBytes != null && passed < declaredBytes) refuse(ModelImportProblem.INCOMPLETE)
                return -1
            }
            passed += read
            onProgress(passed)
            if (passed > maxBytes) refuse(ModelImportProblem.TOO_LARGE)
            if (declaredBytes == null && passed - spaceCheckedAt >= SPACE_CHECK_STEP_BYTES) {
                spaceCheckedAt = passed
                requireSpaceFor(0L)
            }
            if (passed - published >= PROGRESS_STEP_BYTES) {
                published = passed
                _state.value = ModelImportState.Copying(passed, declaredBytes)
            }
            return read
        }

        override fun close() = closeQuietly(source)
    }

    private companion object {
        const val FREE_SPACE_MARGIN_BYTES = 64L * 1024L * 1024L
        const val MAX_BYTES_WITH_UNKNOWN_RAM = 4L * 1024L * 1024L * 1024L
        const val PROGRESS_STEP_BYTES = 1024L * 1024L
        const val SPACE_CHECK_STEP_BYTES = 16L * 1024L * 1024L
        const val TASK_EXTENSION = ".task"
        val LITERTLM_MAGIC = "LITERTLM".toByteArray(Charsets.US_ASCII)
        val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

        /** What has been read is read: a provider that fails to close changes nothing. */
        fun closeQuietly(stream: InputStream) {
            try {
                stream.close()
            } catch (_: Exception) {
                // Nothing left to release on this side.
            }
        }
    }
}

/** The name to show: without control characters or changes of text direction, and not too long. */
internal fun cleanModelName(name: String?, fallback: String): String {
    val clean = name.orEmpty().filterNot { it.isISOControl() || it in DIRECTION_AND_LINE_MARKS }.trim()
    val cut = when {
        clean.length <= MAX_NAME_LENGTH -> clean
        clean[MAX_NAME_LENGTH - 1].isHighSurrogate() -> clean.take(MAX_NAME_LENGTH - 1)
        else -> clean.take(MAX_NAME_LENGTH)
    }
    return cut.trim().ifEmpty { fallback }
}

private const val MAX_NAME_LENGTH = 80

private val DIRECTION_AND_LINE_MARKS: Set<Char> =
    setOf('\u061C', '\u200E', '\u200F') + ('\u2028'..'\u202E') + ('\u2066'..'\u2069')

/** Whether the phone said, anywhere in the chain of causes, that the disk is full. */
internal fun isOutOfSpace(error: Throwable): Boolean =
    generateSequence(error) { it.cause }.take(MAX_CAUSES).any { it is ErrnoException && it.errno == OsConstants.ENOSPC }

private const val MAX_CAUSES = 16
