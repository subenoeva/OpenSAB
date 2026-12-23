package com.opensab.app.ui.dashboard.mirror

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.SignalCellularOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.signalGreen
import com.opensab.app.ui.dashboard.DeliveryTone
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.projection.ActiveIndicator

/** The colour the cluster received, as the panel would have painted it. */
internal fun ColorId.toComposeColor(): Color {
    val (red, green, blue) = defaultRgb
    return Color(red = red, green = green, blue = blue)
}

/** Never the only sign of it: whoever uses it has the words next to it. */
@Composable
internal fun DeliveryTone.color(): Color = when (this) {
    DeliveryTone.PENDING -> MaterialTheme.colorScheme.onSurfaceVariant
    DeliveryTone.SHOWN -> MaterialTheme.colorScheme.signalGreen
    DeliveryTone.UNSURE -> MaterialTheme.colorScheme.tertiary
    DeliveryTone.FAILED -> MaterialTheme.colorScheme.error
}

/** The status icons of the cluster's top bar, in the order the cluster has them. */
@Composable
internal fun MirrorIndicators(indicators: Set<ActiveIndicator>, modifier: Modifier = Modifier) {
    if (indicators.isEmpty()) return
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        indicators.sortedBy { it.bit }.forEach { indicator ->
            Icon(
                imageVector = indicator.icon(),
                contentDescription = stringResource(indicator.labelRes()),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

private fun ActiveIndicator.icon(): ImageVector = when (this) {
    ActiveIndicator.PHONE -> Icons.Filled.Phone
    ActiveIndicator.NAVIGATION -> Icons.Filled.Navigation
    ActiveIndicator.MUSIC -> Icons.Filled.MusicNote
    ActiveIndicator.MESSAGE -> Icons.AutoMirrored.Filled.Message
    ActiveIndicator.MUTE -> Icons.AutoMirrored.Filled.VolumeOff
    ActiveIndicator.NO_NETWORK -> Icons.Filled.SignalCellularOff
}

@StringRes
internal fun ActiveIndicator.labelRes(): Int = when (this) {
    ActiveIndicator.PHONE -> R.string.mirror_indicator_phone
    ActiveIndicator.NAVIGATION -> R.string.mirror_indicator_navigation
    ActiveIndicator.MUSIC -> R.string.mirror_indicator_music
    ActiveIndicator.MESSAGE -> R.string.mirror_indicator_message
    ActiveIndicator.MUTE -> R.string.mirror_indicator_mute
    ActiveIndicator.NO_NETWORK -> R.string.mirror_indicator_no_network
}
