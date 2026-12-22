package com.opensab.domain.backup

import com.opensab.domain.ride.importer.RideImportRules
import com.opensab.domain.ride.store.InvalidTrackException
import com.opensab.domain.ride.store.RideEventCodec
import com.opensab.domain.ride.store.RideIds
import com.opensab.domain.ride.store.RideJson
import com.opensab.domain.ride.store.RideToImport
import com.opensab.domain.ride.store.SegmentToImport
import com.opensab.domain.ride.store.TrackCodec
import com.opensab.domain.ride.store.UnsupportedTrackVersionException
import com.opensab.domain.settings.AppSettings
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Reads a backup that anybody may have written. No entry name ever becomes a path here: names are
 * matched against [BackupFormat.allows] and looked up. Sizes are counted as they unpack, never
 * believed from the header, every entry has to match its checksum and every ride to pass [RideImportRules].
 */
internal class BackupReader(private val file: File, private val nowMillis: Long, private val limits: BackupLimits = BackupLimits()) : Closeable {

    private val zip: ZipFile
    private val entries = mutableMapOf<String, ZipEntry>()
    private val manifest: BackupManifest
    private var unpacked = 0L

    /** Only the keys the backup has, and never a sensitive one. */
    val settings: JsonObject
    val sensitive: SensitiveSettings?

    init {
        if (file.length() > limits.archiveBytes) throw BackupException(BackupProblem.TOO_LARGE)
        zip = try {
            ZipFile(file)
        } catch (e: IOException) {
            throw BackupException(BackupProblem.NOT_A_BACKUP, e)
        } catch (e: IllegalArgumentException) {
            throw BackupException(BackupProblem.NOT_A_BACKUP, e)
        }
        try {
            manifest = readManifest()
            index()
            settings = BackupSettings.public(tree(AppSettings.serializer(), BackupFormat.SETTINGS))
            sensitive = if (BackupFormat.SENSITIVE in entries) sensitive() else null
            if (sensitive?.isValid() == false) throw BackupException(BackupProblem.DAMAGED)
            if (rideIds().size != manifest.rides) throw BackupException(BackupProblem.DAMAGED)
        } catch (e: Throwable) {
            zip.close()
            throw e
        }
    }

    /** First and alone: a later version may hold files this one does not know. */
    private fun readManifest(): BackupManifest {
        val entry = zip.getEntry(BackupFormat.MANIFEST) ?: throw BackupException(BackupProblem.NOT_A_BACKUP)
        entries[BackupFormat.MANIFEST] = entry
        val text = text(BackupFormat.MANIFEST)
        val manifest = try {
            BackupFormat.json.decodeFromString(BackupManifest.serializer(), text)
        } catch (_: IllegalArgumentException) {
            throw BackupException(BackupProblem.NOT_A_BACKUP)
        }
        if (manifest.format != BackupFormat.ID || manifest.version < 1) throw BackupException(BackupProblem.NOT_A_BACKUP)
        if (manifest.version > BackupFormat.VERSION) throw BackupException(BackupProblem.NEWER_VERSION)
        return manifest
    }

    private fun index() {
        if (zip.size() > limits.entries) throw BackupException(BackupProblem.TOO_LARGE)
        entries.clear()
        for (entry in zip.entries()) {
            if (!BackupFormat.allows(entry.name) || entries.put(entry.name, entry) != null) throw BackupException(BackupProblem.DAMAGED)
        }
    }

    private fun rideIds(): List<String> =
        entries.keys.filter { it.startsWith("rides/") && it.endsWith("/${BackupFormat.RIDE}") }.map { it.split('/')[1] }

    /** An action id is half of the name its token is stored under, so it is held to the same rule as a ride's. */
    private fun SensitiveSettings.isValid(): Boolean {
        val ids = garage.actions.map { it.id }
        return ids.all(RideIds::isValid) && ids.toSet().size == ids.size
    }

    /** Every ride, read and checked as it is asked for. Consumed whole, it also proves that nothing is missing or left over. */
    fun rides(): Sequence<RideToImport> = sequence {
        val claimed = mutableSetOf(BackupFormat.MANIFEST, BackupFormat.SETTINGS, BackupFormat.SENSITIVE)
        var fixes = 0L
        var events = 0L
        for (id in rideIds()) {
            val ride = ride(id, claimed)
            fixes += ride.segments.sumOf { it.fixes.size }
            events += ride.segments.sumOf { it.events.size }
            yield(ride)
        }
        if (!claimed.containsAll(entries.keys) || fixes != manifest.fixes || events != manifest.events) throw BackupException(BackupProblem.DAMAGED)
    }

