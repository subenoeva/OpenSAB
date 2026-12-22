package com.opensab.domain.backup

import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.garage.GarageUrlOrigin
import com.opensab.domain.ride.importer.GpxException
import com.opensab.domain.ride.importer.GpxProblem
import com.opensab.domain.ride.importer.GpxReader
import com.opensab.domain.ride.importer.RideImportRules
import com.opensab.domain.ride.store.RideImporter
import com.opensab.domain.ride.store.RideLibrary
import com.opensab.domain.ride.store.StagedImport
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.SettingsRepository
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream

/** [incomplete] rides are not in the backup, or not whole. */
data class BackupWritten(val rides: Int, val incomplete: Int)

/** Something read, checked and staged, that changes nothing until it is confirmed. */
sealed interface PendingImport {
    val staged: StagedImport

    /** Rides that the retention in force after the import deletes when the next session starts. */
    val expiring: Int

    class Backup internal constructor(
        override val staged: StagedImport,
        override val expiring: Int,
        internal val settings: AppSettings,
        val sensitive: SensitiveSettings?,
        /** This phone's crash detection protects the rider: it stays, and the one in the backup is not used. */
        val keepsSafety: Boolean,
    ) : PendingImport

    class Gpx internal constructor(
        override val staged: StagedImport,
        override val expiring: Int,
        /** Files with nothing to import, and why. */
        val refused: List<GpxProblem>,
    ) : PendingImport
}

/** The restore failed and could not be undone yet: the next start does it. */
class RestoreNotUndoneException(cause: Throwable) : IOException("Restore failed, not undone yet", cause)

