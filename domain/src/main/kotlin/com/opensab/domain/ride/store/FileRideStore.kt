package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MergeRule
import com.opensab.domain.ride.PreviousSegment
import com.opensab.domain.ride.RideCommandSink
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.RideSummarizer
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** How long a ride is kept. Favourites never expire. */
enum class RideRetention(val days: Long?) {
    FOREVER(null), ONE_YEAR(365), TWO_YEARS(730);

    fun expires(ride: RideDocument, nowMillis: Long): Boolean =
        days != null && !ride.favorite && (ride.summary?.endMillis ?: Long.MAX_VALUE) < nowMillis - days * 86_400_000L
}

/** What the recorder and the screens ask of the store. None of it suspends the caller. */
sealed interface RideCommand {
    /** A session started: a segment exists from now, though it joins a ride only with its first fix. */
    data class Open(
        val segmentId: String,
        val sessionId: Long?,
        val vehicleAddress: String?,
        val vehicleName: String?,
        val startMillis: Long,
        val mergeWindowMillis: Long,
    ) : RideCommand

    data class Append(val segmentId: String, val fixes: List<Fix>, val events: List<RideEvent>) : RideCommand

    data class Close(val segmentId: String, val kind: CloseKind, val reason: String?, val endMillis: Long) : RideCommand

    /** The rider's "join with the previous ride": its segments move into the ride that started before it. */
    data class JoinWithPrevious(val rideId: String) : RideCommand

    /** The rider's "split this segment off": it becomes a ride of its own. */
    data class SplitSegment(val rideId: String, val segmentId: String) : RideCommand

    data class Rename(val rideId: String, val title: String?) : RideCommand

    data class SetNotes(val rideId: String, val notes: String) : RideCommand

    data class SetFavorite(val rideId: String, val favorite: Boolean) : RideCommand

    /** Deleting is deleting: no bin. The screen confirms before it asks. */
    data class Delete(val rideId: String) : RideCommand

    data object DeleteAll : RideCommand

    data class ApplyRetention(val retention: RideRetention, val nowMillis: Long) : RideCommand
}

data class LoadedSegment(
    val document: SegmentDocument?,
    val fixes: List<Fix>,
    val events: List<RideEvent>,
    /** False when the track is in a format this version cannot read; its files are kept untouched. */
    val readable: Boolean = true,
)

data class LoadedRide(val document: RideDocument, val segments: List<LoadedSegment>)

/**
 * **Sole owner of the ride directory**: the only class that creates, appends to, closes, recovers,
 * edits or deletes anything under [root]. Everything goes through one queue drained on [scope], which
 * the caller gives a dispatcher with a parallelism of one and an application lifetime: a segment is
 * closed here, after the session that recorded it is gone.
 *
 * ```
 * <root>/<rideId>/ride.json
 * <root>/<rideId>/<segmentId>/track.bin | events.ndjson | segment.json
 * <root>/.import-<id>/rides/<rideId>/...   rides staged by an import, not in the log yet
 * <root>/.import-<id>/committed            the import took effect: what is still staged moves to the log as soon as its place is free
 * ```
 */
