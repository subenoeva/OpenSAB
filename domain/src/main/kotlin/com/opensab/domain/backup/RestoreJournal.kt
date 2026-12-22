package com.opensab.domain.backup

import com.opensab.domain.settings.AppSettings
import com.opensab.logging.Log
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Where a token lives. The one it had before the restore waits, encrypted like any other, under
 * [undoId], and the one the restore writes under [appliedId], to tell it from one the rider sets later.
 */
@Serializable
internal data class TokenSlot(val actionId: String, val url: String) {
    /** The colon keeps it apart from every imported action: their ids cannot have one. */
    val undoId: String get() = "restore-undo:$actionId"
    val appliedId: String get() = "restore-applied:$actionId"

    override fun toString(): String = "TokenSlot(actionId=$actionId)"
}

/**
 * What it takes to undo a restore, on disk before the restore changes anything. It holds the same
 * settings the settings store does, next to it, and never a token.
 */
@Serializable
internal data class RestoreJournal(
    val folder: String,
    /** The settings the restore found and the ones it writes over them, only if they are still the same. */
    val before: AppSettings,
    val after: AppSettings,
    val replaced: List<TokenSlot>,
) {
    override fun toString(): String = "RestoreJournal(<redacted>)"

    companion object {
        fun load(file: File): RestoreJournal? {
            if (!file.exists()) return null
            return try {
                BackupFormat.json.decodeFromString(serializer(), file.readText())
            } catch (_: IllegalArgumentException) {
                // Written whole or not at all, so this is a disk fault. Keeping it would block every backup for good.
                Log.e("Unreadable restore journal, dropped")
                delete(file)
                null
            }
        }

        fun save(file: File, entry: RestoreJournal) {
            file.absoluteFile.parentFile.mkdirs()
            val temp = File(file.absoluteFile.parentFile, file.name + ".tmp")
            FileOutputStream(temp).use { out ->
                out.write(BackupFormat.json.encodeToString(serializer(), entry).encodeToByteArray())
                out.fd.sync()
            }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }

        fun delete(file: File) {
            Files.deleteIfExists(file.toPath())
        }
    }
}
