package com.opensab.domain.maintenance

/** The last sign of riding: under way, or when it stopped being seen. Outlives the process. */
data class RidingMark(val active: Boolean, val atMillis: Long)

/**
 * When a bike can be taken for parked. A lost link proves nothing, the ride may go on without it, and
 * the phone cannot follow its position in the background. So only time decides: [QUIET_MILLIS] with
 * no session, no recording and no motorcycle linked is longer than a tank lasts, and starting the
 * bike again after filling up links it again.
 */
object ParkedRule {

    const val QUIET_MILLIS = 8 * 3_600_000L

    /** Null when [mark] cannot be trusted, because it is missing, was never closed or lies ahead. */
    fun parkedFrom(mark: RidingMark?, lastFixMillis: Long?, nowMillis: Long): Long? {
        if (mark == null || mark.active || mark.atMillis > nowMillis) return null
        return maxOf(mark.atMillis, lastFixMillis?.takeIf { it <= nowMillis } ?: 0L) + QUIET_MILLIS
    }
}
