package com.opensab.sab.session.input

import com.opensab.sab.protocol.input.DashboardMode
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Tells a HU_MODE that the lost session left behind from the rider asking for the native cluster.
 * Armed on construction, for one subscription.
 *
 * The leftover arrives after the grant it would undo. The HU_MODE the BTU pushes on subscription
 * comes before, and is the cluster's current mode, so it passes without using this up.
 */
internal class LateHuGuard(private val timeSource: TimeSource) {
    private val armedAt = timeSource.markNow()
    private var grantedAt: TimeMark? = null
    private var spent = false

    /** True when [mode] is a leftover of the lost session and must not be acted on. */
    fun swallows(mode: DashboardMode): Boolean {
        if (mode == DashboardMode.SAB_MODE) {
            if (grantedAt == null) grantedAt = timeSource.markNow()
            return false
        }
        val granted = grantedAt
        if (granted == null || spent) return false
        spent = true
        return granted.elapsedNow() < AFTER_GRANT && armedAt.elapsedNow() < AFTER_ARMING
    }

    private companion object {
        val AFTER_GRANT = 1.seconds
        val AFTER_ARMING = 5.seconds
    }
}
