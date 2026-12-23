package com.opensab.cluster.garage

import com.opensab.domain.garage.GarageAction

/**
 * One time an action was put in front of the rider: that action, configured as it was then, in that
 * session. The same action shown again gets another one.
 *
 * It says nothing by itself and is only good for [GarageExecutionGate.submit], which compares
 * instances: one the gate did not hand out opens nothing. It must never be saved.
 */
class GarageReference(internal val expiresAtMillis: Long? = null) {
    override fun toString(): String = "GarageReference"
}

enum class GarageStatus {
    /** On offer: nothing has been asked for yet. */
    READY,
    SENDING,
    DONE,

    /** Edited or deleted after it was shown. Nothing was sent. */
    INVALID,

    /** It failed before the request went out. */
    NOT_SENT,

    /** The server answered that it did not do it. */
    REFUSED,

    /** The request went out and no answer came back: only the rider can tell whether the door moved. */
    UNCERTAIN,
}

/** What the gate holds. [action] carries the URL and the body: a screen takes [view] instead. */
data class GaragePresentation(val reference: GarageReference, val action: GarageAction, val status: GarageStatus) {
    val view: GarageView get() = GarageView(reference, action.name, action.geofence?.radiusMeters, status)
}

/** One session, and nothing about it: only good for telling whether two things belong to the same one. */
class GarageSession {
    override fun toString(): String = "GarageSession"
}

/** How the last request ended, in which session and when by [GarageExecutionGate.now]. */
class GarageResult(val view: GarageView, val session: GarageSession, val atMillis: Long) {
    override fun toString(): String = "GarageResult($view)"
}

/** All a screen may know about an action. [radiusMeters] is null when it has no proximity zone. */
data class GarageView(
    val reference: GarageReference,
    val name: String,
    val radiusMeters: Int?,
    val status: GarageStatus,
) {
    override fun toString(): String = "GarageView(radiusMeters=$radiusMeters, status=$status)"
}
