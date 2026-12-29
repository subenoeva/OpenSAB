package com.opensab.domain.ride

import kotlinx.serialization.Serializable

/** How hard the rider wants the receiver to work. */
enum class RideGnssMode { PRECISE, BALANCED, SAVER }

/** What the recorder asks the platform for; translated to a location request by the adapter. */
@Serializable
data class GnssRequest(
    val intervalMillis: Long,
    val minDistanceMeters: Double,
    /** How long the chip may hold fixes back to deliver them in one batch; 0 means one by one. */
    val maxUpdateDelayMillis: Long,
)

sealed interface SamplingDecision {
    data class Request(val request: GnssRequest) : SamplingDecision

    /** The battery is too low to keep the receiver on: close the segment and stop asking. */
    data object CloseLowBattery : SamplingDecision
}

data class SamplingInput(
    val mode: RideGnssMode,
    val charging: Boolean,
    val batteryPercent: Int,
    val motion: MotionState,
    val stoppedForMillis: Long,
    val screenOn: Boolean,
)

/**
 * The sampling table of the ride log, evaluated top to bottom: charging, critical battery, low
 * battery, then the rider's mode. Saving comes from what is done while stopped and from waking the
 * processor less, not from going from one to three seconds while riding.
 */
object SamplingPolicy {

    const val CRITICAL_BATTERY_PERCENT = 5
    const val LOW_BATTERY_PERCENT = 15
    const val LONG_STOP_MILLIS = 180_000L
    const val SCREEN_OFF_BATCH_MILLIS = 10_000L

    /** Too low to keep the receiver on, or to turn it on again. */
    fun isCritical(charging: Boolean, batteryPercent: Int): Boolean =
        !charging && batteryPercent <= CRITICAL_BATTERY_PERCENT

    fun decide(input: SamplingInput): SamplingDecision {
        val batch = if (input.screenOn) 0L else SCREEN_OFF_BATCH_MILLIS
        if (input.charging) return request(1_000, 0.0, batch)
        if (isCritical(input.charging, input.batteryPercent)) return SamplingDecision.CloseLowBattery
        val mode = if (input.batteryPercent <= LOW_BATTERY_PERCENT) RideGnssMode.SAVER else input.mode
        val longStop = input.motion == MotionState.STOPPED && input.stoppedForMillis >= LONG_STOP_MILLIS
        return when (mode) {
            RideGnssMode.PRECISE -> request(1_000, 0.0, batch)
            RideGnssMode.BALANCED -> if (longStop) request(10_000, 0.0, batch) else request(1_000, 0.0, batch)
            RideGnssMode.SAVER -> if (longStop) request(30_000, 0.0, batch) else request(3_000, 10.0, batch)
        }
    }

    private fun request(interval: Long, distance: Double, batch: Long) =
        SamplingDecision.Request(GnssRequest(interval, distance, batch))
}