class FileRideStore(
    private val root: File,
    private val scope: CoroutineScope,
    private val newId: () -> String,
) : RideLibrary, RideImporter {

    private sealed interface Work {
        data class Command(val command: RideCommand) : Work
        data class Flush(val done: CompletableDeferred<Unit>) : Work
        data class Load(val rideId: String, val reply: CompletableDeferred<LoadedRide?>) : Work
        data class KnownIds(val reply: CompletableDeferred<Set<String>>) : Work
        data class Commit(val staged: StagedImport, val done: CompletableDeferred<Unit>) : Work
        data class Discard(val staged: StagedImport) : Work
        data class IsCommitted(val folder: String, val reply: CompletableDeferred<Boolean>) : Work
        data object ForgetReceipts : Work
        data class DecideByTime(val segmentId: String) : Work
    }

    private class OpenSegment(val open: RideCommand.Open) {
        var rideId: String? = null
        val pendingEvents = mutableListOf<RideEvent>()
        var fixCount = 0
        var lastFix: Fix? = null
    }

    private val work = Channel<Work>(Channel.UNLIMITED)
    private val openSegments = mutableMapOf<String, OpenSegment>()
    private val closedSegments = mutableSetOf<String>()

    private val _rides = MutableStateFlow<List<RideDocument>>(emptyList())

    /** Every ride on disk, newest first. */
    override val rides: StateFlow<List<RideDocument>> = _rides.asStateFlow()

    private val _saved = MutableSharedFlow<RideDocument>(extraBufferCapacity = 16)

    /** A ride as it stands each time one of its segments closes with fixes: what the saved-ride notice reads. */
    override val saved: SharedFlow<RideDocument> = _saved.asSharedFlow()

    private val _waiting = MutableStateFlow(0)

    override val waiting: StateFlow<Int> = _waiting.asStateFlow()

    init {
        scope.launch {
            guarded("import recovery") { recoverImports() }
            guarded("recovery") { recover() }
            guarded("upgrade") { upgradeSummaries() }
            guarded("start") { refreshList() }
            for (item in work) handle(item)
        }
    }

    override fun submit(command: RideCommand) {
        work.trySend(Work.Command(command))
    }

    /** Returns once everything submitted before it has been handled. */
    override suspend fun flush() {
        val done = CompletableDeferred<Unit>()
        work.send(Work.Flush(done))
        done.await()
    }

    override suspend fun load(rideId: String): LoadedRide? {
        val reply = CompletableDeferred<LoadedRide?>()
        work.send(Work.Load(rideId, reply))
        return reply.await()
    }

    private fun handle(item: Work) {
        when (item) {
            is Work.Command -> guarded(item.command::class.simpleName.orEmpty()) { execute(item.command) }
            is Work.Flush -> item.done.complete(Unit)
            is Work.Load -> item.reply.complete(guarded("load") { readRide(item.rideId) })
            is Work.KnownIds -> item.reply.complete(guarded("known ids") { knownIds() }.orEmpty())
            is Work.Commit -> commitNow(item)
            is Work.Discard -> guarded("discard") { drop(root.resolve(item.staged.folder)) }
            is Work.IsCommitted -> item.reply.complete(root.resolve(item.folder).resolve(COMMITTED).isFile)
            is Work.ForgetReceipts -> guarded("receipts") { committedImports().forEach(::drop) }
            is Work.DecideByTime -> guarded("decide") {
                openSegments[item.segmentId]?.takeIf { it.rideId == null }?.let { decide(it, firstFix = null) }
            }
        }
    }

    /** Works outside the queue, in a folder nothing else reads, so a ride being recorded never waits for it. */
    override suspend fun stage(rides: Sequence<RideToImport>): StagedImport {
        // Answered from the queue, so recovery is over and cannot take this stage for a leftover.
        val reply = CompletableDeferred<Set<String>>()
        work.send(Work.KnownIds(reply))
        val known = reply.await().toMutableSet()

        val folder = IMPORT_PREFIX + UUID.randomUUID()
        val dir = root.resolve(folder)
        val staged = mutableListOf<RideDocument>()
        var present = 0
        var whole = false
        try {
            for (ride in rides) {
                currentCoroutineContext().ensureActive()
                val id = ride.document.id
                require(RideIds.isValid(id) && ride.segments.all { RideIds.isValid(it.document.id) }) { "Not a ride id" }
                // A joined or split ride has another id here: its segments still tell it is the same recording.
                val segments = ride.segments.filter { it.fixes.isNotEmpty() && "$id/" !in known && it.document.id !in known }
                if (segments.isEmpty()) {
                    present++
                    continue
                }
                staged += writeStaged(dir.resolve(STAGED).resolve(id), ride.document, segments)
                known += "$id/"
                known += segments.map { it.document.id }
            }
            whole = true
        } finally {
            if (!whole) dir.deleteRecursively()
        }
        return StagedImport(folder, staged, present)
    }

    /** The log and what waits to get into it. Ride ids carry a `/`, which no segment id can, so both live in one set. */
    private fun knownIds(): Set<String> = (root.listFiles().orEmpty().toList() + committedImports().flatMap(::stagedRides))
        .filter { it.isDirectory }
        .mapNotNull(::readDocument)
        .flatMapTo(mutableSetOf()) { listOf("${it.id}/") + it.segmentIds }

    private fun writeStaged(dir: File, document: RideDocument, segments: List<SegmentToImport>): RideDocument {
        for (segment in segments) {
            val segmentDir = dir.resolve(segment.document.id).apply { mkdirs() }
            FileOutputStream(segmentDir.resolve(TRACK)).use { file ->
                val out = file.buffered()
                out.write(TrackCodec.header(segment.document.startMillis))
                segment.fixes.forEach { out.write(TrackCodec.encode(it)) }
                out.flush()
                file.fd.sync()
            }
            if (segment.events.isNotEmpty()) {
                writeAtomically(segmentDir.resolve(EVENTS), segment.events.joinToString("") { RideEventCodec.encodeLine(it) + "\n" })
            }
            val last = segment.fixes.last()
            writeAtomically(
                segmentDir.resolve(SEGMENT),
                RideJson.encodeSegment(
                    segment.document.copy(fixCount = segment.fixes.size, endLatitude = last.latitude, endLongitude = last.longitude)
                ),
            )
        }
        val ride = document.copy(
            segmentIds = segments.map { it.document.id },
            summary = RideSummarizer.summarize(segments.map { it.fixes }, segments.flatMap { it.events }),
            unsupported = false,
        )
        writeAtomically(dir.resolve(RIDE), RideJson.encodeRide(ride))
        return ride
    }

    override suspend fun commit(staged: StagedImport) {
        val done = CompletableDeferred<Unit>()
        work.send(Work.Commit(staged, done))
        done.await()
    }

    override fun discard(staged: StagedImport) {
        work.trySend(Work.Discard(staged))
    }

    private fun commitNow(item: Work.Commit) {
        val dir = root.resolve(item.staged.folder)
        val moved = mutableListOf<File>()
        try {
            if (item.staged.rides.any { !dir.resolve(STAGED).resolve(it.id).resolve(RIDE).exists() }) throw IOException("The staged rides are gone")
            // From this file on, a process that dies finishes the import when it starts again.
            writeAtomically(dir.resolve(COMMITTED), "")
            for (ride in stagedRides(dir)) moved += place(ride) ?: throw IOException("The place of a ride is taken")
        } catch (e: Exception) {
            Log.e(e, "Ride import could not be committed")
            if (undoCommit(dir, moved)) {
                dir.deleteRecursively()
                guarded("list") { refreshList() }
                item.done.completeExceptionally(IOException("Ride import could not be committed", e))
                return
            }
            // It cannot be taken back, so it stands, and what has no place yet waits for one.
            placeAll(dir)
        }
        guarded("list") { refreshList() }
        countWaiting()
        Log.i("Imported %d ride(s)", item.staged.rides.size)
        item.done.complete(Unit)
    }

    /**
     * Rides back first and the mark last: cut half way, the next start still finds a whole import to
     * finish. False when something would not go back; the mark is then still there.
     */
    private fun undoCommit(dir: File, moved: List<File>): Boolean {
        for (ride in moved) {
            guarded("undoing an import") { Files.move(ride.toPath(), dir.resolve(STAGED).resolve(ride.name).toPath()) } ?: return false
        }
        return guarded("undoing an import") { Files.deleteIfExists(dir.resolve(COMMITTED).toPath()) } != null
    }

    /** Null when something else is there, which is never touched. An empty folder is nothing. */
    private fun place(ride: File): File? {
        val target = root.resolve(ride.name)
        // `delete` refuses a folder that holds anything.
        if (target.exists() && !(target.isDirectory && target.delete())) return null
        Files.move(ride.toPath(), target.toPath())
        return target
    }

    /** One that cannot be placed never holds the others back. */
    private fun placeAll(dir: File) {
        for (ride in stagedRides(dir)) {
            guarded("placing an imported ride") { place(ride) ?: Log.w("An imported ride waits: its place is taken") }
        }
    }

    private fun imports(): List<File> = root.listFiles().orEmpty().filter { it.name.startsWith(IMPORT_PREFIX) }

    /** Imports that took effect. Whatever is still staged in one is waiting for its place. */
    private fun committedImports(): List<File> = imports().filter { it.resolve(COMMITTED).isFile }

    private fun stagedRides(dir: File): List<File> = dir.resolve(STAGED).listFiles().orEmpty().toList()

    private fun countWaiting() {
        _waiting.value = guarded("waiting rides") { committedImports().sumOf { stagedRides(it).size } } ?: 0
    }

    /** A ride leaves the stage only by getting its place, so a committed import that still has one is kept. */
    private fun drop(dir: File) {
        val staged = dir.resolve(STAGED)
        // A folder that cannot be listed counts as full.
        val waiting = dir.resolve(COMMITTED).isFile && staged.exists() && staged.list()?.isEmpty() != true
        if (!waiting) dir.deleteRecursively()
    }

    /** The receipt of a committed import stays for whoever asks [isCommitted]. */
    private fun recoverImports() {
        for (dir in imports()) {
            guarded("recovery of an import") {
                if (dir.resolve(COMMITTED).isFile) placeAll(dir) else dir.deleteRecursively()
            }
        }
        countWaiting()
    }

    override suspend fun isCommitted(folder: String): Boolean {
        val reply = CompletableDeferred<Boolean>()
        work.send(Work.IsCommitted(folder, reply))
        return reply.await()
    }

    override fun forgetReceipts() {
        work.trySend(Work.ForgetReceipts)
    }

    private fun execute(command: RideCommand) {
        when (command) {
            is RideCommand.Open -> open(command)
            is RideCommand.Append -> append(command)
            is RideCommand.Close -> close(command)
            is RideCommand.JoinWithPrevious -> joinWithPrevious(command.rideId)
            is RideCommand.SplitSegment -> split(command.rideId, command.segmentId)
            is RideCommand.Rename -> edit(command.rideId) { it.copy(title = command.title?.takeIf(String::isNotBlank)) }
            is RideCommand.SetNotes -> edit(command.rideId) { it.copy(notes = command.notes) }
            is RideCommand.SetFavorite -> edit(command.rideId) { it.copy(favorite = command.favorite) }
            is RideCommand.Delete -> delete(command.rideId)
            is RideCommand.DeleteAll -> deleteAll()
            is RideCommand.ApplyRetention -> applyRetention(command.retention, command.nowMillis)
        }
    }

    private fun open(command: RideCommand.Open) {
        if (command.segmentId in openSegments || command.segmentId in closedSegments) {
            Log.w("Ride segment %s opened twice, ignoring", command.segmentId)
            return
        }
        openSegments[command.segmentId] = OpenSegment(command)
        scope.launch {
            delay(DECIDE_WITHOUT_FIX_MILLIS)
            work.trySend(Work.DecideByTime(command.segmentId))
        }
    }

    /** New ride or the previous one: with the first fix, or by time alone after [DECIDE_WITHOUT_FIX_MILLIS]. */
    private fun decide(segment: OpenSegment, firstFix: LatLon?) {
        val previous = previousSegment()
        val joins = MergeRule.joins(
            previous,
            segment.open.vehicleAddress,
            segment.open.startMillis,
            segment.open.mergeWindowMillis,
            firstFix,
        )
        if (joins && previous != null) {
            Log.i("Ride segment %s continues the previous ride", segment.open.segmentId)
            attach(segment, newRide = false, rideId = previous.rideId)
        } else {
            attach(segment, newRide = true, rideId = newId())
        }
    }

    private fun previousSegment(): PreviousSegment? = root.listFiles().orEmpty()
        .filter { it.isDirectory }
        .mapNotNull { readDocument(it.name) }
        .flatMap { ride ->
            ride.segmentIds.mapNotNull { segmentId ->
                val segment = readSegment(ride.id, segmentId) ?: return@mapNotNull null
                val end = segment.endLatitude?.let { lat -> segment.endLongitude?.let { lon -> LatLon(lat, lon) } }
                PreviousSegment(ride.id, ride.vehicleAddress, segment.endMillis, end)
            }
        }
        .maxByOrNull { it.endMillis }

    private fun append(command: RideCommand.Append) {
        val segment = openSegments[command.segmentId] ?: run {
            Log.w("Ride segment %s is not open, dropping %d fixes", command.segmentId, command.fixes.size)
            return
        }
        if (segment.rideId == null) {
            if (command.fixes.isEmpty()) {
                segment.pendingEvents += command.events
                return
            }
            decide(segment, command.fixes.first().position)
        }
        val dir = segmentDir(segment)
        if (command.fixes.isNotEmpty()) {
            FileOutputStream(dir.resolve(TRACK), true).use { out -> command.fixes.forEach { out.write(TrackCodec.encode(it)) } }
            segment.fixCount += command.fixes.size
            segment.lastFix = command.fixes.last()
        }
        appendEvents(dir, command.events)
    }

    private fun attach(segment: OpenSegment, newRide: Boolean, rideId: String) {
        segment.rideId = rideId
        val dir = segmentDir(segment).apply { mkdirs() }
        dir.resolve(TRACK).writeBytes(TrackCodec.header(segment.open.startMillis))
        val ride = if (newRide) {
            RideDocument(id = rideId, vehicleAddress = segment.open.vehicleAddress, vehicleName = segment.open.vehicleName)
        } else {
            readDocument(rideId) ?: RideDocument(id = rideId)
        }
        writeDocument(ride.copy(segmentIds = ride.segmentIds + segment.open.segmentId))
        appendEvents(dir, segment.pendingEvents)
        segment.pendingEvents.clear()
    }

    private fun close(command: RideCommand.Close) {
        val segment = openSegments.remove(command.segmentId) ?: run {
            Log.w("Ride segment %s is not open, ignoring its close", command.segmentId)
            return
        }
        closedSegments += command.segmentId
        val rideId = segment.rideId
        if (rideId == null || segment.fixCount == 0) {
            Log.i("Ride segment %s closed without a fix, nothing kept", command.segmentId)
            if (rideId != null) dropSegment(rideId, command.segmentId)
            return
        }
        writeAtomically(
            segmentDir(segment).resolve(SEGMENT),
            RideJson.encodeSegment(
                SegmentDocument(
                    id = command.segmentId,
                    sessionId = segment.open.sessionId,
                    startMillis = segment.open.startMillis,
                    endMillis = command.endMillis,
                    closeKind = command.kind,
                    closeReason = command.reason,
                    fixCount = segment.fixCount,
                    endLatitude = segment.lastFix?.latitude,
                    endLongitude = segment.lastFix?.longitude,
                )
            )
        )
        val summary = recompute(rideId)
        readDocument(rideId)?.let { _saved.tryEmit(it) }
        Log.i(
            "Ride segment %s closed (%s): %d fixes, %.1f km in the ride",
            command.segmentId,
            command.kind,
            segment.fixCount,
            (summary?.distanceMeters ?: 0.0) / 1_000.0,
        )
    }

    /**
     * A segment with a track and no `segment.json` was cut by the death of the process: its last,
     * half-written record is cut off and it closes as [CloseKind.TRUNCATED] at its last fix. Runs
     * before the queue, so before any new segment opens.
     */
    private fun recover() {
        root.listFiles().orEmpty().filter { it.isDirectory }.forEach { rideDir ->
            // One ride that cannot be recovered never stops the recovery of the others.
            guarded("recovery of ${rideDir.name}") { recoverRide(rideDir) }
        }
    }

    private fun recoverRide(rideDir: File) {
        val ride = readDocument(rideDir.name) ?: return
        var changed = false
        for (segmentId in ride.segmentIds) {
            val dir = rideDir.resolve(segmentId)
            if (dir.resolve(SEGMENT).exists()) continue
            val track = dir.resolve(TRACK)
            val length = if (track.exists()) track.length() else 0L
            val complete = TrackCodec.completeLength(length.toInt()).toLong()
            if (complete < length) RandomAccessFile(track, "rw").use { it.setLength(complete) }
            val decoded = try {
                if (track.exists()) TrackCodec.decode(track.readBytes()) else null
            } catch (e: UnsupportedTrackVersionException) {
                Log.w("Ride segment %s has track version %d, kept unread", segmentId, e.version)
                writeDocument(ride.copy(unsupported = true))
                continue
            } catch (e: InvalidTrackException) {
                // Died before the header was whole: there is nothing in it to keep.
                Log.w("Ride segment %s has an unreadable track (%s), dropped", segmentId, e.message)
                null
            }
            changed = true
            val fixes = decoded?.fixes.orEmpty()
            if (fixes.isEmpty()) {
                dir.deleteRecursively()
                continue
            }
            writeAtomically(
                dir.resolve(SEGMENT),
                RideJson.encodeSegment(
                    SegmentDocument(
                        id = segmentId,
                        startMillis = decoded!!.createdMillis,
                        endMillis = fixes.last().timeMillis,
                        closeKind = CloseKind.TRUNCATED,
                        fixCount = fixes.size,
                        endLatitude = fixes.last().latitude,
                        endLongitude = fixes.last().longitude,
                    )
                )
            )
            Log.i("Ride segment %s recovered as truncated with %d fixes", segmentId, fixes.size)
        }
        if (!changed) return
        val remaining = ride.segmentIds.filter { rideDir.resolve(it).exists() }
        if (remaining.isEmpty()) {
            rideDir.deleteRecursively()
        } else {
            writeDocument((readDocument(ride.id) ?: ride).copy(segmentIds = remaining))
            recompute(ride.id)
        }
    }

    private fun edit(rideId: String, change: (RideDocument) -> RideDocument) {
        val ride = readDocument(rideId) ?: return
        writeDocument(change(ride))
        refreshList()
    }

    /**
     * What the rider saw goes at once. A segment still recording in it moves to a ride of its own
     * first and keeps recording there: deleting never silently does nothing.
     */
    private fun delete(rideId: String) {
        detachRecording(rideId)
        root.resolve(rideId).deleteRecursively()
        Log.i("Ride %s deleted", rideId)
        refreshList()
    }

    private fun deleteAll() {
        root.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.startsWith(IMPORT_PREFIX) }
            .forEach { delete(it.name) }
        // The rides that wait are the rider's too, or they would turn up at a later start.
        committedImports().flatMap(::stagedRides).forEach { it.deleteRecursively() }
        countWaiting()
        Log.i("Every ride deleted")
        refreshList()
    }

    /** Moves the segments still recording in [rideId] to a new ride, which [close] will summarise. */
    private fun detachRecording(rideId: String) {
        val recording = openSegments.values.filter { it.rideId == rideId }
        if (recording.isEmpty()) return
        val ride = readDocument(rideId)
        val newRide = RideDocument(
            id = newId(),
            vehicleAddress = ride?.vehicleAddress,
            vehicleName = ride?.vehicleName,
            segmentIds = recording.map { it.open.segmentId },
        )
        root.resolve(newRide.id).mkdirs()
        recording.forEach { moveSegment(it.open.segmentId, from = rideId, to = newRide.id) }
        writeDocument(newRide)
    }

    /** Moves a segment's directory, and if it is still recording, where its next fixes go. */
    private fun moveSegment(segmentId: String, from: String, to: String) {
        Files.move(root.resolve(from).resolve(segmentId).toPath(), root.resolve(to).resolve(segmentId).toPath())
        openSegments[segmentId]?.takeIf { it.rideId == from }?.rideId = to
    }

    private fun segmentStart(rideId: String, segmentId: String): Long =
        openSegments[segmentId]?.open?.startMillis ?: readSegment(rideId, segmentId)?.startMillis ?: Long.MAX_VALUE

    private fun applyRetention(retention: RideRetention, nowMillis: Long) {
        if (retention.days == null) return
        _rides.value
            .filter { retention.expires(it, nowMillis) }
            .filter { ride -> openSegments.values.none { it.rideId == ride.id } }
            .forEach { root.resolve(it.id).deleteRecursively() }
        refreshList()
    }

    /** A summary written by an older summarizer is rebuilt from the track, which never changes. */
    private fun upgradeSummaries() {
        root.listFiles().orEmpty().filter { it.isDirectory }
            .mapNotNull { readDocument(it.name) }
            .filter { ride ->
                // A ride whose summary never got written (death between closing a segment and
                // summarising) is as stale as one from an older summarizer.
                val summary = ride.summary
                if (summary == null) ride.segmentIds.any { readSegment(ride.id, it) != null } else summary.summaryVersion < RideSummarizer.VERSION
            }
            .forEach { recompute(it.id) }
    }

    private fun joinWithPrevious(rideId: String) {
        val ride = readDocument(rideId) ?: return
        val start = ride.summary?.startMillis ?: return
        val previousId = _rides.value
            .filter { it.id != rideId && (it.summary?.startMillis ?: Long.MAX_VALUE) < start }
            .maxByOrNull { it.summary!!.startMillis }?.id ?: return
        // Read from disk, not the list: a segment attached since the list was last refreshed counts.
        val previous = readDocument(previousId) ?: return
        ride.segmentIds.forEach { moveSegment(it, from = rideId, to = previous.id) }
        val joined = (previous.segmentIds + ride.segmentIds).sortedBy { segmentStart(previous.id, it) }
        writeDocument(previous.copy(segmentIds = joined))
        root.resolve(rideId).deleteRecursively()
        recompute(previous.id)
    }

    private fun split(rideId: String, segmentId: String) {
        val ride = readDocument(rideId) ?: return
        if (segmentId !in ride.segmentIds || ride.segmentIds.size < 2) return
        val newRide = RideDocument(
            id = newId(),
            vehicleAddress = ride.vehicleAddress,
            vehicleName = ride.vehicleName,
            segmentIds = listOf(segmentId),
        )
        root.resolve(newRide.id).mkdirs()
        moveSegment(segmentId, from = rideId, to = newRide.id)
        writeDocument(newRide)
        writeDocument(ride.copy(segmentIds = ride.segmentIds - segmentId))
        recompute(newRide.id)
        recompute(rideId)
    }

    private fun dropSegment(rideId: String, segmentId: String) {
        root.resolve(rideId).resolve(segmentId).deleteRecursively()
        val ride = readDocument(rideId) ?: return
        val remaining = ride.segmentIds - segmentId
        if (remaining.isEmpty()) {
            root.resolve(rideId).deleteRecursively()
            refreshList()
        } else {
            writeDocument(ride.copy(segmentIds = remaining))
            recompute(rideId)
        }
    }

    private fun recompute(rideId: String): com.opensab.domain.ride.RideSummary? {
        val loaded = readRide(rideId) ?: return null
        val closed = loaded.segments.filter { it.document != null }
        val summary = RideSummarizer.summarize(closed.map { it.fixes }, closed.flatMap { it.events })
        val unsupported = loaded.segments.any { !it.readable }
        writeDocument(loaded.document.copy(summary = summary, unsupported = unsupported))
        refreshList()
        return summary
    }

    private fun readRide(rideId: String): LoadedRide? {
        val document = readDocument(rideId) ?: return null
        val segments = document.segmentIds.map { segmentId ->
            val dir = root.resolve(rideId).resolve(segmentId)
            val track = try {
                dir.resolve(TRACK).takeIf { it.exists() }?.let { TrackCodec.decode(it.readBytes()) }
            } catch (_: UnsupportedTrackVersionException) {
                null
            } catch (_: InvalidTrackException) {
                null
            }
            val readable = track != null || !dir.resolve(TRACK).exists()
            val events = dir.resolve(EVENTS).takeIf { it.exists() }?.let { RideEventCodec.decodeLines(it.readText()).events }
            val segment = readSegment(rideId, segmentId)
            LoadedSegment(segment, track?.fixes.orEmpty(), events.orEmpty(), readable)
        }
        return LoadedRide(document, segments)
    }

    private fun refreshList() {
        _rides.value = root.listFiles().orEmpty()
            .filter { it.isDirectory }
            .mapNotNull { readDocument(it.name) }
            .sortedByDescending { it.summary?.startMillis ?: Long.MIN_VALUE }
    }

    /** Null for a missing or unreadable file: one bad ride never stops the list, the merge or a new ride. */
    private fun readDocument(rideId: String): RideDocument? = readDocument(root.resolve(rideId))

    private fun readDocument(rideDir: File): RideDocument? =
        rideDir.resolve(RIDE).takeIf { it.exists() }?.let { file ->
            guarded("reading ${file.path}") { RideJson.decodeRide(file.readText()) }
        }

    private fun readSegment(rideId: String, segmentId: String): SegmentDocument? =
        root.resolve(rideId).resolve(segmentId).resolve(SEGMENT).takeIf { it.exists() }?.let { file ->
            guarded("reading ${file.path}") { RideJson.decodeSegment(file.readText()) }
        }

    private fun writeDocument(document: RideDocument) {
        writeAtomically(root.resolve(document.id).resolve(RIDE), RideJson.encodeRide(document))
    }

    private fun appendEvents(dir: File, events: List<RideEvent>) {
        if (events.isEmpty()) return
        dir.resolve(EVENTS).appendText(events.joinToString("") { RideEventCodec.encodeLine(it) + "\n" })
    }

    private fun segmentDir(segment: OpenSegment): File =
        root.resolve(checkNotNull(segment.rideId)).resolve(segment.open.segmentId)

    private fun writeAtomically(file: File, text: String) {
        file.parentFile.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        // Synced before the rename, so a power cut leaves the old file or the new one, never an empty one.
        FileOutputStream(temp).use { out ->
            out.write(text.toByteArray())
            out.fd.sync()
        }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** One failing item never stops the queue: it is logged and the next one runs. */
    private fun <T> guarded(what: String, block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(e, "Ride store failed on %s", what)
        null
    }

    internal companion object {
        private const val DECIDE_WITHOUT_FIX_MILLIS = 120_000L
        private const val RIDE = "ride.json"
        private const val TRACK = "track.bin"
        private const val EVENTS = "events.ndjson"
        private const val SEGMENT = "segment.json"
        private const val IMPORT_PREFIX = ".import-"
        /** Rides wait one level down, so no ride id can be taken for [COMMITTED]. */
        const val STAGED = "rides"
        const val COMMITTED = "committed"
    }
}
