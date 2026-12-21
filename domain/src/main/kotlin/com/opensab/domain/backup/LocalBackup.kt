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
    ) : PendingImport

    class Gpx internal constructor(
        override val staged: StagedImport,
        override val expiring: Int,
        /** Files with nothing to import, and why. */
        val refused: List<GpxProblem>,
    ) : PendingImport
}

/** Writes and reads the rider's own backup file, and brings in rides recorded by other apps. */
class LocalBackup(
    private val settings: SettingsRepository,
    private val secrets: GarageSecretStore,
    private val library: RideLibrary,
    private val importer: RideImporter,
    private val clock: () -> Long,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    suspend fun write(file: File, includeSensitive: Boolean): BackupWritten = withContext(io) {
        library.flush()
        val current = settings.getSettings()
        var written = 0
        var incomplete = 0
        BackupWriter(file.outputStream().buffered(), clock()).use { backup ->
            backup.settings(current)
            if (includeSensitive) backup.sensitive(sensitiveOf(current))
            for (document in library.rides.value) {
                currentCoroutineContext().ensureActive()
                val ride = library.load(document.id) ?: continue
                if (backup.ride(ride)) written++ else incomplete++
            }
            backup.finish()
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
        BackupReader(file, clock()).use { backup ->
            val staged = importer.stage(backup.rides())
            val retention = backup.settings.rides.retention
            val expiring = (library.rides.value + staged.rides).count { retention.expires(it, clock()) }
            PendingImport.Backup(staged, expiring, backup.settings, backup.sensitive)
        }
    }

    /** A file that cannot be read is counted and the others go on. @throws GpxException when none could. */
    suspend fun readGpx(files: List<() -> InputStream>): PendingImport.Gpx = withContext(io) {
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

    /** All of it or none: a failure puts back the settings and tokens there were. Leaving the screen does not stop it. */
    suspend fun apply(pending: PendingImport) = withContext(NonCancellable + io) {
        when (pending) {
            is PendingImport.Gpx -> importer.commit(pending.staged)
            is PendingImport.Backup -> restore(pending)
        }
    }

    private suspend fun restore(pending: PendingImport.Backup) {
        val before = settings.getSettings()
        val incoming = pending.sensitive?.garage?.actions.orEmpty()
        val undo = mutableListOf<() -> Unit>()
        try {
            for (action in incoming) {
                val previous = secrets.getToken(action.id, action.url)
                undo += { secrets.setToken(action.id, action.url, previous) }
                secrets.setToken(action.id, action.url, pending.sensitive?.tokens?.get(action.id))
            }
            settings.updateSettings { BackupSettings.merge(it, pending.settings, pending.sensitive) }
            importer.commit(pending.staged)
        } catch (failure: Exception) {
            Log.e("Restore failed, putting everything back")
            undo.asReversed().forEach { runCatching(it) }
            runCatching { settings.updateSettings { before } }
            importer.discard(pending.staged)
            throw IOException("Restore failed", failure)
        }
        if (incoming.isNotEmpty()) forgetReplaced(before, incoming.map { it.id to GarageUrlOrigin.of(it.url) }.toSet())
    }

    /** Tokens of the actions the backup replaced: nothing on the phone uses them any more. */
    private fun forgetReplaced(before: AppSettings, kept: Set<Pair<String, String?>>) {
        for (action in before.garage.actions) {
            if (action.id to GarageUrlOrigin.of(action.url) !in kept) runCatching { secrets.removeToken(action.id, action.url) }
        }
    }
}
