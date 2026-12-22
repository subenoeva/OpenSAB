package com.opensab.app.ui.backup

import androidx.lifecycle.viewModelScope
import com.opensab.app.R
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.domain.backup.BackupException
import com.opensab.domain.backup.BackupLimits
import com.opensab.domain.backup.BackupProblem
import com.opensab.domain.backup.LocalBackup
import com.opensab.domain.backup.PendingImport
import com.opensab.domain.backup.RestoreNotUndoneException
import com.opensab.domain.ride.importer.GpxException
import com.opensab.domain.ride.importer.GpxProblem
import com.opensab.logging.Log
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject

/**
 * Backup, restore and GPX import. What was read waits in [pending], changing nothing, until the
 * rider confirms; leaving the screen discards it.
 */
@HiltViewModel
class BackupViewModel @Inject constructor(
    private val backup: LocalBackup,
    private val files: BackupFiles,
) : BaseViewModel<BackupUiState, BackupUiIntent, Nothing>(BackupUiState()) {

    private var pending: PendingImport? = null

    init {
        viewModelScope.launch { backup.waiting.collect { updateState { copy(waiting = it) } } }
    }

    override suspend fun handleIntent(intent: BackupUiIntent) {
        when (intent) {
            is BackupUiIntent.SetIncludeSensitive -> updateState { copy(includeSensitive = intent.include) }
            is BackupUiIntent.Export -> working(R.string.backup_error_save, BackupPresentation::exportError) { export(intent.document) }
            BackupUiIntent.ExportCancelled -> updateState { copy(includeSensitive = false) }
            is BackupUiIntent.OpenBackup -> working(R.string.backup_error_open) { openBackup(intent.document) }
            is BackupUiIntent.OpenGpx -> if (intent.documents.isNotEmpty()) working(R.string.backup_error_open) { openGpx(intent.documents) }
            BackupUiIntent.Confirm -> confirm()
            BackupUiIntent.Cancel -> drop()
        }
    }

    private suspend fun export(document: String) {
        val sensitive = currentState.includeSensitive
        // Asked again each time, however this one ends: a box left ticked would be a leak in the next backup.
        updateState { copy(includeSensitive = false) }
        val written = withTemp { temp ->
            // Whole on this side first: a failure while reading the rides never touches the rider's file.
            // A document that never opened may be an older backup, still whole.
            val (written, target) = try {
                backup.write(temp, sensitive) to files.create(document)
            } catch (e: Exception) {
                dropIfEmpty(document)
                throw e
            }
            try {
                target.use { out -> temp.inputStream().use { it.copyCancellable(out) } }
            } catch (e: Exception) {
                files.delete(document)
                throw e
            }
            written
        }
        updateState {
            copy(
                result = BackupResult(
                    failed = false,
                    lines = listOfNotNull(
                        BackupLine.Count(R.plurals.backup_done_saved, written.rides),
                        written.incomplete.takeIf { it > 0 }?.let { BackupLine.Count(R.plurals.backup_done_incomplete, it) },
                        // The picker may outlive the process, and the tick does not.
                        BackupLine.Text(if (sensitive) R.string.backup_done_sensitive else R.string.backup_done_not_sensitive),
                    ),
                ),
            )
        }
    }

    /** The picker creates the document before there is anything to put in it; an older backup is not empty. */
    private fun dropIfEmpty(document: String) {
        if (runCatching { files.open(document).use { it.read() } }.getOrNull() == -1) files.delete(document)
    }

    private suspend fun openBackup(document: String) {
        drop()
        val read = withTemp { temp ->
            files.open(document).use { input -> temp.outputStream().use { input.copyCancellable(it, BackupLimits().archiveBytes) } }
            backup.read(temp)
        }
        pending = read
        updateState { copy(confirmation = BackupPresentation.confirmation(read)) }
    }

    private suspend fun openGpx(documents: List<String>) {
        drop()
        val read = backup.readGpx(documents.map { document -> { files.open(document) } })
        if (read.staged.rides.isEmpty()) {
            backup.discard(read)
            updateState { copy(result = BackupResult(failed = false, lines = listOf(BackupLine.Text(R.string.backup_nothing_new)))) }
            return
        }
        pending = read
        updateState { copy(confirmation = BackupPresentation.confirmation(read)) }
    }

    private suspend fun confirm() {
        val confirmed = pending ?: return
        pending = null
        updateState { copy(confirmation = null) }
        working(R.string.backup_error_apply) {
            val safetyKept = backup.apply(confirmed)
            val done = if (confirmed is PendingImport.Backup) R.string.backup_done_restored else R.string.backup_done_imported
            updateState { copy(result = BackupResult(failed = false, lines = listOfNotNull(BackupLine.Text(done), BackupLine.Text(R.string.backup_done_safety_kept).takeIf { safetyKept }))) }
        }
    }

    private fun drop() {
        pending?.let(backup::discard)
        pending = null
        updateState { copy(confirmation = null) }
    }

    override fun onCleared() {
        pending?.let(backup::discard)
        pending = null
    }

    private suspend fun working(fallback: Int, textOf: (Exception) -> Int? = BackupPresentation::error, block: suspend () -> Unit) {
        updateState { copy(busy = true, result = null) }
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The kind of failure only: a message could quote the file or its address.
            Log.w("Backup screen: %s", e::class.java.simpleName)
            updateState { copy(result = BackupResult(failed = true, lines = listOf(BackupLine.Text(textOf(e) ?: fallback)))) }
        } finally {
            updateState { copy(busy = false) }
        }
    }

    private suspend fun <T> withTemp(block: suspend (File) -> T): T = withContext(Dispatchers.IO) {
        files.clearTemp()
        try {
            block(files.temp())
        } finally {
            files.clearTemp()
        }
    }

    private suspend fun InputStream.copyCancellable(out: OutputStream, max: Long = Long.MAX_VALUE) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = read(buffer)
            if (read < 0) return
            total += read
            if (total > max) throw BackupException(BackupProblem.TOO_LARGE)
            out.write(buffer, 0, read)
        }
    }
}

