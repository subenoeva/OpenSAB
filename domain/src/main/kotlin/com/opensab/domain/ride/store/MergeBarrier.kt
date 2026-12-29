package com.opensab.domain.ride.store

import kotlinx.serialization.Serializable

/**
 * `merge-barrier.json`: no segment that ended by [endedMillis] is ever continued. It holds the rider's
 * order to end or start a ride also when that ride was left with nothing to keep, or was deleted.
 */
@Serializable
data class MergeBarrier(val endedMillis: Long)
