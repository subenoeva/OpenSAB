package com.opensab.domain.ride

import com.opensab.domain.weather.WeatherConditionType
import com.opensab.domain.weather.WmoCaption
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What happened, never its content: "incoming call", not who called. */
enum class MarkerKind {
    CALL_INCOMING,
    CALL_ANSWERED,
    CALL_OUTGOING,
    MESSAGE_READ,
    MESSAGE_SENT,
    NAV_STARTED,
    NAV_ENDED,
    MUSIC_TRACK_CHANGED,
    LINK_LOST,
    GNSS_GAP,
    GNSS_DISABLED,
    LOCATION_NEEDS_APP,
    LOW_BATTERY,
    RIDER_BOOKMARK,
    RIDER_PAUSED,
    RIDER_RESUMED,
}

/** Something that happened during a segment, at the position of the last fix when there was one. */
@Serializable
sealed interface RideEvent {
    val timeMillis: Long
    val latitude: Double?
    val longitude: Double?

    @Serializable
    @SerialName("marker")
    data class Marker(
        override val timeMillis: Long,
        override val latitude: Double?,
        override val longitude: Double?,
        val kind: MarkerKind,
        /** Only on [MarkerKind.RIDER_PAUSED]: how many fixes the segment had by then. The next one starts another piece. */
        val fixIndex: Int? = null,
    ) : RideEvent {
        override fun toString(): String = "Marker(timeMillis=$timeMillis, kind=$kind)"
    }

    /** A reading the weather source published anyway; no request is ever made for the ride. */
    @Serializable
    @SerialName("weather")
    data class Weather(
        override val timeMillis: Long,
        override val latitude: Double?,
        override val longitude: Double?,
        val celsius: Double,
        val condition: WeatherConditionType,
        val caption: WmoCaption,
        val place: String? = null,
    ) : RideEvent {
        override fun toString(): String = "Weather(timeMillis=$timeMillis, condition=$condition)"
    }

    /** The recorder asked the receiver for something else, so the battery can be attributed. */
    @Serializable
    @SerialName("sampling")
    data class SamplingChanged(
        override val timeMillis: Long,
        override val latitude: Double?,
        override val longitude: Double?,
        val request: GnssRequest,
    ) : RideEvent {
        override fun toString(): String = "SamplingChanged(timeMillis=$timeMillis, request=$request)"
    }
}