internal object BackupPresentation {

    fun confirmation(pending: PendingImport): BackupConfirmation {
        fun count(id: Int, count: Int) = count.takeIf { it > 0 }?.let { BackupLine.Count(id, it) }
        val rides = listOfNotNull(
            count(R.plurals.backup_confirm_rides, pending.staged.rides.size),
            count(R.plurals.backup_confirm_present, pending.staged.alreadyPresent),
        )
        val expiring = listOfNotNull(count(R.plurals.backup_confirm_expiring, pending.expiring))
        return when (pending) {
            is PendingImport.Gpx -> BackupConfirmation(
                R.string.backup_confirm_gpx_title,
                R.string.backup_confirm_import,
                rides + listOfNotNull(count(R.plurals.backup_confirm_refused, pending.refused.size)) + expiring,
            )
            is PendingImport.Backup -> {
                val sensitive = pending.sensitive
                val contact = sensitive?.takeIf { it.hasContact && !pending.keepsSafety }?.contactPhone?.trim().orEmpty()
                val actions = pending.garageActions
                val personal = listOfNotNull(
                    contact.takeIf { it.isNotEmpty() }?.let {
                        BackupLine.Text(R.string.backup_confirm_contact, short(listOf(sensitive?.contactName.orEmpty().trim(), it).filter(String::isNotEmpty).joinToString(" · ")))
                    },
                    actions.takeIf { it.isNotEmpty() }?.let { BackupLine.Text(R.string.backup_confirm_garage, short(it.joinToString())) },
                ).ifEmpty { listOf(BackupLine.Text(R.string.backup_confirm_not_sensitive)) }
                val without = listOfNotNull(
                    BackupLine.Text(R.string.backup_confirm_no_phrases).takeIf { sensitive == null },
                    BackupLine.Text(R.string.backup_confirm_no_motorcycle).takeIf { sensitive == null && pending.staged.rides.isNotEmpty() },
                )
                BackupConfirmation(
                    R.string.backup_confirm_restore_title,
                    R.string.backup_confirm_restore,
                    listOf(BackupLine.Text(R.string.backup_confirm_settings)) + rides + without + personal +
                        listOfNotNull(count(R.plurals.backup_confirm_omitted, pending.omitted)) + expiring +
                        BackupLine.Text(R.string.backup_confirm_trust),
                )
            }
        }
    }

    private fun short(text: String): String = if (text.length <= MAX_ARG) text else text.take(MAX_ARG) + "…"

    /** Null for what has no text of its own. */
    fun error(failure: Exception): Int? = when (failure) {
        is BackupException -> when (failure.problem) {
            BackupProblem.NOT_A_BACKUP -> R.string.backup_error_not_backup
            BackupProblem.NEWER_VERSION -> R.string.backup_error_newer
            BackupProblem.DAMAGED -> R.string.backup_error_damaged
            BackupProblem.TOO_LARGE -> R.string.backup_error_too_large
        }
        is GpxException -> when (failure.problem) {
            GpxProblem.NOT_GPX -> R.string.backup_error_not_gpx
            GpxProblem.TOO_LARGE -> R.string.backup_error_too_large
            GpxProblem.NO_TRACK -> R.string.backup_error_gpx_no_track
            GpxProblem.NO_TIMES -> R.string.backup_error_gpx_no_times
        }
        is RestoreNotUndoneException -> R.string.backup_error_apply_later
        else -> null
    }

    /** The same failures while writing: the file at fault is the one being made, and it was not kept. */
    fun exportError(failure: Exception): Int? = when ((failure as? BackupException)?.problem) {
        null -> null
        BackupProblem.TOO_LARGE -> R.string.backup_error_save_too_large
        else -> R.string.backup_error_save_check
    }

    private const val MAX_ARG = 200
}
