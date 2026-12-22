package com.opensab.domain.ride.store

import com.opensab.domain.geo.LatLon
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.MergeRule
import com.opensab.domain.ride.PreviousSegment
import com.opensab.domain.ride.RideCommandSink
import com.opensab.domain.ride.RideEvent
import com.opensab.domain.ride.RideSummarizer
import com.opensab.domain.ride.RideSummary
import com.opensab.domain.ride.metrics.Distance
import com.opensab.logging.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.SerializationException

/** How long a ride is kept. Favourites never expire. */
enum class RideRetention(val days: Long?) { FOREVER(null), ONE_YEAR(365), TWO_YEARS(730) }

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

    data class Rename(val rideId: String, val title: String?) : RideCommand {
        override fun toString(): String = "Rename(rideId=$rideId)"
    }

    data class SetNotes(val rideId: String, val notes: String) : RideCommand {
        override fun toString(): String = "SetNotes(rideId=$rideId, chars=${notes.length})"
    }

    data class SetFavorite(val rideId: String, val favorite: Boolean) : RideCommand

    /** Deleting is deleting: no bin. The screen confirms before it asks. */
    data class Delete(val rideId: String) : RideCommand

    data object DeleteAll : RideCommand

    /** [taken] has been counted elsewhere for good: [RideLibrary.pendingMileage] can let go of it. */
    data class MileageTaken(val taken: List<SegmentMileage>) : RideCommand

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
 * <root>/mileage.ndjson   distance of closed segments not counted yet
 * <root>/<rideId>/ride.json
 * <root>/<rideId>/<segmentId>/track.bin | events.ndjson | segment.json
 * ```
 *
 * Nothing that removes or rearranges rides starts before the distance of their segments is in
 * `mileage.ndjson` ([secureMileage]). If it cannot be written the rides stay and [refused] says so.
 */
class FileRideStore(
    private val root: File,
    private val scope: CoroutineScope,
    private val newId: () -> String,
) : RideLibrary {

    private sealed interface Work {
        data class Command(val command: RideCommand) : Work
        data class Flush(val done: CompletableDeferred<Unit>) : Work
        data class Load(val rideId: String, val reply: CompletableDeferred<LoadedRide?>) : Work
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

    private val _pendingMileage = MutableStateFlow<List<SegmentMileage>>(emptyList())

    override val pendingMileage: StateFlow<List<SegmentMileage>> = _pendingMileage.asStateFlow()

    /** False until `mileage.ndjson` has been read: until then it may hold more than [pendingMileage]. */
    private var mileageRead = false

    private val _refused = MutableStateFlow<Set<RideRefusal>>(emptySet())

    override val refused: StateFlow<Set<RideRefusal>> = _refused.asStateFlow()

    override fun refusalsShown(told: Set<RideRefusal>) = _refused.update { it - told }

    private val _saved = MutableSharedFlow<RideDocument>(extraBufferCapacity = 16)

    /** A ride as it stands each time one of its segments closes with fixes: what the saved-ride notice reads. */
    override val saved: SharedFlow<RideDocument> = _saved.asSharedFlow()

    init {
        scope.launch {
            guarded("mileage") { readPendingMileage() }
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
            is Work.DecideByTime -> guarded("decide") {
                openSegments[item.segmentId]?.takeIf { it.rideId == null }?.let { decide(it, firstFix = null) }
            }
        }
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
            is RideCommand.MileageTaken -> forgetMileage(command.taken)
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

    private fun rideDirs(): List<File> = root.listFiles().orEmpty().filter { it.isDirectory && it.name != MILEAGE }

    private fun previousSegment(): PreviousSegment? = rideDirs()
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
        writeDocument(
            ride.copy(
                segmentIds = ride.segmentIds + segment.open.segmentId,
                mileage = ride.mileageBySegment() + SegmentMileage(segment.open.segmentId, segment.open.vehicleAddress),
            )
        )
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
        rideDirs().forEach { rideDir ->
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
                Log.w("Ride segment %s has an unreadable track (%s), dropped", segmentId, e.javaClass.simpleName)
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
            writeDocument((readDocument(ride.id) ?: ride).copy(segmentIds = remaining, summary = null))
            recompute(ride.id)
        }
    }

    private fun edit(rideId: String, change: (RideDocument) -> RideDocument) {
        val ride = readDocument(rideId) ?: return
        writeDocument(change(ride))
        refreshList()
    }

    /** Runs an edit that removes or rearranges rides. False, and the rider is told, if it did not go through. */
    private fun refusable(refusal: RideRefusal, edit: () -> Unit): Boolean {
        val done = guarded("$refusal, refused") { edit() } != null
        if (!done) _refused.update { it + refusal }
        return done
    }

    /** What the rider saw goes at once, unless [remove] refuses. */
    private fun delete(rideId: String) {
        if (refusable(RideRefusal.DELETE) { remove(rideId) }) Log.i("Ride %s deleted", rideId)
        refreshList()
    }

    /**
     * The only way a ride leaves the disk. A segment still recording in it moves to a ride of its own
     * first and keeps recording there: deleting never silently does nothing.
     */
    private fun remove(rideId: String) {
        secureMileage(rideId)
        detachRecording(rideId)
        if (!root.resolve(rideId).deleteRecursively()) throw IOException("Ride $rideId could not be deleted whole")
    }

    /**
     * Puts on disk the distance of every segment of [rideId] not measured yet, or throws. Straight
     * from the tracks: `segment.json` may be missing too if the disk was full when it closed. A
     * segment still recording is left out, because it outlives any edit.
     */
    private fun secureMileage(rideId: String) {
        val file = root.resolve(rideId).resolve(RIDE).takeIf { it.exists() } ?: return
        val text = file.readText()
        val ride = try {
            RideJson.decodeRide(text)
        } catch (_: IllegalArgumentException) {
            return // A broken file names no motorcycle to count for.
        }
        keepMileage(
            ride.mileageBySegment().filter { it.endMillis == null && it.segmentId !in openSegments }.mapNotNull { known ->
                val fixes = readTrack(rideId, known.segmentId)?.fixes.orEmpty()
                val last = fixes.lastOrNull() ?: return@mapNotNull null
                known.copy(meters = Distance.meters(fixes), endMillis = readSegment(rideId, known.segmentId)?.endMillis ?: last.timeMillis)
            }
        )
    }

    private fun deleteAll() {
        rideDirs().forEach { delete(it.name) }
        Log.i("Every ride that could go is deleted")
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
            mileage = recording.map { SegmentMileage(it.open.segmentId, it.open.vehicleAddress) },
        )
        moveToNewRide(newRide, from = rideId)
    }

    /** All of it or, if nothing could be moved, not even an empty ride in the log. */
    private fun moveToNewRide(ride: RideDocument, from: String) {
        try {
            writeDocument(ride)
            ride.segmentIds.forEach { moveSegment(it, from, to = ride.id) }
        } catch (failure: IOException) {
            val dir = root.resolve(ride.id)
            if (ride.segmentIds.none { dir.resolve(it).resolve(TRACK).exists() }) dir.deleteRecursively()
            throw failure
        }
    }

    /**
     * Moves a segment's directory, always after [to] lists it: cut half way, the segment is listed
     * twice and [recover] drops the entry with no directory. The other way round nobody would list it.
     *
     * And if it is still recording, it changes where its next fixes go.
     */
    private fun moveSegment(segmentId: String, from: String, to: String) {
        Files.move(root.resolve(from).resolve(segmentId).toPath(), root.resolve(to).resolve(segmentId).toPath())
        openSegments[segmentId]?.takeIf { it.rideId == from }?.rideId = to
    }

    private fun segmentStart(rideId: String, segmentId: String): Long =
        openSegments[segmentId]?.open?.startMillis ?: readSegment(rideId, segmentId)?.startMillis ?: Long.MAX_VALUE

    private fun applyRetention(retention: RideRetention, nowMillis: Long) {
        val days = retention.days ?: return
        val cutoff = nowMillis - days * 86_400_000L
        _rides.value
            .filter { !it.favorite && (it.summary?.endMillis ?: Long.MAX_VALUE) < cutoff }
            .filter { ride -> openSegments.values.none { it.rideId == ride.id } }
            .forEach { ride ->
                refusable(RideRefusal.DELETE) {
                    // The summary only proposes: what is deleted is the tracks, so they have the last word.
                    if ((lastRiddenMillis(ride.id) ?: Long.MAX_VALUE) < cutoff) remove(ride.id) else recompute(ride.id)
                }
            }
        refreshList()
    }

    /** From every track in the ride's folder, listed or not; null if none says. */
    private fun lastRiddenMillis(rideId: String): Long? =
        root.resolve(rideId).listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { dir ->
            readTrack(rideId, dir.name)?.fixes?.lastOrNull()?.timeMillis ?: readSegment(rideId, dir.name)?.endMillis
        }.maxOrNull()

    /** A summary written by an older summarizer is rebuilt from the track, which never changes. */
    private fun upgradeSummaries() {
        rideDirs()
            .mapNotNull { readDocument(it.name) }
            .filter { ride ->
                // A ride whose summary never got written (death between closing a segment and
                // summarising) is as stale as one from an older summarizer.
                val summary = ride.summary
                if (summary == null) ride.segmentIds.any { readSegment(ride.id, it) != null }
                else summary.summaryVersion < RideSummarizer.VERSION || !ride.unsupported && (ride.hasUnmeasuredSegment() || !ride.summaryFits(summary))
            }
            .forEach { recompute(it.id) }
    }

    /**
     * False if [summary] starts or ends away from the ride's segments, as a join or a split cut half
     * way left it. With some room, as segments are timed by the phone's clock and fixes by the satellites.
     */
    private fun RideDocument.summaryFits(summary: RideSummary): Boolean {
        val segments = segmentIds.mapNotNull { readSegment(id, it) }
        val first = segments.minByOrNull { it.startMillis } ?: return true
        val last = segments.maxBy { it.endMillis }
        fun SegmentDocument.holds(millis: Long) = millis in startMillis - CLOCK_ROOM_MILLIS..endMillis + CLOCK_ROOM_MILLIS
        return first.holds(summary.startMillis) && last.holds(summary.endMillis)
    }

    /** Rides from before distances were kept by segment, and imported ones. */
    private fun RideDocument.hasUnmeasuredSegment(): Boolean =
        mileageBySegment().any { it.endMillis == null && readSegment(id, it.segmentId) != null }

    private fun joinWithPrevious(rideId: String) {
        val start = readDocument(rideId)?.summary?.startMillis ?: return
        val previousId = _rides.value
            .filter { it.id != rideId && (it.summary?.startMillis ?: Long.MAX_VALUE) < start }
            .maxByOrNull { it.summary!!.startMillis }?.id ?: return
        val done = refusable(RideRefusal.REARRANGE) {
            secureMileage(previousId)
            secureMileage(rideId)
            // No summary until it is made again below: if this is cut, the next start finds it missing.
            // Read from disk, not the list: a segment attached since the list was last refreshed counts.
            val previous = held(previousId)
            val ride = held(rideId)
            val joined = (previous.segmentIds.map { it to previousId } + ride.segmentIds.map { it to rideId })
                .sortedBy { (segmentId, owner) -> segmentStart(owner, segmentId) }
                .map { it.first }
            writeDocument(previous.copy(summary = null, segmentIds = joined, mileage = previous.mileageBySegment() + ride.mileageBySegment()))
            ride.segmentIds.forEach { moveSegment(it, from = rideId, to = previousId) }
            root.resolve(rideId).deleteRecursively()
        }
        recompute(previousId)
        // What a join that stopped half way left behind is still a ride.
        if (!done) recompute(rideId)
    }

    /** The ride with the segments that are really in it: a move cut half way leaves one listed in both. */
    private fun held(rideId: String): RideDocument {
        val ride = readDocument(rideId) ?: throw IOException("Ride $rideId cannot be read")
        return ride.copy(segmentIds = ride.segmentIds.filter { root.resolve(rideId).resolve(it).exists() })
    }

    private fun split(rideId: String, segmentId: String) {
        val listed = readDocument(rideId) ?: return
        if (segmentId !in listed.segmentIds || listed.segmentIds.size < 2) return
        val newId = newId()
        val done = refusable(RideRefusal.REARRANGE) {
            secureMileage(rideId)
            val ride = held(rideId)
            moveToNewRide(
                RideDocument(
                    id = newId,
                    vehicleAddress = ride.vehicleAddress,
                    vehicleName = ride.vehicleName,
                    segmentIds = listOf(segmentId),
                    mileage = ride.mileageBySegment().filter { it.segmentId == segmentId },
                ),
                from = rideId,
            )
            writeDocument(ride.copy(segmentIds = ride.segmentIds - segmentId, summary = null))
        }
        if (!done) return refreshList()
        recompute(newId)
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

    private fun recompute(rideId: String): RideSummary? {
        val loaded = readRide(rideId) ?: return null
        val mileage = measure(loaded)
        val known = loaded.document.mileageBySegment()
        // First of all: a ride only says it is measured once no edit or death of the process can lose
        // the distance. If it cannot be written the ride is still shown, and measured again later.
        val kept = guarded("mileage of $rideId") { keepMileage(mileage - known.toSet()) } != null
        val closed = loaded.segments.filter { it.document != null }
        val summary = RideSummarizer.summarize(closed.map { it.fixes }, closed.flatMap { it.events })
        val unsupported = loaded.segments.any { !it.readable }
        writeDocument(loaded.document.copy(summary = summary, unsupported = unsupported, mileage = if (kept) mileage else known))
        refreshList()
        return summary
    }

    /** An open or unreadable segment keeps what was known of it. */
    private fun measure(ride: LoadedRide): List<SegmentMileage> =
        ride.document.mileageBySegment().zip(ride.segments) { known, segment ->
            val end = segment.document?.endMillis
            if (end == null || !segment.readable) known else known.copy(meters = Distance.meters(segment.fixes), endMillis = end)
        }

    /** Throws if they are not all safely on disk. */
    private fun keepMileage(measured: List<SegmentMileage>) {
        val new = measured.filter { it.vehicleAddress != null && it.endMillis != null && it.meters > 0 } - _pendingMileage.value.toSet()
        if (new.isEmpty()) return
        root.mkdirs()
        FileOutputStream(root.resolve(MILEAGE), true).use { out ->
            // The break goes first, so a line cut by the death of the process never spoils the next one.
            out.write(new.joinToString("") { "\n" + RideJson.encodeMileage(it) }.toByteArray())
            out.fd.sync()
        }
        _pendingMileage.value += new
    }

    private fun forgetMileage(taken: List<SegmentMileage>) {
        // Rewriting a file nobody has managed to read would throw away what it holds.
        readPendingMileage()
        val left = _pendingMileage.value - taken.toSet()
        if (left.size == _pendingMileage.value.size) return
        // Nothing of a deleted ride stays behind once its distance is counted.
        if (left.isEmpty()) root.resolve(MILEAGE).delete()
        else writeAtomically(root.resolve(MILEAGE), left.joinToString("") { "\n" + RideJson.encodeMileage(it) })
        _pendingMileage.value = left
    }

    private fun readPendingMileage() {
        if (mileageRead) return
        val lines = root.resolve(MILEAGE).takeIf { it.exists() }?.readLines().orEmpty().filter { it.isNotBlank() }
        val stored = lines.mapNotNull { line ->
            try {
                RideJson.decodeMileage(line)
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        _pendingMileage.value = (stored + _pendingMileage.value).distinct()
        mileageRead = true
    }

    /** Null when there is none this version can read; throws when the disk does not answer. */
    private fun readTrack(rideId: String, segmentId: String): Track? = try {
        root.resolve(rideId).resolve(segmentId).resolve(TRACK).takeIf { it.exists() }?.let { TrackCodec.decode(it.readBytes()) }
    } catch (_: UnsupportedTrackVersionException) {
        null
    } catch (_: InvalidTrackException) {
        null
    }

    private fun readRide(rideId: String): LoadedRide? {
        val document = readDocument(rideId) ?: return null
        val segments = document.segmentIds.map { segmentId ->
            val dir = root.resolve(rideId).resolve(segmentId)
            val track = readTrack(rideId, segmentId)
            val readable = track != null || !dir.resolve(TRACK).exists()
            val events = dir.resolve(EVENTS).takeIf { it.exists() }?.let { RideEventCodec.decodeLines(it.readText()).events }
            val segment = readSegment(rideId, segmentId)
            LoadedSegment(segment, track?.fixes.orEmpty(), events.orEmpty(), readable)
        }
        return LoadedRide(document, segments)
    }

    private fun refreshList() {
        _rides.value = rideDirs()
            .mapNotNull { readDocument(it.name) }
            .sortedByDescending { it.summary?.startMillis ?: Long.MIN_VALUE }
    }

    /** Null for a missing or unreadable file: one bad ride never stops the list, the merge or a new ride. */
    private fun readDocument(rideId: String): RideDocument? =
        root.resolve(rideId).resolve(RIDE).takeIf { it.exists() }?.let { file ->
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
    } catch (e: SerializationException) {
        // It quotes the file, which holds the rider's notes and where the ride ended.
        Log.e("Ride store failed on %s: %s", what, e.javaClass.simpleName)
        null
    } catch (e: Exception) {
        Log.e(e, "Ride store failed on %s", what)
        null
    }

    private companion object {
        const val DECIDE_WITHOUT_FIX_MILLIS = 120_000L
        const val CLOCK_ROOM_MILLIS = 300_000L
        const val RIDE = "ride.json"
        const val MILEAGE = "mileage.ndjson"
        const val TRACK = "track.bin"
        const val EVENTS = "events.ndjson"
        const val SEGMENT = "segment.json"
    }
}
