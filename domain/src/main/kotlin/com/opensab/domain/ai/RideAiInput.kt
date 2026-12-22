package com.opensab.domain.ai

import com.opensab.domain.ride.RideSummary
import com.opensab.domain.settings.RideDistanceUnit
import kotlin.math.roundToInt

/**
 * GPS-free projection of a ride sent to the local LLM. Deliberately omits coordinates, street names
 * and [RideSummary.preview] so private locations never enter a prompt.
 */
data class RideAiInput(
    val distanceValue: Double,
    val distanceUnitLabel: String,
    val movingMinutes: Int,
    val averageSpeedValue: Int?,
    val maxSpeedValue: Int?,
    val speedUnitLabel: String,
    val climbMeters: Int?,
    val descentMeters: Int?,
    val maxAltitudeMeters: Int?,
    val curveCount: Int,
    val curvinessPerUnit: Int,
    val maxLeanLeftDegrees: Int?,
    val maxLeanRightDegrees: Int?,
    val stopCount: Int,
    val vehicleName: String?,
    val timeOfDay: TimeOfDay,
) {
    override fun toString(): String =
        "RideAiInput(distance=$distanceValue $distanceUnitLabel, movingMinutes=$movingMinutes)"

    enum class TimeOfDay { MORNING, AFTERNOON, EVENING, NIGHT }

    companion object {
        private const val METERS_PER_KM = 1_000.0
        private const val METERS_PER_MILE = 1_609.344
        private const val MPS_TO_KMH = 3.6
        private const val MPS_TO_MPH = 2.23693629

        fun from(
            summary: RideSummary,
            vehicleName: String?,
            unit: RideDistanceUnit,
            timeOfDay: TimeOfDay,
        ): RideAiInput {
            val isMiles = unit == RideDistanceUnit.MILES
            val dist = if (isMiles) summary.distanceMeters / METERS_PER_MILE else summary.distanceMeters / METERS_PER_KM
            val speedFactor = if (isMiles) MPS_TO_MPH else MPS_TO_KMH
            val curviness = if (isMiles) {
                summary.curves.curvinessDegreesPerKm * (METERS_PER_MILE / METERS_PER_KM)
            } else {
                summary.curves.curvinessDegreesPerKm
            }
            return RideAiInput(
                distanceValue = (dist * 10.0).roundToInt() / 10.0,
                distanceUnitLabel = if (isMiles) "mi" else "km",
                movingMinutes = (summary.movingMillis / 60_000L).toInt().coerceAtLeast(0),
                averageSpeedValue = (summary.averageMovingSpeedMps ?: summary.averageSpeedMps)
                    ?.let { (it * speedFactor).roundToInt() },
                maxSpeedValue = summary.maxSpeedMps?.let { (it * speedFactor).roundToInt() },
                speedUnitLabel = if (isMiles) "mph" else "km/h",
                climbMeters = summary.elevation.gainMeters?.roundToInt(),
                descentMeters = summary.elevation.lossMeters?.roundToInt(),
                maxAltitudeMeters = summary.elevation.maxMeters?.roundToInt(),
                curveCount = summary.curves.left + summary.curves.right,
                curvinessPerUnit = curviness.roundToInt(),
                maxLeanLeftDegrees = summary.maxLeanLeftDegrees?.roundToInt(),
                maxLeanRightDegrees = summary.maxLeanRightDegrees?.roundToInt(),
                stopCount = summary.stops.size,
                vehicleName = vehicleName?.trim()?.takeIf { it.isNotEmpty() },
                timeOfDay = timeOfDay,
            )
        }
    }
}