    private fun ride(id: String, claimed: MutableSet<String>): RideToImport {
        val rideName = BackupFormat.ride(id, BackupFormat.RIDE).also { claimed += it }
        val document = damagedIfItThrows { RideJson.decodeRide(text(rideName)) }
        val ids = document.segmentIds
        if (document.id != id || ids.size > RideImportRules.MAX_SEGMENTS || ids.toSet().size != ids.size) throw BackupException(BackupProblem.DAMAGED)
        var fixes = 0
        val segments = ids.map { segmentId ->
            segment(id, segmentId, claimed).also {
                fixes += it.fixes.size
                if (fixes > RideImportRules.MAX_FIXES) throw BackupException(BackupProblem.TOO_LARGE)
            }
        }
        if (!RideImportRules.accepts(segments.map { it.fixes }, nowMillis)) throw BackupException(BackupProblem.DAMAGED)
        val clean = document.copy(summary = null, unsupported = false, mileage = emptyList())
        // The motorcycle is sensitive: a file without that part has none to give.
        return RideToImport(if (sensitive == null) BackupSettings.withoutMotorcycle(clean) else clean, segments)
    }

    private fun segment(rideId: String, id: String, claimed: MutableSet<String>): SegmentToImport {
        val segmentName = BackupFormat.segment(rideId, id, BackupFormat.SEGMENT).also { claimed += it }
        val trackName = BackupFormat.segment(rideId, id, BackupFormat.TRACK).also { claimed += it }
        val eventsName = BackupFormat.segment(rideId, id, BackupFormat.EVENTS).also { claimed += it }
        val document = damagedIfItThrows { RideJson.decodeSegment(text(segmentName)) }
        val bytes = bytes(trackName)
        val fixes = try {
            TrackCodec.decode(bytes).fixes
        } catch (e: UnsupportedTrackVersionException) {
            throw BackupException(BackupProblem.NEWER_VERSION, e)
        } catch (e: InvalidTrackException) {
            throw BackupException(BackupProblem.DAMAGED, e)
        }
        if (document.id != id || fixes.isEmpty() || TrackCodec.completeLength(bytes.size) != bytes.size) throw BackupException(BackupProblem.DAMAGED)
        val events = if (eventsName in entries) {
            RideEventCodec.decodeLines(text(eventsName)).also { if (it.corruptLines > 0) throw BackupException(BackupProblem.DAMAGED) }.events
        } else {
            emptyList()
        }
        // The end decides which ride the next one continues, so it stays by the track.
        val end = document.endMillis.coerceIn(fixes.last().timeMillis, fixes.last().timeMillis + RideImportRules.FUTURE_MARGIN_MILLIS)
        return SegmentToImport(document.copy(endMillis = end), fixes, events)
    }

    private fun sensitive(): SensitiveSettings {
        val tree = tree(SensitiveSettings.serializer(), BackupFormat.SENSITIVE)
        val read = BackupFormat.json.decodeFromJsonElement(SensitiveSettings.serializer(), tree)
        var settings = BackupSettings.sensitive(read.settings)
        // Apart from the actions, so that a backup without it leaves the one here.
        (tree["garage"] as? JsonObject)?.get("enabled")?.let { settings = JsonObject(settings + ("garage" to JsonObject(mapOf("enabled" to it)))) }
        return read.copy(settings = settings)
    }

    /** As it is in the file, which tells what is not there, once it is known that [serializer] can read it. */
    private fun tree(serializer: DeserializationStrategy<*>, name: String): JsonObject = damagedIfItThrows {
        BackupFormat.json.parseToJsonElement(text(name)).also { BackupFormat.json.decodeFromJsonElement(serializer, it) }.jsonObject
    }

    private fun <T> damagedIfItThrows(block: () -> T): T = try {
        block()
    } catch (e: IllegalArgumentException) {
        // SerializationException is one. Its message quotes the text, so it does not travel as a cause.
        throw BackupException(BackupProblem.DAMAGED)
    }

    private fun text(name: String): String = bytes(name).decodeToString()

    private fun bytes(name: String): ByteArray {
        val max = limits.forEntry(name)
        val entry = entries[name] ?: throw BackupException(BackupProblem.DAMAGED)
        val out = ByteArrayOutputStream()
        val checksum = CRC32()
        try {
            zip.getInputStream(entry).use { input ->
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    unpacked += read
                    val bomb = unpacked > BackupLimits.RATIO_FROM_BYTES && unpacked > file.length() * limits.ratio
                    if (out.size() + read > max || unpacked > limits.unpackedBytes || bomb) throw BackupException(BackupProblem.TOO_LARGE)
                    checksum.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                }
            }
        } catch (e: BackupException) {
            throw e
        } catch (e: IOException) {
            throw BackupException(BackupProblem.DAMAGED, e)
        }
        // `ZipFile` leaves this to whoever reads.
        if (checksum.value != entry.crc) throw BackupException(BackupProblem.DAMAGED)
        return out.toByteArray()
    }

    override fun close() = zip.close()
}
