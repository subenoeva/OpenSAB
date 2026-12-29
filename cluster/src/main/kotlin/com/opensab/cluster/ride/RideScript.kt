package com.opensab.cluster.ride

import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.RideController
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechQuantity
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.domain.speech.SpeechWord
import kotlin.math.roundToInt

private const val METERS_PER_KILOMETER = 1_000.0
private const val METERS_PER_MILE = 1_609.344
private const val MILLIS_PER_MINUTE = 60_000L
private const val MINUTES_PER_HOUR = 60

/** How the ride is, then its figures: "Recording, 12 kilometers, 42 minutes". */
internal fun RideController.summary(unit: RideDistanceUnit, nowMillis: Long): SpeechRequest {
    live.value?.let { return figures(it.status.spoken(), it, unit, nowMillis) }
    val halt = halted.value ?: return figures(SpeechWord.RIDE_WAITING_GPS, null, unit, nowMillis)
    val last = halt.last ?: return SpeechRequest(SpeechToken.RIDE_STOPPED)
    return figures(SpeechWord.RIDE_STOPPED, last, unit, nowMillis)
}

/** What the buttons do now, or null while the ride is about to start and `BACK` does nothing. */
internal fun RideController.help(): SpeechHelp? = when {
    live.value?.status == LiveRideStatus.PAUSED -> SpeechHelp.RIDE_PAUSED
    live.value != null -> SpeechHelp.RIDE_RECORDING
    halted.value != null -> SpeechHelp.RIDE_STOPPED
    else -> null
}

private fun figures(state: SpeechWord, ride: LiveRide?, unit: RideDistanceUnit, nowMillis: Long): SpeechRequest {
    val meters = ride?.distanceMeters ?: 0.0
    val distance = when (unit) {
        RideDistanceUnit.KILOMETERS -> SpeechArg.Quantity(SpeechQuantity.KILOMETERS, (meters / METERS_PER_KILOMETER).roundToInt())
        RideDistanceUnit.MILES -> SpeechArg.Quantity(SpeechQuantity.MILES, (meters / METERS_PER_MILE).roundToInt())
    }
    val total = ((ride?.elapsedActiveMillis(nowMillis) ?: 0L) / MILLIS_PER_MINUTE).toInt()
    val minutes = SpeechArg.Quantity(SpeechQuantity.MINUTES, total % MINUTES_PER_HOUR)
    if (total < MINUTES_PER_HOUR) return SpeechRequest(SpeechToken.RIDE_SUMMARY, SpeechArg.Word(state), distance, minutes)
    val hours = SpeechArg.Quantity(SpeechQuantity.HOURS, total / MINUTES_PER_HOUR)
    return SpeechRequest(SpeechToken.RIDE_SUMMARY_HOURS, SpeechArg.Word(state), distance, hours, minutes)
}

private fun LiveRideStatus.spoken(): SpeechWord = when (this) {
    LiveRideStatus.RECORDING -> SpeechWord.RIDE_RECORDING
    LiveRideStatus.PAUSED -> SpeechWord.RIDE_PAUSED
    LiveRideStatus.WAITING_FOR_FIX -> SpeechWord.RIDE_WAITING_GPS
    LiveRideStatus.GNSS_OFF -> SpeechWord.RIDE_GPS_OFF
    LiveRideStatus.LOCATION_NEEDS_APP -> SpeechWord.RIDE_NEEDS_APP
}
