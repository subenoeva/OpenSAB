package com.opensab.domain.safety

import kotlinx.coroutines.flow.Flow

/** Single 3-axis accelerometer reading in m/s² (including gravity). */
data class AccelSample(
    val x: Double,
    val y: Double,
    val z: Double,
    val timestampMillis: Long,
)

/**
 * What the phone says about its accelerometer. [maxRangeG] is per axis. [memorySamples] is how many
 * samples the sensor can keep while the processor sleeps, and [reservedSamples] how many of those it
 * does not share with other sensors.
 */
data class AccelerometerInfo(val maxRangeG: Double, val memorySamples: Int, val reservedSamples: Int)

/**
 * Platform accelerometer stream; collecting registers the sensor, cancelling unregisters it. It ends
 * when there is no sensor to listen to.
 */
fun interface AccelerometerSource {
    fun samples(): Flow<AccelSample>

    /** Null when there is no accelerometer, or nothing is known about it. */
    fun describe(): AccelerometerInfo? = null
}
