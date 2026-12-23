package com.opensab.cluster.safety

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/**
 * Whether the process must stay alive for a real crash: an impact awaiting confirmation or an alert
 * that has not finished. Simulations do not count.
 *
 * [catchingUp] is the moment after a session in which its last samples may still arrive. It is not an
 * emergency yet, but the process has to be there to receive them.
 */
class CrashEmergency(
    private val alert: StateFlow<CrashAlertState>,
    private val confirmingImpact: StateFlow<Boolean>,
    private val catchingUp: StateFlow<Boolean>,
) {
    /**
     * The impact is read first on purpose. The countdown starts before the impact stops awaiting
     * confirmation, so in this order the handover between the two is never seen as "nothing".
     */
    fun isOngoing(): Boolean = confirmingImpact.value || alert.value.isRealAlertActive()

    /** Each change re-reads both, so a stale half of a combination is never emitted. */
    val ongoing: Flow<Boolean> = merge(confirmingImpact, alert).map { isOngoing() }.distinctUntilChanged()

    /** Returns at once if there is nothing to wait for, or as soon as the emergency is known. */
    suspend fun awaitLateSamples() {
        merge(catchingUp, confirmingImpact, alert).first { isOngoing() || !catchingUp.value }
    }

    suspend fun awaitOver() {
        merge(catchingUp, confirmingImpact, alert).first { !catchingUp.value && !isOngoing() }
    }
}
