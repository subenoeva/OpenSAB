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
import com.opensab.domain.ride.metrics.RecordedTrack
import com.opensab.domain.ride.metrics.TrackPiece
import com.opensab.domain.ride.metrics.TrackPieces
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlinx.serialization.SerializationException

/** How long a ride is kept. Favourites never expire. */
enum class RideRetention(val days: Long?) {
    FOREVER(null), ONE_YEAR(365), TWO_YEARS(730);

    /** Rides that ended before it are not kept; null when every one is. */
    fun cutoff(nowMillis: Long): Long? = days?.let { nowMillis - it * 86_400_000L }

    fun expires(ride: RideDocument, nowMillis: Long): Boolean =
        !ride.favorite && (ride.summary?.endMillis ?: Long.MAX_VALUE) < (cutoff(nowMillis) ?: Long.MIN_VALUE)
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
        /** The rider started it: nothing before it is continued, by this segment or a later one. */
        val startsNewRide: Boolean = false,
        /** If this segment starts a ride, the ride stays out of the log until it is found long enough. */
        val onTrial: Boolean = false,
    ) : RideCommand

    data class Append(val segmentId: String, val fixes: List<Fix>, val events: List<RideEvent>) : RideCommand

    data class Close(
        val segmentId: String,
        val kind: CloseKind,
        val reason: String?,
        val endMillis: Long,
        /** The session ended by itself and the rider asked for nothing: only then can a short ride go. */
        val canBeShort: Boolean = false,
    ) : RideCommand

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

    /** The filter has changed: looks again at what is on trial. */
    data object ReviewTrials : RideCommand
}

data class LoadedSegment(
    val document: SegmentDocument?,
    val fixes: List<Fix>,
    val events: List<RideEvent>,
    /** False when the track is in a format this version cannot read; its files are kept untouched. */
    val readable: Boolean = true,
) {
    val track: RecordedTrack get() = RecordedTrack(fixes, events)
}

data class LoadedRide(val document: RideDocument, val segments: List<LoadedSegment>) {
    /** What was recorded without interruption, of every segment this version can read: also of one still open. */
    val pieces: List<TrackPiece> by lazy { TrackPieces.of(segments.filter { it.readable }.map { it.track }) }
}

/**
 * **Sole owner of the ride directory**: the only class that creates, appends to, closes, recovers,
 * edits or deletes anything under [root]. Everything goes through one queue drained on [scope], which
 * the caller gives a dispatcher with a parallelism of one and an application lifetime: a segment is
 * closed here, after the session that recorded it is gone.
 *
 * ```
 * <root>/mileage.ndjson   distance of closed segments not counted yet
 * <root>/merge-barrier.json   what ended by then is never continued
 * <root>/<rideId>/ride.json
 * <root>/<rideId>/<segmentId>/track.bin | events.ndjson | segment.json
 * <root>/.trials/<rideId>/...   a ride on trial: like any other, but not in the log yet
 * <root>/.trials/<rideId>/trial.json   it has been measured whole, and is short
 * <root>/.trials/<rideId>.gone/   discarded: only its deletion is left
 * <root>/.import-<id>/rides/<rideId>/...   rides staged by an import, not in the log yet
 * <root>/.import-<id>/committed            the import took effect: what is still staged moves to the log as soon as its place is free
 * ```
 *
 * A ride on trial is hidden by where it is, not by anything it says: 1.4.0, which knows nothing of
 * trials, never shows it either. Keeping it is moving its folder to the log ([keep]).
 *
 * Nothing that removes or rearranges rides starts before the distance of their segments is in
 * `mileage.ndjson` ([secureMileage]). If it cannot be written the rides stay and [refused] says so.
 */
