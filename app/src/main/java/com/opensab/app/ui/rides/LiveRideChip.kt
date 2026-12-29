package com.opensab.app.ui.rides

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.motion.SlidingText
import com.opensab.domain.ride.LiveRide
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.settings.RideDistanceUnit
import java.util.Locale

/** What the chip says, decided without Compose so it can be tested. */
sealed interface LiveChipText {
    data class Recording(val distance: String, val clock: String) : LiveChipText
    data class Paused(val distance: String, val clock: String) : LiveChipText
    data object WaitingForFix : LiveChipText
    data object NeedsApp : LiveChipText
    data object GnssOff : LiveChipText

    companion object {
        fun of(live: LiveRide, unit: RideDistanceUnit, nowMillis: Long, locale: Locale): LiveChipText = when (live.status) {
            LiveRideStatus.RECORDING -> Recording(
                RideFormat.distance(live.distanceMeters, unit, locale),
                RideFormat.clock(live.elapsedActiveMillis(nowMillis)),
            )
            LiveRideStatus.PAUSED -> Paused(
                RideFormat.distance(live.distanceMeters, unit, locale),
                RideFormat.clock(live.elapsedActiveMillis(nowMillis)),
            )
            LiveRideStatus.WAITING_FOR_FIX -> WaitingForFix
            LiveRideStatus.LOCATION_NEEDS_APP -> NeedsApp
            LiveRideStatus.GNSS_OFF -> GnssOff
        }
    }
}

/**
 * The ride log during a session: what is being recorded, or why not, with the switch that turns the
 * log off and on and the button that asks for precise location.
 */
@Composable
fun RideChip(
    state: RideChipState,
    unit: RideDistanceUnit,
    nowMillis: Long,
    onToggle: (Boolean) -> Unit,
    onAllow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (state) {
        is RideChipState.Live -> Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            LiveRideChip(state.ride, unit, nowMillis, Modifier.weight(1f))
            Switch(checked = true, onCheckedChange = onToggle, modifier = Modifier.padding(start = 8.dp))
        }
        RideChipState.Starting -> Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Pill(stringResource(R.string.rides_chip_starting), MaterialTheme.colorScheme.outline, warning = false, Modifier.weight(1f))
            Switch(checked = true, onCheckedChange = onToggle, modifier = Modifier.padding(start = 8.dp))
        }
        RideChipState.Stopped -> Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Pill(stringResource(R.string.rides_chip_stopped), MaterialTheme.colorScheme.outline, warning = false, Modifier.weight(1f))
            Switch(checked = true, onCheckedChange = onToggle, modifier = Modifier.padding(start = 8.dp))
        }
        RideChipState.Off -> Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Pill(stringResource(R.string.rides_chip_off), MaterialTheme.colorScheme.outline, warning = false, Modifier.weight(1f))
            Switch(checked = false, onCheckedChange = onToggle, modifier = Modifier.padding(start = 8.dp))
        }
        RideChipState.NeedsPrecise -> Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Pill(stringResource(R.string.rides_chip_needs_precise), MaterialTheme.colorScheme.error, warning = true, Modifier.weight(1f))
            TextButton(onClick = onAllow) { Text(stringResource(R.string.rides_chip_allow)) }
        }
    }
}

@Composable
private fun Pill(text: String, dot: Color, warning: Boolean, modifier: Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.size(10.dp).background(dot, CircleShape))
            Spacer(Modifier.width(8.dp))
            SlidingText(
                text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (warning) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** "● Recording · 42.3 km · 1:12", or why it is not: outside the mirror card, which is only the cluster. */
@Composable
fun LiveRideChip(live: LiveRide, unit: RideDistanceUnit, nowMillis: Long, modifier: Modifier = Modifier) {
    val text = LiveChipText.of(live, unit, nowMillis, LocalLocale.current.platformLocale)
    val warning = text is LiveChipText.NeedsApp || text is LiveChipText.GnssOff
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = if (warning) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(
                Modifier.size(10.dp).background(
                    if (warning || text is LiveChipText.Recording) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline,
                    CircleShape,
                )
            )
            Spacer(Modifier.width(8.dp))
            SlidingText(
                when (text) {
                    is LiveChipText.Recording -> stringResource(R.string.rides_live_recording, text.distance, text.clock)
                    is LiveChipText.Paused -> stringResource(R.string.rides_live_paused, text.distance, text.clock)
                    LiveChipText.WaitingForFix -> stringResource(R.string.rides_live_waiting)
                    LiveChipText.NeedsApp -> stringResource(R.string.rides_live_needs_app)
                    LiveChipText.GnssOff -> stringResource(R.string.rides_live_gnss_off)
                },
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = if (warning) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

/** What of [state] is worth a line over the menu. That it is off, stopped or about to begin is not. */
fun rideLineOf(state: RideChipState, unit: RideDistanceUnit, nowMillis: @Composable () -> Long, onAllow: () -> Unit): (@Composable () -> Unit)? =
    when (state) {
        is RideChipState.Live -> { -> LiveRideChip(state.ride, unit, nowMillis()) }
        RideChipState.NeedsPrecise -> { -> RideChip(state, unit, nowMillis = 0, onToggle = {}, onAllow = onAllow) }
        RideChipState.Starting, RideChipState.Stopped, RideChipState.Off -> null
    }

@Preview(showBackground = true)
@Composable
private fun LiveRideChipPreview() {
    OpenSABTheme {
        LiveRideChip(LiveRide("s", 0L, 42_300.0, LiveRideStatus.RECORDING), RideDistanceUnit.KILOMETERS, nowMillis = 4_320_000)
    }
}
