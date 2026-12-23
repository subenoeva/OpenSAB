package com.opensab.app.ui.rides.map

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.AlertDialog

/**
 * Compact (i) button tucked in the map's corner; tapping opens the layer credits dialog.
 * Every credit, with the libraries' licences, is also in Settings › About.
 */
@Composable
fun MapAttribution(credits: String, modifier: Modifier = Modifier) {
    if (credits.isEmpty()) return
    var dialog by remember { mutableStateOf(false) }
    FilledTonalIconButton(
        onClick = { dialog = true },
        modifier = modifier.size(36.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.82f),
        ),
    ) {
        Icon(
            Icons.Outlined.Info,
            contentDescription = stringResource(R.string.rides_cd_map_credits),
            modifier = Modifier.size(18.dp),
        )
    }
    if (dialog) {
        AlertDialog(
            onDismissRequest = { dialog = false },
            title = { Text(stringResource(R.string.rides_map_credits_title)) },
            text = {
                Column {
                    credits.split(" · ").forEach { Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp)) }
                    Text(stringResource(R.string.rides_map_credits_more), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = { TextButton(onClick = { dialog = false }) { Text(stringResource(R.string.rides_map_credits_close)) } },
        )
    }
}
