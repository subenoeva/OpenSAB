package com.opensab.app.ui.riding

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AcUnit
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Dehaze
import androidx.compose.material.icons.filled.ForkLeft
import androidx.compose.material.icons.filled.ForkRight
import androidx.compose.material.icons.filled.Merge
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.RampLeft
import androidx.compose.material.icons.filled.RampRight
import androidx.compose.material.icons.filled.RoundaboutLeft
import androidx.compose.material.icons.filled.RoundaboutRight
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Straight
import androidx.compose.material.icons.filled.Thunderstorm
import androidx.compose.material.icons.filled.TurnLeft
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material.icons.filled.TurnSharpLeft
import androidx.compose.material.icons.filled.TurnSharpRight
import androidx.compose.material.icons.filled.TurnSlightLeft
import androidx.compose.material.icons.filled.TurnSlightRight
import androidx.compose.material.icons.filled.UTurnLeft
import androidx.compose.material.icons.filled.UTurnRight
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material.icons.filled.WbCloudy
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.ui.graphics.vector.ImageVector
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.sab.protocol.projection.IconId

/** The icon of a list entry, or null for one this screen has no drawing for: the entry goes without. */
internal fun IconId.ridingIcon(): ImageVector? = when (this) {
    IconId.WEATHER_SUN_AND_CLOUD -> Icons.Filled.WbCloudy
    IconId.NAVIGATION -> Icons.Filled.Navigation
    IconId.CALL -> Icons.Filled.Call
    IconId.MESSAGE -> Icons.AutoMirrored.Filled.Chat
    IconId.MUSIC -> Icons.Filled.MusicNote
    IconId.VOLUME -> Icons.AutoMirrored.Filled.VolumeUp
    IconId.MIC -> Icons.Filled.Mic
    IconId.FAVORITE_CONTACT -> Icons.Filled.Star
    else -> null
}

internal fun WeatherConditionType.ridingIcon(): ImageVector = when (this) {
    WeatherConditionType.SUNNY, WeatherConditionType.CLEAR -> Icons.Filled.WbSunny
    WeatherConditionType.SUN_AND_CLOUD -> Icons.Filled.WbCloudy
    WeatherConditionType.CLOUDY, WeatherConditionType.UNKNOWN -> Icons.Filled.Cloud
    WeatherConditionType.RAIN -> Icons.Filled.WaterDrop
    WeatherConditionType.STORM -> Icons.Filled.Thunderstorm
    WeatherConditionType.SNOW -> Icons.Filled.AcUnit
    WeatherConditionType.FOG -> Icons.Filled.Dehaze
}

/** Exhaustive on purpose: a new maneuver must not fall back to an arrow pointing the wrong way. */
internal fun ManeuverType.ridingIcon(): ImageVector = when (this) {
    ManeuverType.STRAIGHT, ManeuverType.DEPART -> Icons.Filled.Straight
    ManeuverType.TURN_SLIGHT_LEFT -> Icons.Filled.TurnSlightLeft
    ManeuverType.TURN_LEFT -> Icons.Filled.TurnLeft
    ManeuverType.TURN_SHARP_LEFT -> Icons.Filled.TurnSharpLeft
    ManeuverType.TURN_SLIGHT_RIGHT -> Icons.Filled.TurnSlightRight
    ManeuverType.TURN_RIGHT -> Icons.Filled.TurnRight
    ManeuverType.TURN_SHARP_RIGHT -> Icons.Filled.TurnSharpRight
    ManeuverType.UTURN -> Icons.Filled.UTurnLeft
    ManeuverType.UTURN_RIGHT -> Icons.Filled.UTurnRight
    ManeuverType.FORK_LEFT -> Icons.Filled.ForkLeft
    ManeuverType.FORK_RIGHT -> Icons.Filled.ForkRight
    ManeuverType.RAMP_LEFT -> Icons.Filled.RampLeft
    ManeuverType.RAMP_RIGHT -> Icons.Filled.RampRight
    ManeuverType.MERGE -> Icons.Filled.Merge
    ManeuverType.ROUNDABOUT, ManeuverType.ROUNDABOUT_EXIT,
    ManeuverType.ROUNDABOUT_SHARP_RIGHT, ManeuverType.ROUNDABOUT_RIGHT,
    ManeuverType.ROUNDABOUT_SLIGHT_RIGHT, ManeuverType.ROUNDABOUT_STRAIGHT,
    ManeuverType.ROUNDABOUT_SLIGHT_LEFT, ManeuverType.ROUNDABOUT_LEFT,
    ManeuverType.ROUNDABOUT_SHARP_LEFT, ManeuverType.ROUNDABOUT_UTURN -> Icons.Filled.RoundaboutRight
    ManeuverType.ROUNDABOUT_CW, ManeuverType.ROUNDABOUT_EXIT_CW,
    ManeuverType.ROUNDABOUT_SHARP_RIGHT_CW, ManeuverType.ROUNDABOUT_RIGHT_CW,
    ManeuverType.ROUNDABOUT_SLIGHT_RIGHT_CW, ManeuverType.ROUNDABOUT_STRAIGHT_CW,
    ManeuverType.ROUNDABOUT_SLIGHT_LEFT_CW, ManeuverType.ROUNDABOUT_LEFT_CW,
    ManeuverType.ROUNDABOUT_SHARP_LEFT_CW, ManeuverType.ROUNDABOUT_UTURN_CW -> Icons.Filled.RoundaboutLeft
    ManeuverType.DESTINATION, ManeuverType.DESTINATION_LEFT, ManeuverType.DESTINATION_RIGHT -> Icons.Filled.Flag
    ManeuverType.UNKNOWN -> Icons.Filled.Navigation
}