/** Writes and reads the rider's own backup file, and brings in rides recorded by other apps. */
class LocalBackup(
    private val settings: SettingsRepository,
    private val secrets: GarageSecretStore,
    private val library: RideLibrary,
    private val importer: RideImporter,
    /** Exists only while a restore is under way. */
    private val journal: File,
    private val clock: () -> Long,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    /** See [RideLibrary.waiting]. */
    val waiting: StateFlow<Int> get() = library.waiting

    private val restoring = Mutex()
    private var settled = false

    /**
     * Finishes or undoes a restore that the death of the process cut. Cheap once it has run, so
     * whatever acts on the settings by itself calls it first. False while it could not be done.
     */
    suspend fun recover(): Boolean = restoring.withLock {
        if (settled) return@withLock true
        withContext(NonCancellable + io) {
            try {
                settle()
                true
            } catch (e: Exception) {
                Log.e("A restore that was cut could not be settled yet: %s", e::class.java.simpleName)
                false
            }
        }
    }

    /** @throws BackupException when the backup would not read back: it is read whole before it is given for good. */
    suspend fun write(file: File, includeSensitive: Boolean): BackupWritten = withContext(io) {
        requireSettled()
        library.flush()
        val current = settings.getSettings()
        var written = 0
        // What still waits for its place in the log is not in the log to be saved.
        var incomplete = library.waiting.value
        BackupWriter(file.outputStream().buffered(), clock()).use { backup ->
            backup.settings(current)
            if (includeSensitive) backup.sensitive(sensitiveOf(current))
            for (document in library.rides.value) {
                currentCoroutineContext().ensureActive()
                val ride = library.load(document.id)
                if (ride == null) {
                    // Deleted meanwhile is nothing to tell; still in the log is a ride left out.
                    if (library.rides.value.any { it.id == document.id }) incomplete++
                } else if (backup.ride(ride, withMotorcycle = includeSensitive)) {
                    written++
                } else {
                    incomplete++
                }
            }
            backup.finish()
        }
        BackupReader(file, clock()).use { backup ->
            for (ride in backup.rides()) currentCoroutineContext().ensureActive()
        }
        Log.i("Backup written: %d ride(s), %d incomplete", written, incomplete)
        BackupWritten(written, incomplete)
    }

    private fun sensitiveOf(current: AppSettings) = SensitiveSettings(
        contactName = current.safety.emergencyContactName,
        contactPhone = current.safety.emergencyContactPhone,
        garage = current.garage,
        tokens = current.garage.actions.mapNotNull { action -> secrets.getToken(action.id, action.url)?.let { action.id to it } }.toMap(),
    )

    /** @throws BackupException when [file] is not a backup this version can bring back whole. */
    suspend fun read(file: File): PendingImport.Backup = withContext(io) {
        requireSettled()
        BackupReader(file, clock()).use { backup ->
            val keepsSafety = BackupSettings.protects(settings.getSettings().safety)
            val staged = importer.stage(backup.rides())
            val retention = backup.settings.rides.retention
            val expiring = (library.rides.value + staged.rides).count { retention.expires(it, clock()) }
            PendingImport.Backup(staged, expiring, backup.settings, backup.sensitive, keepsSafety)
        }
    }

    /** A file that cannot be read is counted and the others go on. @throws GpxException when none could. */
    suspend fun readGpx(files: List<() -> InputStream>): PendingImport.Gpx = withContext(io) {
        requireSettled()
        val refused = mutableListOf<GpxProblem>()
        val now = clock()
        val rides = files.asSequence().flatMap { open ->
            try {
                val tracks = open().use { GpxReader.read(it, now) }
                if (tracks.any { !RideImportRules.accepts(it.segments, now) }) throw GpxException(GpxProblem.TOO_LARGE)
                tracks.map { it.toRide() }
            } catch (e: GpxException) {
                refused += e.problem
                emptyList()
            }
        }
        val staged = importer.stage(rides)
        if (refused.isNotEmpty() && refused.size == files.size) {
            importer.discard(staged)
            throw GpxException(refused.first())
        }
        val retention = settings.getSettings().rides.retention
        PendingImport.Gpx(staged, staged.rides.count { retention.expires(it, now) }, refused)
    }

    fun discard(pending: PendingImport) = importer.discard(pending.staged)

    private suspend fun requireSettled() {
        if (!recover()) throw IOException("An earlier restore is not settled")
    }

    /**
     * All of it or none, also if the process dies: [recover] then finishes it or undoes it. Leaving
     * the screen does not stop it.
     * @return whether the crash detection of this phone was kept instead of the one in the backup.
     * @throws RestoreNotUndoneException when it failed and the next start has to undo it.
     */
    suspend fun apply(pending: PendingImport): Boolean = restoring.withLock {
        withContext(NonCancellable + io) {
            when (pending) {
                is PendingImport.Gpx -> {
                    importer.commit(pending.staged)
                    importer.discard(pending.staged)
                    false
                }
                is PendingImport.Backup -> restore(pending)
            }
        }
    }

    /**
     * The commit of the rides is the moment the restore takes effect. Everything before it can be
     * undone from the journal and the tokens put aside; everything after it is only tidying up.
     */
    private suspend fun restore(pending: PendingImport.Backup): Boolean {
        settle()
        val slots = pending.sensitive?.garage?.actions.orEmpty().map { TokenSlot(it.id, it.url) }
        val safetyKept: Boolean
        settled = false
        try {
            safetyKept = BackupSettings.protects(writeSettings(pending, slots).safety)
            for (slot in slots) {
                val current = secrets.getToken(slot.actionId, slot.url)
                if (current != secrets.getToken(slot.undoId, slot.url)) secrets.setToken(slot.undoId, slot.url, current)
                secrets.setToken(slot.actionId, slot.url, pending.sensitive?.tokens?.get(slot.actionId))
            }
            importer.commit(pending.staged)
        } catch (failure: Exception) {
            Log.e("Restore failed, putting everything back")
            // What cannot be put back now stays in the journal, and [recover] tries again.
            settleNowOrLater()
            runCatching { importer.discard(pending.staged) }
            throw if (settled) IOException("Restore failed", failure) else RestoreNotUndoneException(failure)
        }
        // The receipt goes with the journal, never before it: without one, the other would undo a finished restore.
        settleNowOrLater()
        return safetyKept
    }

    /**
     * The first write of a restore, and the one that says it wrote: until it lands there is nothing to
     * undo. It lands only over the settings the journal knows; if the rider has changed them, again.
     * @return the settings it replaced.
     */
    private suspend fun writeSettings(pending: PendingImport.Backup, slots: List<TokenSlot>): AppSettings {
        repeat(WRITE_ATTEMPTS) {
            val before = settings.getSettings()
            val after = BackupSettings.merge(before, pending.settings, pending.sensitive).copy(restoredBy = pending.staged.folder)
            RestoreJournal.save(journal, RestoreJournal(pending.staged.folder, before, after, slots))
            for (slot in slots) {
                secrets.setToken(slot.undoId, slot.url, secrets.getToken(slot.actionId, slot.url))
                secrets.setToken(slot.appliedId, slot.url, pending.sensitive?.tokens?.get(slot.actionId))
            }
            var written = false
            settings.updateSettings {
                written = it == before
                if (written) after else it
            }
            if (written) return before
        }
        throw IOException("The settings keep changing")
    }

    private suspend fun settleNowOrLater() {
        try {
            settle()
        } catch (e: Exception) {
            Log.w("Restore left to settle later: %s", e::class.java.simpleName)
        }
    }

    /** Leaves no journal behind: the restore it tells of ends whole or undone. Every step can run twice. */
    private suspend fun settle() {
        if (settled) return
        val entry = RestoreJournal.load(journal)
        if (entry != null) {
            if (importer.isCommitted(entry.folder)) forgetReplaced(entry) else undo(entry)
            for (slot in entry.replaced) {
                secrets.removeToken(slot.undoId, slot.url)
                secrets.removeToken(slot.appliedId, slot.url)
            }
            RestoreJournal.delete(journal)
        }
        importer.forgetReceipts()
        settled = true
    }

    /** Only what is still exactly as the restore left it. The settings go last: they say whether there is anything to undo. */
    private suspend fun undo(entry: RestoreJournal) {
        val current = settings.getSettings()
        if (current.restoredBy != entry.folder) return
        // A garage the rider has changed since stays, and so do its tokens.
        if (current.garage == entry.after.garage) {
            for (slot in entry.replaced) {
                val had = entry.before.garage.actions.any { it.id == slot.actionId && GarageUrlOrigin.of(it.url) == GarageUrlOrigin.of(slot.url) }
                if (!had || secrets.getToken(slot.actionId, slot.url) == secrets.getToken(slot.appliedId, slot.url)) {
                    secrets.setToken(slot.actionId, slot.url, secrets.getToken(slot.undoId, slot.url))
                }
            }
        }
        settings.updateSettings { if (it.restoredBy == entry.folder) BackupSettings.undo(it, entry.before, entry.after) else it }
    }

    /** Tokens of the actions the backup replaced: nothing on the phone uses them any more. */
    private fun forgetReplaced(entry: RestoreJournal) {
        if (entry.replaced.isEmpty()) return
        val kept = entry.replaced.map { it.actionId to GarageUrlOrigin.of(it.url) }.toSet()
        for (action in entry.before.garage.actions) {
            if (action.id to GarageUrlOrigin.of(action.url) !in kept) secrets.removeToken(action.id, action.url)
        }
    }

    private companion object {
        const val WRITE_ATTEMPTS = 5
    }
}
