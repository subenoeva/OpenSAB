package com.opensab.cluster.ride

import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.RideFigures
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.RideController
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.sab.protocol.projection.IconId

/** What `BACK` does on the ride page. */
internal enum class RideIntent { PAUSE, RESUME, START }

/** What `BACK` would act on, and how: a press meant to pause must never start another ride. */
internal data class RideKeySubject(val segmentId: String?, val intent: RideIntent)

/** Everything the ride page draws that can change, so two equal ones are the same frame. */
internal data class RideFace(
    val line1: String,
    val line2: String,
    val leftIcon: IconId?,
    val canOpenActions: Boolean,
    /** Null while the ride is about to start: there is nothing to pause yet. */
    val key: RideKeySubject?
) {
    companion object {
        fun of(
            controller: RideController,
            unit: RideDistanceUnit,
            nowMillis: Long,
            copy: ClusterTextResolver,
            figures: RideFigures
        ): RideFace {
            fun line(meters: Double, millis: Long) = "${figures.distance(meters, unit)} · ${figures.clock(millis)}"
            fun line(ride: LiveRide) = line(ride.distanceMeters, ride.elapsedActiveMillis(nowMillis))

            controller.live.value?.let { live ->
                val isPaused = live.status == LiveRideStatus.PAUSED
                return RideFace(
                    line1 = line(live),
                    line2 = copy.resolve(live.status.word()),
                    leftIcon = if (isPaused) IconId.LIVE_PLAY else IconId.LIVE_PAUSE,
                    canOpenActions = true,
                    key = RideKeySubject(live.segmentId, if (isPaused) RideIntent.RESUME else RideIntent.PAUSE)
                )
            }
            val halt = controller.halted.value ?: return RideFace(
                line1 = line(meters = 0.0, millis = 0L),
                line2 = copy.resolve(ClusterToken.RIDE_WAITING_GPS),
                leftIcon = null,
                canOpenActions = false,
                key = null
            )
            val stopped = copy.resolve(ClusterToken.RIDE_STOPPED)
            val last = halt.last
            return RideFace(
                line1 = last?.let(::line) ?: stopped,
                line2 = if (last == null) "" else stopped,
                leftIcon = IconId.LIVE_PLAY,
                canOpenActions = false,
                key = RideKeySubject(last?.segmentId, RideIntent.START)
            )
        }

        private fun LiveRideStatus.word(): ClusterToken = when (this) {
            LiveRideStatus.RECORDING -> ClusterToken.RIDE_RECORDING
            LiveRideStatus.PAUSED -> ClusterToken.RIDE_PAUSED
            LiveRideStatus.WAITING_FOR_FIX -> ClusterToken.RIDE_WAITING_GPS
            LiveRideStatus.GNSS_OFF -> ClusterToken.RIDE_GPS_OFF
            LiveRideStatus.LOCATION_NEEDS_APP -> ClusterToken.RIDE_NEEDS_APP
        }
    }
}
