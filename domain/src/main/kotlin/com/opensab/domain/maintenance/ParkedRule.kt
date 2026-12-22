package com.opensab.domain.maintenance

/** A moment nobody can move by setting the clock: time since [bootId] began, meaningless in any other boot. */
data class BootTime(val bootId: String, val elapsedMillis: Long)

/** The last sign of riding: under way, or when it stopped being seen. Outlives the process. */
data class RidingMark(val active: Boolean, val at: BootTime)

/**
 * When a bike can be taken for parked. A lost link proves nothing, the ride may go on without it, and
 * the phone cannot follow its position in the background. So only time decides: [QUIET_MILLIS] with
 * no session, no recording and no motorcycle linked is longer than a tank lasts, and starting the
 * bike again after filling up links it again.
 */
object ParkedRule {

    const val QUIET_MILLIS = 8 * 3_600_000L

    /**
     * How much is left to wait, 0 once parked. [sinceLastFixMillis] comes from the wall clock, so it
     * can only make the wait longer. Null when [mark] says nothing about how long it has been: there
     * is none, it was never closed, or the phone has restarted since. The wait then starts over.
     */
    fun remaining(mark: RidingMark?, sinceLastFixMillis: Long?, now: BootTime): Long? {
        if (mark == null || mark.active || mark.at.bootId != now.bootId) return null
        val sinceMark = now.elapsedMillis - mark.at.elapsedMillis
        if (sinceMark < 0) return null
        val quiet = minOf(sinceMark, sinceLastFixMillis?.takeIf { it >= 0 } ?: sinceMark)
        return (QUIET_MILLIS - quiet).coerceAtLeast(0)
    }
}
