package com.opensab.domain.ride.store

import com.opensab.domain.ride.RideSummary
import com.opensab.logging.DeviceAlias
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class CloseKind {
    /** The session closed; [SegmentDocument.closeReason] says why. */
    SESSION_CLOSED,
    LOW_BATTERY,

    /** The process died with the segment open; closed on recovery at its last fix. */
    TRUNCATED,

    /** Not one valid fix: the segment is deleted and never shown. */
    NO_FIX,

    /** The rider said the ride was over: no later segment continues it. */
    RIDER_ENDED,
}

/** `segment.json`: written once, when the segment closes. Its absence is what marks a truncated segment. */
@Serializable
data class SegmentDocument(
    val id: String,
    val sessionId: Long? = null,
    val startMillis: Long,
    val endMillis: Long,
    val closeKind: CloseKind,
    val closeReason: String? = null,
    val fixCount: Int = 0,
    val endLatitude: Double? = null,
    val endLongitude: Double? = null,
) {
    override fun toString(): String = "SegmentDocument(id=$id, closeKind=$closeKind, fixCount=$fixCount)"
}

/**
 * One segment's distance and the motorcycle that recorded it, which joining rides never changes: a
 * ride has one motorcycle to show, its segments keep their own.
 */
@Serializable
data class SegmentMileage(
    val segmentId: String,
    val vehicleAddress: String? = null,
    val meters: Double = 0.0,
    /** Null until the segment closes and is measured. */
    val endMillis: Long? = null,
) {
    override fun toString(): String =
        "SegmentMileage(segmentId=$segmentId, vehicle=${DeviceAlias.of(vehicleAddress)}, meters=$meters)"
}

/** `ride.json`: what the rider edits plus the derived summary. Every field has a default, so old files read. */
@Serializable
data class RideDocument(
    val id: String,
    val title: String? = null,
    val notes: String = "",
    val favorite: Boolean = false,
    val vehicleAddress: String? = null,
    val vehicleName: String? = null,
    val segmentIds: List<String> = emptyList(),
    val summary: RideSummary? = null,
    /** True when a segment of this ride could not be read; the ride stays, shown as unsupported. */
    val unsupported: Boolean = false,
    /** Read through [mileageBySegment]: a ride from an older version has none until it is measured again. */
    val mileage: List<SegmentMileage> = emptyList(),
) {
    override fun toString(): String =
        "RideDocument(id=$id, vehicle=${DeviceAlias.of(vehicleAddress)}, segmentIds=$segmentIds)"

    /** One entry per segment. A segment with none on file belongs to the ride's motorcycle. */
    fun mileageBySegment(): List<SegmentMileage> {
        val known = mileage.associateBy { it.segmentId }
        return segmentIds.map { known[it] ?: SegmentMileage(it, vehicleAddress) }
    }
}

object RideJson {

    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun encodeRide(document: RideDocument): String = json.encodeToString(RideDocument.serializer(), document)

    fun decodeRide(text: String): RideDocument = json.decodeFromString(RideDocument.serializer(), text)

    fun encodeMileage(mileage: SegmentMileage): String = json.encodeToString(SegmentMileage.serializer(), mileage)

    fun decodeMileage(text: String): SegmentMileage = json.decodeFromString(SegmentMileage.serializer(), text)

    fun encodeSegment(document: SegmentDocument): String = json.encodeToString(SegmentDocument.serializer(), document)

    fun decodeSegment(text: String): SegmentDocument = json.decodeFromString(SegmentDocument.serializer(), text)

    fun encodeTrial(trial: RideTrial): String = json.encodeToString(RideTrial.serializer(), trial)

    fun decodeTrial(text: String): RideTrial = json.decodeFromString(RideTrial.serializer(), text)
}