class FileRideStore(
    private val root: File,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    /** Asked every time a ride is about to be judged or discarded, and never remembered: what is saved then is what counts. */
    private val shortRides: suspend () -> ShortRidePolicy = { ShortRidePolicy.KeepAll },
    /** Adds a batch at the end of a track. A failure may leave any part of it written. */
    private val appendTrack: (File, ByteArray) -> Unit = { file, bytes -> FileOutputStream(file, true).use { it.write(bytes) } },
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
        data class EndTrial(val rideId: String, val untilMillis: Long) : Work
    }

    private class OpenSegment(val open: RideCommand.Open) {
        var rideId: String? = null
        val pendingEvents = mutableListOf<RideEvent>()
        var fixCount = 0
        var lastFix: Fix? = null

        /** Something of it could not be written. What is in its track is no longer what was sent, and its ride is never discarded. */
        var incomplete = false
    }

    /** Rides recorded with the filter on that nobody has found worth keeping yet. */
    private val trials = root.resolve(TRIALS)

    private val work = Channel<Work>(Channel.UNLIMITED)
    private val openSegments = mutableMapOf<String, OpenSegment>()
    private val closedSegments = mutableSetOf<String>()

    /** Rides on trial to be kept or discarded as soon as no segment is in the way: see [reviewOverdue]. */
    private val overdue = mutableSetOf<String>()

    /** Rides to be kept whatever they measure, in case the disk does not let go of their `trial.json`. */
    private val untouchable = mutableSetOf<String>()

    private val _rides = MutableStateFlow<List<RideDocument>>(emptyList())

    /** Every ride on disk, newest first. */
    override val rides: StateFlow<List<RideDocument>> = _rides.asStateFlow()

    private val _pendingMileage = MutableStateFlow<List<SegmentMileage>>(emptyList())

    override val pendingMileage: StateFlow<List<SegmentMileage>> = _pendingMileage.asStateFlow()

    /** False until `mileage.ndjson` has been read: until then it may hold more than [pendingMileage]. */
    private var mileageRead = false

    private var barrier: MergeBarrier? = null

    private val _refused = MutableStateFlow<Set<RideRefusal>>(emptySet())

    override val refused: StateFlow<Set<RideRefusal>> = _refused.asStateFlow()

    override fun refusalsShown(told: Set<RideRefusal>) = _refused.update { it - told }

    private val _saved = MutableSharedFlow<RideDocument>(extraBufferCapacity = 16)

    /** A ride as it stands each time one of its segments closes with fixes: what the saved-ride notice reads. */
    override val saved: SharedFlow<RideDocument> = _saved.asSharedFlow()

    private val _waiting = MutableStateFlow(0)

    override val waiting: StateFlow<Int> = _waiting.asStateFlow()

    init {
        scope.launch {
            guarded("mileage") { readPendingMileage() }
            guarded("merge barrier") { readBarrier() }
            guarded("import recovery") { recoverImports() }
            guarded("discarded rides") { finishDiscards() }
            guarded("stale trials") { forgetStaleTrials() }
            guarded("recovery") { recover() }
            guarded("upgrade") { upgradeSummaries() }
            guarded("trials") { settleTrials() }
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

    private suspend fun handle(item: Work) {
        when (item) {
            is Work.Command -> guarded(item.command::class.simpleName.orEmpty()) { execute(item.command) }
            is Work.Flush -> item.done.complete(Unit)
            is Work.Load -> item.reply.complete(guarded("load") { if (isOnTrial(item.rideId)) null else readRide(item.rideId) })
            is Work.KnownIds -> item.reply.complete(guarded("known ids") { knownIds() }.orEmpty())
            is Work.Commit -> commitNow(item)
            is Work.Discard -> guarded("discard") { drop(root.resolve(item.staged.folder)) }
            is Work.IsCommitted -> item.reply.complete(root.resolve(item.folder).resolve(COMMITTED).isFile)
            is Work.ForgetReceipts -> guarded("receipts") { committedImports().forEach(::drop) }
            is Work.DecideByTime -> guarded("decide") {
                openSegments[item.segmentId]?.takeIf { it.rideId == null }?.let { protecting(it) { decide(it, firstFix = null) } }
            }
            is Work.EndTrial -> if (readTrial(item.rideId)?.untilMillis == item.untilMillis) {
                // Whatever is being recorded: this is the only notice there will be.
                overdue += item.rideId
                reviewOverdue()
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
    private fun knownIds(): Set<String> = (rideDirs() + committedImports().flatMap(::stagedRides))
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
            summary = RideSummarizer.summarizePieces(TrackPieces.of(segments.map { RecordedTrack(it.fixes, it.events) }), segments.flatMap { it.events }),
            unsupported = false,
            // Of no motorcycle, so it counts for none, now or after any edit: maintenance goes by what was ridden with this phone.
            mileage = segments.map { SegmentMileage(it.document.id, null, Distance.meters(it.fixes), it.document.endMillis) },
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
            Log.e("Ride import could not be committed: %s", e.javaClass.simpleName)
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
                if (dir.resolve(COMMITTED).isFile) {
                    placeAll(dir)
                } else {
                    dir.deleteRecursively()
                }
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

    private suspend fun execute(command: RideCommand) {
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
            is RideCommand.ReviewTrials -> reviewTrials()
        }
    }

    private fun open(command: RideCommand.Open) {
        if (command.segmentId in openSegments || command.segmentId in closedSegments) {
            Log.w("Ride segment %s opened twice, ignoring", command.segmentId)
            return
        }
        if (command.startsNewRide) raiseBarrier(command.startMillis)
        openSegments[command.segmentId] = OpenSegment(command)
        scope.launch {
            delay(DECIDE_WITHOUT_FIX_MILLIS)
            work.trySend(Work.DecideByTime(command.segmentId))
        }
    }

    /** New ride or the previous one: with the first fix, or by time alone after [DECIDE_WITHOUT_FIX_MILLIS]. */
    private suspend fun decide(segment: OpenSegment, firstFix: LatLon?) {
        val previous = previousSegment()
        val joins = MergeRule.joins(
            previous,
            segment.open.vehicleAddress,
            segment.open.startMillis,
            segment.open.mergeWindowMillis,
            firstFix,
            barrier?.endedMillis,
        )
        // A ride on trial goes by the time it was given, however wide the window is now.
        val inTime = previous?.let { readTrial(it.rideId) }?.let { segment.open.startMillis <= it.untilMillis } ?: true
        if (joins && inTime && previous != null) {
            Log.i("Ride segment %s continues the previous ride", segment.open.segmentId)
            attach(segment, newRide = false, rideId = previous.rideId)
        } else {
            attach(segment, newRide = true, rideId = newId())
        }
        reviewOverdue()
    }

    /** The rides in the log; not those on trial nor those an import holds. */
    private fun rideDirs(): List<File> = root.listFiles().orEmpty().filter {
        it.isDirectory && it.name != MILEAGE && it.name != BARRIER && it.name != TRIALS && !it.name.startsWith(IMPORT_PREFIX)
    }

    private fun trialDirs(): List<File> = trials.listFiles().orEmpty().filter { it.isDirectory && !it.name.endsWith(GONE) }

    /** Where a ride is, in the log or on trial. One that is nowhere yet goes to the log. */
    private fun rideDir(rideId: String): File = trials.resolve(rideId).takeIf { it.isDirectory } ?: root.resolve(rideId)

    private fun isOnTrial(rideId: String): Boolean = trials.resolve(rideId).isDirectory

    /** Moves a ride on trial to the log, for good. Throws if it cannot; it is then still whole, and hidden. */
    private fun keep(rideId: String) {
        val ride = trials.resolve(rideId)
        Files.deleteIfExists(ride.resolve(TRIAL).toPath())
        val target = root.resolve(rideId)
        // `delete` refuses a folder that holds anything.
        if (target.exists() && !(target.isDirectory && target.delete())) throw IOException("The place of ride $rideId is taken")
        Files.move(ride.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        refreshList()
    }

    /** Null when it has not been measured, or what was written of it cannot be read. */
    private fun readTrial(rideId: String): RideTrial? =
        trials.resolve(rideId).resolve(TRIAL).takeIf { it.exists() }?.let { file ->
            guarded("reading ${file.path}") { RideJson.decodeTrial(file.readText()) }
        }

    /** The settings that cannot be read decide nothing. */
    private suspend fun policy(): ShortRidePolicy = guarded("asking for the shortest ride") { shortRides() } ?: ShortRidePolicy.Unsettled

    /**
     * Whether the ride that [command] has just closed is short, and so is not kept for now. Without a
     * join window it is discarded here. In any doubt it is kept, and what was once to be kept is never
     * judged again: without a `trial.json` for all that came before, moving it to the log has failed.
     *
     * Nothing suspends from reading the settings to acting on them.
     */
    private suspend fun staysOnTrial(rideId: String, command: RideCommand.Close): Boolean {
        if (!command.canBeShort || rideId in untouchable) return false
        val segments = readDocument(rideId)?.segmentIds ?: return false
        val before = segments - command.segmentId
        if (before.isNotEmpty() && readTrial(rideId)?.judged != before) return false
        val policy = policy() as? ShortRidePolicy.AtLeast ?: return false
        val meters = wholeDistance(rideId) ?: return false
        if (meters >= policy.minimumMeters) return false
        val trial = RideTrial(segments, command.endMillis + policy.joinWindowMillis)
        guarded("writing the trial of $rideId") {
            writeAtomically(trials.resolve(rideId).resolve(TRIAL), RideJson.encodeTrial(trial))
        } ?: return false
        overdue -= rideId
        if (policy.joinWindowMillis > 0) awaitNextSession(rideId, trial)
        else guarded("discarding $rideId") { discard(rideId) } ?: overdue.add(rideId)
        return true
    }

    /** An hour at most, in case the clock has gone back: [review] then waits again for what is left. */
    private fun awaitNextSession(rideId: String, trial: RideTrial) {
        scope.launch {
            delay((trial.untilMillis + OPEN_ROOM_MILLIS + 1 - now()).coerceIn(0, MAX_WAIT_MILLIS))
            work.trySend(Work.EndTrial(rideId, trial.untilMillis))
        }
    }

    /**
     * The instant itself still joins. The room is for the usual gap between a session taking its time
     * and its `Open` getting here.
     */
    private fun isOver(trial: RideTrial): Boolean = now() > trial.untilMillis + OPEN_ROOM_MILLIS

    /** Whenever something that held a ride back may be gone. */
    private suspend fun reviewOverdue() {
        for (rideId in overdue.toList()) guarded("reviewing $rideId") { review(rideId) }
    }

    /** It stays in [overdue] while nothing can be decided, and also if keeping or discarding it fails. */
    private suspend fun review(rideId: String) {
        if (isOnTrial(rideId)) {
            // One that has not decided yet may continue it.
            if (openSegments.values.any { it.rideId == null || it.rideId == rideId }) return
            val trial = readTrial(rideId)?.takeIf { it.judged == readDocument(rideId)?.segmentIds }
            val meters = trial?.let { wholeDistance(rideId) }
            if (trial == null || meters == null || rideId in untouchable) {
                keep(rideId)
            } else if (!isOver(trial)) {
                awaitNextSession(rideId, trial)
            } else {
                when (val policy = policy()) {
                    is ShortRidePolicy.Unsettled -> return
                    is ShortRidePolicy.KeepAll -> keep(rideId)
                    is ShortRidePolicy.AtLeast -> if (meters < policy.minimumMeters) discard(rideId) else keep(rideId)
                }
            }
        }
        overdue -= rideId
    }

    /** With the filter off, what nobody is recording shows at once instead of when its time is over. */
    private suspend fun reviewTrials() {
        if (policy() is ShortRidePolicy.KeepAll) {
            trialDirs().filter { dir -> openSegments.values.none { it.rideId == dir.name } }
                .forEach { guarded("keeping ${it.name}") { keep(it.name) } }
        }
        reviewOverdue()
    }

    /** The distance of a ride of which nothing is missing or broken; null for any other. */
    private fun wholeDistance(rideId: String): Double? = guarded("measuring $rideId whole") {
        val dir = trials.resolve(rideId)
        val ride = readDocument(dir)
        val folders = dir.listFiles()?.filter { it.isDirectory }?.map { it.name }
        val whole = ride != null && folders != null && !ride.unsupported && ride.segmentIds.isNotEmpty() &&
            ride.segmentIds.sorted() == folders.sorted() && ride.segmentIds.all { isWhole(rideId, it) }
        if (whole) ride.summary?.distanceMeters else null
    }

    private fun isWhole(rideId: String, segmentId: String): Boolean {
        val segment = readSegment(rideId, segmentId) ?: return false
        if (segment.id != segmentId || segment.closeKind != CloseKind.SESSION_CLOSED || segment.fixCount <= 0) return false
        val dir = rideDir(rideId).resolve(segmentId)
        if (dir.resolve(TRACK).length() != TrackCodec.HEADER_SIZE + TrackCodec.RECORD_SIZE.toLong() * segment.fixCount) return false
        if (readTrack(rideId, segmentId)?.fixes?.size != segment.fixCount) return false
        val events = dir.resolve(EVENTS)
        return !events.exists() || RideEventCodec.decodeLines(events.readText()).corruptLines == 0
    }

    /**
     * Nobody asked for it, so nobody is told if it fails: the ride is still whole, and hidden. Once
     * renamed it is no ride, and the next start finishes deleting it if this is cut.
     */
    private fun discard(rideId: String) {
        val meters = readDocument(rideId)?.summary?.distanceMeters ?: 0.0
        secureMileage(rideId)
        val gone = trials.resolve(rideId + GONE)
        Files.move(trials.resolve(rideId).toPath(), gone.toPath(), StandardCopyOption.ATOMIC_MOVE)
        gone.deleteRecursively()
        refreshList()
        Log.i("Ride %s is not kept: %.1f km", rideId, meters / 1_000.0)
    }

    /** What was renamed is no ride any more: see [discard]. */
    private fun finishDiscards() =
        trials.listFiles().orEmpty().filter { it.name.endsWith(GONE) }.forEach { it.deleteRecursively() }

    /**
     * Before [recover]: it drops a segment without fixes, and with it the only sign that somebody went
     * on with the ride and that what was found of it no longer counts.
     */
    private fun forgetStaleTrials() {
        for (dir in trialDirs()) guarded("checking the trial of ${dir.name}") {
            if (readTrial(dir.name)?.judged != readDocument(dir)?.segmentIds) Files.deleteIfExists(dir.resolve(TRIAL).toPath())
        }
    }

    /** What the last process left on trial: kept, discarded or given the time it had left, by the settings of now. */
    private suspend fun settleTrials() {
        val left = trialDirs().map { it.name }.ifEmpty { return }
        overdue += left
        reviewTrials()
    }

    private fun previousSegment(): PreviousSegment? = (rideDirs() + trialDirs())
        .mapNotNull(::readDocument)
        .flatMap { ride ->
            ride.segmentIds.mapNotNull { segmentId ->
                val segment = readSegment(ride.id, segmentId) ?: return@mapNotNull null
                val end = segment.endLatitude?.let { lat -> segment.endLongitude?.let { lon -> LatLon(lat, lon) } }
                PreviousSegment(ride.id, ride.vehicleAddress, segment.endMillis, end, endedByRider = segment.closeKind == CloseKind.RIDER_ENDED)
            }
        }
        .maxByOrNull { it.endMillis }

    /**
     * The rider's last order holds, though its time is earlier. It covers all that is on disk, as a
     * recovered segment carries the satellite's time. If it cannot be written it holds until the process dies.
     */
    private fun raiseBarrier(millis: Long) {
        val raised = MergeBarrier(maxOf(millis, previousSegment()?.endMillis ?: Long.MIN_VALUE))
        barrier = raised
        guarded("writing the merge barrier") {
            writeAtomically(root.resolve(BARRIER), RideJson.json.encodeToString(MergeBarrier.serializer(), raised))
        }
    }

    private fun readBarrier() {
        val file = root.resolve(BARRIER).takeIf { it.isFile } ?: return
        barrier = RideJson.json.decodeFromString(MergeBarrier.serializer(), file.readText())
    }

    private suspend fun append(command: RideCommand.Append) {
        val segment = openSegments[command.segmentId] ?: run {
            Log.w("Ride segment %s is not open, dropping %d fixes", command.segmentId, command.fixes.size)
            return
        }
        protecting(segment) { append(segment, command) }
    }

    /**
     * Marks [segment] as incomplete if [write] fails, and makes sure at once that no ride is discarded
     * for it: the process may die before the close.
     */
    private inline fun protecting(segment: OpenSegment, write: () -> Unit) {
        try {
            write()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            segment.incomplete = true
            protectFrom(segment)
            throw e
        }
    }

    /** The ride it joined or, if it has none yet, every ride it might have continued. */
    private fun protectFrom(segment: OpenSegment) {
        val rides = segment.rideId?.let(::listOf) ?: trialDirs().map { it.name }.filter { rideId ->
            readTrial(rideId)?.let { segment.open.startMillis <= it.untilMillis } ?: false
        }
        rides.filter(::isOnTrial).forEach { rideId ->
            overdue += rideId
            untouchable += rideId
            // Deleting needs no room, and without that file the ride can only be kept, also by the next process.
            guarded("protecting $rideId") { Files.deleteIfExists(trials.resolve(rideId).resolve(TRIAL).toPath()) }
        }
    }

    private suspend fun append(segment: OpenSegment, command: RideCommand.Append) {
        if (segment.rideId == null) {
            if (command.fixes.isEmpty()) {
                segment.pendingEvents += command.events
                return
            }
            decide(segment, command.fixes.first().position)
        }
        val dir = segmentDir(segment)
        if (command.fixes.isNotEmpty()) {
            if (segment.incomplete) cutHalfWritten(dir.resolve(TRACK))
            val batch = ByteArrayOutputStream(command.fixes.size * TrackCodec.RECORD_SIZE)
            command.fixes.forEach { batch.write(TrackCodec.encode(it)) }
            appendTrack(dir.resolve(TRACK), batch.toByteArray())
            segment.fixCount += command.fixes.size
            segment.lastFix = command.fixes.last()
        }
        appendEvents(dir, command.events)
    }

    /** A record cut short would put every later one out of place. Throws if the track cannot go on. */
    private fun cutHalfWritten(track: File) {
        val length = track.length()
        if (length < TrackCodec.HEADER_SIZE) throw IOException("The track has no header")
        val complete = TrackCodec.completeLength(length.toInt()).toLong()
        if (complete < length) RandomAccessFile(track, "rw").use { it.setLength(complete) }
    }

    /** After a failed write, what counts is what is on disk. */
    private fun recount(segment: OpenSegment) {
        val track = segmentDir(segment).resolve(TRACK)
        val fixes = if (track.length() < TrackCodec.HEADER_SIZE) {
            emptyList()
        } else {
            cutHalfWritten(track)
            TrackCodec.decode(track.readBytes()).fixes
        }
        segment.fixCount = fixes.size
        segment.lastFix = fixes.lastOrNull()
    }

    private fun attach(segment: OpenSegment, newRide: Boolean, rideId: String) {
        segment.rideId = rideId
        // From here on [rideDir] finds it there.
        if (newRide && segment.open.onTrial) trials.resolve(rideId).mkdirs()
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

    private suspend fun close(command: RideCommand.Close) {
        val segment = openSegments.remove(command.segmentId) ?: run {
            Log.w("Ride segment %s is not open, ignoring its close", command.segmentId)
            return
        }
        closedSegments += command.segmentId
        guarded("closing ${command.segmentId}") { close(segment, command) }
        // A ride that could not be kept has nothing to wait for: it is tried again at every chance.
        segment.rideId?.let { if (isOnTrial(it) && readTrial(it)?.judged != readDocument(it)?.segmentIds) overdue += it }
        reviewOverdue()
    }

    private suspend fun close(segment: OpenSegment, command: RideCommand.Close) {
        // Before anything else: also for a segment with nothing to keep, and in case the process dies before `segment.json`.
        if (command.kind == CloseKind.RIDER_ENDED) raiseBarrier(maxOf(command.endMillis, segment.lastFix?.timeMillis ?: Long.MIN_VALUE))
        val rideId = segment.rideId
        if (segment.incomplete && rideId != null) {
            // First of all: if it cannot be kept, nothing of it is touched.
            if (isOnTrial(rideId)) keep(rideId)
            recount(segment)
        }
        if (rideId == null || segment.fixCount == 0) {
            Log.i("Ride segment %s closed without a fix, nothing kept", command.segmentId)
            if (rideId != null) {
                // First of all: if it cannot be kept, the segment stays as the sign that it was to be.
                if (!command.canBeShort && isOnTrial(rideId)) keep(rideId)
                dropSegment(rideId, command.segmentId)
            }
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
        if (!isOnTrial(rideId) || !staysOnTrial(rideId, command)) {
            if (isOnTrial(rideId)) keep(rideId)
            readDocument(rideId)?.let { _saved.tryEmit(it) }
        }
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
        (rideDirs() + trialDirs()).forEach { rideDir ->
            // One ride that cannot be recovered never stops the recovery of the others.
            guarded("recovery of ${rideDir.name}") { recoverRide(rideDir) }
        }
    }

    private fun recoverRide(rideDir: File) {
        val ride = readDocument(rideDir) ?: return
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
        if (!rideDir(rideId).deleteRecursively()) throw IOException("Ride $rideId could not be deleted whole")
    }

    /**
     * Puts on disk the distance of every segment of [rideId] not measured yet, or throws. Straight
     * from the tracks: `segment.json` may be missing too if the disk was full when it closed. A
     * segment still recording is left out, because it outlives any edit.
     */
    private fun secureMileage(rideId: String) {
        val file = rideDir(rideId).resolve(RIDE).takeIf { it.exists() } ?: return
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
        (rideDirs() + trialDirs()).forEach { delete(it.name) }
        // The rides that wait are the rider's too, or they would turn up at a later start.
        committedImports().flatMap(::stagedRides).forEach { ride ->
            refusable(RideRefusal.DELETE) {
                if (!ride.deleteRecursively()) throw IOException("A waiting ride could not be deleted whole")
            }
        }
        countWaiting()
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
            val dir = rideDir(ride.id)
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
        Files.move(rideDir(from).resolve(segmentId).toPath(), rideDir(to).resolve(segmentId).toPath())
        openSegments[segmentId]?.takeIf { it.rideId == from }?.rideId = to
    }

    private fun segmentStart(rideId: String, segmentId: String): Long =
        openSegments[segmentId]?.open?.startMillis ?: readSegment(rideId, segmentId)?.startMillis ?: Long.MAX_VALUE

    private fun applyRetention(retention: RideRetention, nowMillis: Long) {
        val cutoff = retention.cutoff(nowMillis) ?: return
        _rides.value
            .filter { retention.expires(it, nowMillis) }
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
        rideDir(rideId).listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { dir ->
            readTrack(rideId, dir.name)?.fixes?.lastOrNull()?.timeMillis ?: readSegment(rideId, dir.name)?.endMillis
        }.maxOrNull()

    /** A summary written by an older summarizer is rebuilt from the track, which never changes. */
    private fun upgradeSummaries() {
        (rideDirs() + trialDirs())
            .mapNotNull(::readDocument)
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

    /** Rides from before distances were kept by segment. */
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
            rideDir(rideId).deleteRecursively()
        }
        recompute(previousId)
        // What a join that stopped half way left behind is still a ride.
        if (!done) recompute(rideId)
    }

    /** The ride with the segments that are really in it: a move cut half way leaves one listed in both. */
    private fun held(rideId: String): RideDocument {
        val ride = readDocument(rideId) ?: throw IOException("Ride $rideId cannot be read")
        return ride.copy(segmentIds = ride.segmentIds.filter { rideDir(rideId).resolve(it).exists() })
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
        rideDir(rideId).resolve(segmentId).deleteRecursively()
        val ride = readDocument(rideId) ?: return
        val remaining = ride.segmentIds - segmentId
        if (remaining.isEmpty()) {
            rideDir(rideId).deleteRecursively()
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
        val summary = RideSummarizer.summarizePieces(TrackPieces.of(closed.map { it.track }), closed.flatMap { it.events })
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
        rideDir(rideId).resolve(segmentId).resolve(TRACK).takeIf { it.exists() }?.let { TrackCodec.decode(it.readBytes()) }
    } catch (_: UnsupportedTrackVersionException) {
        null
    } catch (_: InvalidTrackException) {
        null
    }

    private fun readRide(rideId: String): LoadedRide? {
        val document = readDocument(rideId) ?: return null
        val segments = document.segmentIds.map { segmentId ->
            val dir = rideDir(rideId).resolve(segmentId)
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
            .mapNotNull(::readDocument)
            .sortedByDescending { it.summary?.startMillis ?: Long.MIN_VALUE }
    }

    /** Null for a missing or unreadable file: one bad ride never stops the list, the merge or a new ride. */
    private fun readDocument(rideId: String): RideDocument? = readDocument(rideDir(rideId))

    private fun readDocument(rideDir: File): RideDocument? =
        rideDir.resolve(RIDE).takeIf { it.exists() }?.let { file ->
            guarded("reading ${file.path}") { RideJson.decodeRide(file.readText()) }
        }

    private fun readSegment(rideId: String, segmentId: String): SegmentDocument? =
        rideDir(rideId).resolve(segmentId).resolve(SEGMENT).takeIf { it.exists() }?.let { file ->
            guarded("reading ${file.path}") { RideJson.decodeSegment(file.readText()) }
        }

    private fun writeDocument(document: RideDocument) {
        writeAtomically(rideDir(document.id).resolve(RIDE), RideJson.encodeRide(document))
    }

    private fun appendEvents(dir: File, events: List<RideEvent>) {
        if (events.isEmpty()) return
        dir.resolve(EVENTS).appendText(events.joinToString("") { RideEventCodec.encodeLine(it) + "\n" })
    }

    private fun segmentDir(segment: OpenSegment): File =
        rideDir(checkNotNull(segment.rideId)).resolve(segment.open.segmentId)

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
    private inline fun <T> guarded(what: String, block: () -> T): T? = try {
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

    internal companion object {
        private const val DECIDE_WITHOUT_FIX_MILLIS = 120_000L
        private const val OPEN_ROOM_MILLIS = 1_000L
        private const val MAX_WAIT_MILLIS = 60 * 60_000L
        private const val CLOCK_ROOM_MILLIS = 300_000L
        private const val RIDE = "ride.json"
        private const val MILEAGE = "mileage.ndjson"
        private const val BARRIER = "merge-barrier.json"
        private const val TRACK = "track.bin"
        private const val EVENTS = "events.ndjson"
        private const val SEGMENT = "segment.json"
        private const val TRIALS = ".trials"
        private const val TRIAL = "trial.json"

        /** What a discarded ride ends in until it is deleted whole. No ride id can hold a dot. */
        private const val GONE = ".gone"
        private const val IMPORT_PREFIX = ".import-"
        /** Rides wait one level down, so no ride id can be taken for [COMMITTED]. */
        const val STAGED = "rides"
        const val COMMITTED = "committed"
    }
}
