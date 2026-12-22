package com.opensab.domain.nav.route

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/** The one route chosen to follow, kept so that it outlives the process between two connections. */
interface RouteStore {
    /** Reads [input] whole and keeps it only if there is something to follow in it. */
    fun save(input: InputStream): GpxReadResult

    fun load(): GpxRoute?

    /** The stored route was ridden to its end. It is kept, but not followed again until asked to. */
    var finished: Boolean

    fun clear()
}

/** [RouteStore] over a private copy of the file. **Sole owner of [file] and of the marker beside it.** Blocking. */
class FileRouteStore(private val file: File) : RouteStore {

    private val marker = File(file.path + ".finished")

    override var finished: Boolean
        get() = marker.exists()
        set(value) {
            if (value) marker.writeBytes(ByteArray(0)) else marker.delete()
        }

    override fun save(input: InputStream): GpxReadResult = try {
        val bytes = bounded(input)
        if (bytes == null) {
            GpxReadResult.Failure(GpxProblem.TOO_LARGE)
        } else {
            GpxRouteReader.read(ByteArrayInputStream(bytes)).also { if (it is GpxReadResult.Success) replace(bytes) }
        }
    } catch (_: IOException) {
        GpxReadResult.Failure(GpxProblem.UNREADABLE)
    }

    override fun load(): GpxRoute? {
        if (!file.isFile) return null
        val result = try {
            file.inputStream().use(GpxRouteReader::read)
        } catch (_: IOException) {
            return null
        }
        return (result as? GpxReadResult.Success)?.route
    }

    override fun clear() {
        file.delete()
        marker.delete()
    }

    private fun bounded(input: InputStream): ByteArray? {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return bytes.toByteArray()
            if (bytes.size() + read > GpxRouteReader.MAX_BYTES) return null
            bytes.write(buffer, 0, read)
        }
    }

    private fun replace(bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val fresh = File(file.path + ".tmp")
        fresh.writeBytes(bytes)
        // The old file has to go first where a rename does not overwrite.
        if (!fresh.renameTo(file) && !(file.delete() && fresh.renameTo(file))) {
            fresh.delete()
            throw IOException("Could not store the route")
        }
        marker.delete()
    }
}
