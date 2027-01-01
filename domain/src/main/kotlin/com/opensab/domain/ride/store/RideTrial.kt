package com.opensab.domain.ride.store

import kotlinx.serialization.Serializable

/**
 * `trial.json`: the ride was found short with exactly the segments in [judged]. Without this file, or
 * with any other set of segments, nobody has measured it whole, and it is kept.
 */
@Serializable
data class RideTrial(
    val judged: List<String>,
    /** No session that starts later can join it, whatever the join window says by then. */
    val untilMillis: Long,
)
