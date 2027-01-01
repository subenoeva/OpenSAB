package com.opensab.app.source.ai

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.io.IOException

/** Opens the address that the system file picker gave. */
class ContentModelDocumentOpener(private val resolver: ContentResolver) : ModelDocumentOpener {

    override fun open(document: String): ModelDocument {
        val uri = Uri.parse(document)
        val (name, size) = describe(uri)
        // A provider belongs to another app and may throw anything.
        val stream = try {
            resolver.openInputStream(uri) ?: throw FileNotFoundException("The provider gave no stream")
        } catch (e: RuntimeException) {
            throw IOException("The provider failed", e)
        }
        return ModelDocument(name, size, stream)
    }

    /** Both are optional, so a provider that cannot tell them may still have the file. */
    private fun describe(uri: Uri): Pair<String?, Long?> = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val name = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val size = cursor.getColumnIndex(OpenableColumns.SIZE)
            Pair(
                if (name >= 0 && !cursor.isNull(name)) cursor.getString(name) else null,
                if (size >= 0 && !cursor.isNull(size)) cursor.getLong(size) else null,
            )
        } ?: Pair(null, null)
    } catch (_: RuntimeException) {
        Pair(null, null)
    }
}
