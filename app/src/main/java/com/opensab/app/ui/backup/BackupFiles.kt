package com.opensab.app.ui.backup

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** The documents the rider picked, by address, and a private folder to work in. */
interface BackupFiles {
    @Throws(IOException::class)
    fun open(document: String): InputStream

    @Throws(IOException::class)
    fun create(document: String): OutputStream

    /** Drops a document that was left half written, or empties it where the provider cannot delete. */
    fun delete(document: String)

    fun temp(): File

    fun clearTemp()
}

/** [dir] is not among the folders the file provider shares. */
class ContentBackupFiles(private val resolver: ContentResolver, private val dir: File) : BackupFiles {

    override fun open(document: String): InputStream = guarded { resolver.openInputStream(Uri.parse(document)) }

    // Truncates: without the `t` a shorter backup over a longer file leaves the old tail behind.
    override fun create(document: String): OutputStream = guarded { resolver.openOutputStream(Uri.parse(document), "wt") }

    override fun delete(document: String) {
        val uri = Uri.parse(document)
        val deleted = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)
        // Half a backup may hold the sensitive half.
        if (!deleted) { val _ = runCatching { resolver.openOutputStream(uri, "wt")?.close() } }
    }

    override fun temp(): File = File.createTempFile("backup", ".zip", dir.apply { mkdirs() })

    override fun clearTemp() {
        dir.listFiles()?.forEach { it.delete() }
    }

    /** A provider belongs to another app and may throw anything. */
    private fun <T : Any> guarded(open: () -> T?): T = try {
        open() ?: throw FileNotFoundException("The provider gave no stream")
    } catch (e: RuntimeException) {
        throw IOException("The provider failed", e)
    }
}
