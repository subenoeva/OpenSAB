package com.opensab.app.ui.rides

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.domain.settings.RideDistanceUnit
import java.time.ZoneId

/** The last ride, on the bike tab. [onOpen] gets its id. Its shape comes with its summary: no map is loaded. */
@Composable
fun LastRideCard(last: LastRide, onOpen: (String) -> Unit, modifier: Modifier = Modifier, zone: ZoneId = ZoneId.systemDefault()) {
    OpenSabCard(modifier, onClick = { onOpen(last.ride.id) }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.last_ride_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            RideSummaryRow(last.ride, last.unit, zone, last.showVehicle)
        }
    }
}

@Preview(name = "Last ride", widthDp = 360, showBackground = true)
@Preview(name = "Last ride, large font", widthDp = 360, fontScale = 2f, locale = "de", showBackground = true)
@Composable
private fun LastRideCardPreview() {
    OpenSABTheme {
        LastRideCard(LastRide(RidesPreviewData.ride("a", 0, 84.2, "A Illa & Cambados", favorite = true), RideDistanceUnit.KILOMETERS), onOpen = {})
    }
}
