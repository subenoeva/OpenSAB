package com.opensab.app.ui.rides

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.theme.OpenSABTheme
import com.opensab.app.ui.common.OpenSabShapes
import androidx.compose.foundation.BorderStroke
import com.opensab.app.ui.common.AlertDialog

/** On the Rides tab: why nothing is recorded, and the one tap that fixes it. */
@Composable
fun PreciseLocationBanner(need: PreciseLocationNeed, onAct: () -> Unit, modifier: Modifier = Modifier) {
    if (need == PreciseLocationNeed.NONE) return
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = OpenSabShapes.Banner,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        // Two lines and the one button: the list starts right under it.
        Row(Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.LocationOff, contentDescription = null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.rides_precise_title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.rides_precise_short), style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = onAct,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            ) { Text(stringResource(if (need == PreciseLocationNeed.OPEN_SETTINGS) R.string.rides_precise_open_settings_short else R.string.rides_precise_allow_short)) }
        }
    }
}

/** Once after an update: the ride log is new and needs precise location. */
@Composable
fun PreciseLocationNotice(need: PreciseLocationNeed, onAct: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.LocationOff, contentDescription = null) },
        title = { Text(stringResource(R.string.rides_precise_notice_title)) },
        text = { Text(stringResource(R.string.rides_precise_notice) + "\n\n" + stringResource(explanation(need))) },
        confirmButton = { TextButton(onClick = onAct) { Text(stringResource(action(need))) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.rides_precise_not_now)) } },
    )
}

private fun explanation(need: PreciseLocationNeed): Int = when (need) {
    PreciseLocationNeed.UPGRADE -> R.string.rides_precise_upgrade
    PreciseLocationNeed.OPEN_SETTINGS -> R.string.rides_precise_settings
    PreciseLocationNeed.ASK, PreciseLocationNeed.NONE -> R.string.rides_precise_ask
}

private fun action(need: PreciseLocationNeed): Int =
    if (need == PreciseLocationNeed.OPEN_SETTINGS) R.string.rides_precise_open_settings else R.string.rides_precise_allow

@Preview
@Composable
private fun PreciseLocationBannerPreview() {
    OpenSABTheme { PreciseLocationBanner(PreciseLocationNeed.UPGRADE, onAct = {}) }
}
