package com.opensab.domain.ride.store

import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.RideEvent

data class SegmentToImport(val document: SegmentDocument, val fixes: List<Fix>, val events: List<RideEvent>)

/** A ride from outside the store. Its summary is never taken from the outside: the store measures the track. */
data class RideToImport(val document: RideDocument, val segments: List<SegmentToImport>)

/** Rides written aside, complete and invisible, waiting for [RideImporter.commit] or [RideImporter.discard]. */
class StagedImport internal constructor(
    internal val folder: String,
    /** What the commit will add. */
    val rides: List<RideDocument>,
    /** Rides skipped because the phone already has them. */
    val alreadyPresent: Int,
)

/** Brings rides in, all or none: also if the process dies half way. */
interface RideImporter {
    /** Writes [rides] aside, one at a time. A failure, its own or the sequence's, leaves nothing behind. */
    suspend fun stage(rides: Sequence<RideToImport>): StagedImport

    /** @throws java.io.IOException when the rides could not be added; none was. */
    suspend fun commit(staged: StagedImport)

    fun discard(staged: StagedImport)
}

/** What names a ride or a segment on disk. It becomes a folder, so an id from outside has to match. */
object RideIds {
    private val VALID = Regex("[A-Za-z0-9_-]{1,64}")

    fun isValid(id: String): Boolean = VALID.matches(id)
}
