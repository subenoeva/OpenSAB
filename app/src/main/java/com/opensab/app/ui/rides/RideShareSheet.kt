package com.opensab.app.ui.rides

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.SportsScore
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.ModalBottomSheet
import com.opensab.domain.ride.export.RideExportFormat

/** What leaves the phone: a private zone's radius and the trim the share sheet's switch puts on. */
object RidePrivacy {
    const val ZONE_METERS = 300
    const val DEFAULT_TRIM_METERS = 200
}

/**
 * Everything that sends the ride out of the phone: first what of it leaves (the trim and the zones
 * at its two ends, each a switch that reads what the settings hold), then the files.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RideShareSheet(
    state: RideDetailUiState,
    onIntent: (RideDetailUiIntent) -> Unit,
    onOpenPostcard: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
            Text(
                stringResource(R.string.rides_share_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            Heading(R.string.rides_share_privacy)
            Toggle(
                icon = Icons.Default.ContentCut,
                title = stringResource(R.string.rides_share_trim),
                detail = if (state.trimMeters > 0) stringResource(R.string.rides_share_trim_on, state.trimMeters) else stringResource(R.string.rides_share_trim_off),
                checked = state.trimMeters > 0,
            ) { onIntent(RideDetailUiIntent.SetTrim(it)) }
            Toggle(
                icon = Icons.Default.Flag,
                title = stringResource(R.string.rides_share_hide_start),
                detail = stringResource(R.string.rides_share_zone_desc, RidePrivacy.ZONE_METERS),
                checked = state.startHidden,
            ) { onIntent(RideDetailUiIntent.SetEndHidden(start = true, hidden = it)) }
            Toggle(
                icon = Icons.Default.SportsScore,
                title = stringResource(R.string.rides_share_hide_end),
                detail = stringResource(R.string.rides_share_zone_desc, RidePrivacy.ZONE_METERS),
                checked = state.endHidden,
            ) { onIntent(RideDetailUiIntent.SetEndHidden(start = false, hidden = it)) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Heading(R.string.rides_share_image)
            ListItem(
                headlineContent = { Text(stringResource(R.string.rides_postcard_title)) },
                supportingContent = { Text(stringResource(R.string.rides_postcard_desc)) },
                leadingContent = { Icon(Icons.Default.Image, contentDescription = null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable {
                    onDismiss()
                    onOpenPostcard()
                },
            )
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Heading(R.string.rides_share_files)
            for ((label, icon, intent) in listOf(
                Triple(R.string.rides_action_export_gpx, Icons.Default.FileDownload, RideDetailUiIntent.Export(RideExportFormat.GPX)),
                Triple(R.string.rides_action_export_geojson, Icons.Default.DataObject, RideDetailUiIntent.Export(RideExportFormat.GEOJSON)),
                Triple(R.string.rides_action_export_csv, Icons.Default.TableChart, RideDetailUiIntent.Export(RideExportFormat.CSV)),
                Triple(R.string.rides_action_open_in, Icons.AutoMirrored.Filled.OpenInNew, RideDetailUiIntent.OpenIn),
            )) {
                ListItem(
                    headlineContent = { Text(stringResource(label)) },
                    leadingContent = { Icon(icon, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable {
                        onDismiss()
                        onIntent(intent)
                    },
                )
            }
        }
    }
}

@Composable
private fun Heading(text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp),
    )
}

/** The whole row toggles, as the switch does. */
@Composable
private fun Toggle(icon: ImageVector, title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(detail) },
        leadingContent = { Icon(icon, contentDescription = null) },
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(role = Role.Switch) { onChange(!checked) },
    )
}
