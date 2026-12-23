package com.opensab.app.ui.garage

import androidx.annotation.StringRes
import com.opensab.app.R
import com.opensab.cluster.garage.GarageAdmission
import com.opensab.cluster.garage.GarageStatus
import com.opensab.cluster.garage.GarageView

/** How long a door has to be held for. */
internal const val GARAGE_HOLD_MILLIS = 1_000L

/** What became of an order, in words that claim no more than what is known. */
enum class GarageOutcome(@param:StringRes val labelRes: Int) {
    SENDING(R.string.garage_outcome_sending),
    SENT(R.string.garage_outcome_sent),
    BUSY(R.string.garage_outcome_busy),
    EXPIRED(R.string.garage_outcome_expired),
    CHANGED(R.string.garage_outcome_changed),
    NOT_SENT(R.string.garage_outcome_not_sent),
    REFUSED(R.string.garage_outcome_refused),

    /** It may have moved the door: only the rider can tell. */
    UNCERTAIN(R.string.garage_outcome_uncertain)
}

/** [name] says which action it is about: by the time it is read another one may be on offer. */
data class GarageFeedback(val name: String, val outcome: GarageOutcome) {
    override fun toString(): String = "GarageFeedback($outcome)"
}

/** An action to pick by its name. [number] tells it from others with the same one. */
data class GarageChoice(val id: String, val name: String, val number: Int?, val chosen: Boolean) {
    override fun toString(): String = "GarageChoice(chosen=$chosen)"
}

/**
 * The garage on the dashboard. [offer] is what the button sends, and without one there is no button.
 * [choices] is empty when there is nothing to choose from.
 */
data class GaragePanel(
    val offer: GarageView? = null,
    val choices: List<GarageChoice> = emptyList(),
    val feedback: GarageFeedback? = null
)

/** The garage in riding mode, where the page of the cluster says which action it is. */
data class RidingGarage(val offer: GarageView? = null, val feedback: GarageFeedback? = null)

/** Null while nothing has been asked for. */
internal fun GarageStatus.outcome(): GarageOutcome? = when (this) {
    GarageStatus.READY -> null
    GarageStatus.SENDING -> GarageOutcome.SENDING
    GarageStatus.DONE -> GarageOutcome.SENT
    GarageStatus.INVALID -> GarageOutcome.CHANGED
    GarageStatus.NOT_SENT -> GarageOutcome.NOT_SENT
    GarageStatus.REFUSED -> GarageOutcome.REFUSED
    GarageStatus.UNCERTAIN -> GarageOutcome.UNCERTAIN
}

/** Null when it went ahead, and when the session that could have told is gone. */
internal fun GarageAdmission.outcome(): GarageOutcome? = when (this) {
    GarageAdmission.ACCEPTED, GarageAdmission.NO_SESSION -> null
    GarageAdmission.BUSY -> GarageOutcome.BUSY
    GarageAdmission.EXPIRED -> GarageOutcome.EXPIRED
    GarageAdmission.INVALID -> GarageOutcome.CHANGED
}
