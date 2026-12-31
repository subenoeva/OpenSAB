package com.opensab.domain.autoconnect

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/**
 * Which devices the system has reported as linked, by address, from the ACL broadcasts and
 * from one look at what was already linked when the process began.
 *
 * It is what the phone was told, not what is true: nothing is linked until one of the two says
 * so, and a link that drops without an `ACL_DISCONNECTED` stays linked here until the next one. Both
 * errors are safe for the retry of a failed connection: the first retries nothing, the second retries a bounded number of
 * times. They are for the maintenance notice too: it also waits for hours without any sign of riding,
 * and a link believed alive only delays it.
 *
 * **Written only by the ACL broadcast handler**, once per broadcast, and by the probe of a
 * process that begins. In memory: it dies with the process, and so does the retry that reads it.
 */
class AclPresence {

    private val linkedAddresses = MutableStateFlow<Set<String>>(emptySet())

    fun record(action: String, deviceAddress: String) {
        val address = deviceAddress.uppercase()
        when (action) {
            AutoConnectEvaluator.ACTION_ACL_CONNECTED -> linkedAddresses.update { it + address }
            AutoConnectEvaluator.ACTION_ACL_DISCONNECTED -> linkedAddresses.update { it - address }
        }
    }

    /** Emits the current answer at once and every change after it. */
    fun linked(deviceAddress: String): Flow<Boolean> {
        val address = deviceAddress.uppercase()
        return linkedAddresses.map { address in it }.distinctUntilChanged()
    }
}
