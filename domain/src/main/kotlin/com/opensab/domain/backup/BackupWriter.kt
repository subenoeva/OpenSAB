package com.opensab.domain.backup

import com.opensab.domain.ride.importer.RideImportRules
import com.opensab.domain.ride.store.LoadedRide
import com.opensab.domain.ride.store.RideEventCodec
import com.opensab.domain.ride.store.RideIds
import com.opensab.domain.ride.store.RideJson
import com.opensab.domain.ride.store.TrackCodec
import com.opensab.domain.settings.AppSettings
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Writes one backup, a ride at a time. [finish] adds the manifest: a file without it was cut short. */
internal class BackupWriter(out: OutputStream, private val nowMillis: Long, private val limits: BackupLimits = BackupLimits()) : Closeable {

    private val zip = ZipOutputStream(out)
    private var rides = 0
    private var fixes = 0L
    private var events = 0L
    private var entries = 0
    private var unpacked = 0L
    private val written = mutableSetOf<String>()

    fun settings(settings: AppSettings) =
        entry(BackupFormat.SETTINGS, BackupFormat.json.encodeToString(AppSettings.serializer(), BackupSettings.withoutSensitive(settings)).encodeToByteArray())

    fun sensitive(sensitive: SensitiveSettings) =
        entry(BackupFormat.SENSITIVE, BackupFormat.json.encodeToString(SensitiveSettings.serializer(), sensitive).encodeToByteArray())

    /**
     * False when the ride, or part of it, could not go in: still recording, unreadable here or past
     * the limits. [withMotorcycle] is for a backup with the sensitive part.
     */
    fun ride(ride: LoadedRide, withMotorcycle: Boolean): Boolean {
        val segments = ride.segments.filter { it.document != null && it.readable && it.fixes.isNotEmpty() }
        val document = ride.document.copy(segmentIds = segments.map { it.document!!.id }, summary = null, unsupported = false)
            .let { if (withMotorcycle) it else BackupSettings.withoutMotorcycle(it) }
        if (!RideImportRules.accepts(segments.map { it.fixes }, nowMillis)) return false
        if (!RideIds.isValid(document.id) || !document.segmentIds.all(RideIds::isValid)) return false
        if (document.id in written || document.segmentIds.toSet().size != segments.size) return false

        val files = mutableListOf(BackupFormat.ride(document.id, BackupFormat.RIDE) to RideJson.encodeRide(document).encodeToByteArray())
        for (segment in segments) {
            val id = segment.document!!.id
            val track = ByteArrayOutputStream(TrackCodec.HEADER_SIZE + segment.fixes.size * TrackCodec.RECORD_SIZE)
            track.write(TrackCodec.header(segment.document.startMillis))
            segment.fixes.forEach { track.write(TrackCodec.encode(it)) }
            files += BackupFormat.segment(document.id, id, BackupFormat.SEGMENT) to RideJson.encodeSegment(segment.document).encodeToByteArray()
            files += BackupFormat.segment(document.id, id, BackupFormat.TRACK) to track.toByteArray()
            if (segment.events.isNotEmpty()) {
                files += BackupFormat.segment(document.id, id, BackupFormat.EVENTS) to
                    segment.events.joinToString("") { RideEventCodec.encodeLine(it) + "\n" }.encodeToByteArray()
            }
        }
        if (files.any { (name, bytes) -> bytes.size > limits.forEntry(name) }) return false
        files.forEach { (name, bytes) -> entry(name, bytes) }
        written += document.id
        rides++
        fixes += segments.sumOf { it.fixes.size }
        events += segments.sumOf { it.events.size }
        return segments.size == ride.segments.size
    }

    private fun entry(name: String, bytes: ByteArray) {
        unpacked += bytes.size
        if (bytes.size > limits.forEntry(name) || ++entries > limits.entries || unpacked > limits.unpackedBytes) {
            throw BackupException(BackupProblem.TOO_LARGE)
        }
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    fun finish() {
        val manifest = BackupManifest(BackupFormat.ID, BackupFormat.VERSION, nowMillis, rides, fixes, events)
        entry(BackupFormat.MANIFEST, BackupFormat.json.encodeToString(BackupManifest.serializer(), manifest).encodeToByteArray())
        zip.finish()
    }

    override fun close() = zip.close()
}
