package com.opensab.app.ui.rides

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.opensab.domain.ride.store.RideDocument
import com.opensab.domain.settings.RideDistanceUnit
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

/** A ride in a few words and its shape, the same wherever it is listed. */
@Composable
internal fun RideSummaryRow(
    ride: RideDocument,
    unit: RideDistanceUnit,
    zone: ZoneId,
    showVehicle: Boolean,
    modifier: Modifier = Modifier,
    locale: Locale = Locale.getDefault(),
) {
    val summary = ride.summary
    val startedAt = RideFormat.dateTime(summary?.startMillis ?: 0L, zone, locale)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        RideThumbnail(
            lines = remember(summary) { summary?.previewLines().orEmpty() },
            modifier = Modifier
                .size(76.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f), RoundedCornerShape(14.dp)),
        )
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    RideFormat.rideName(ride, zone, locale),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (ride.favorite) {
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Default.Favorite, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                }
            }
            if (ride.title?.isNotBlank() == true) {
                Text(startedAt, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(6.dp))
            if (summary != null) {
                Text(
                    listOfNotNull(
                        RideFormat.distance(summary.distanceMeters, unit, locale),
                        RideFormat.duration(summary.durationMillis),
                        summary.averageMovingSpeedMps?.let { RideFormat.speed(it, unit, locale) },
                    ).joinToString("  ·  "),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Medium,
                )
            }
            val extras = listOfNotNull(
                summary?.weather?.let { "${it.startCelsius.roundToInt()} °C" },
                ride.vehicleName.takeIf { showVehicle },
            )
            if (extras.isNotEmpty()) {
                Text(extras.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
