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
 */
class CrashEmergency(
    private val alert: StateFlow<CrashAlertState>,
    private val confirmingImpact: StateFlow<Boolean>,
) {
    /**
     * The impact is read first on purpose. The countdown starts before the impact stops awaiting
     * confirmation, so in this order the handover between the two is never seen as "nothing".
     */
    fun isOngoing(): Boolean = confirmingImpact.value || alert.value.isRealAlertActive()

    /** Each change re-reads both, so a stale half of a combination is never emitted. */
    val ongoing: Flow<Boolean> = merge(confirmingImpact, alert).map { isOngoing() }.distinctUntilChanged()

    suspend fun awaitOver() {
        ongoing.first { !it }
    }
}
