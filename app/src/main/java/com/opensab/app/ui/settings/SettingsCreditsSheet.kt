package com.opensab.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.People
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.ModalBottomSheet

/** The licence of OpenSAB, and every credit, grouped: people, maps, weather, libraries. A tap opens the credit's page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreditsSheet(onDismiss: () -> Unit) {
    val uri = LocalUriHandler.current
    val open = { url: String ->
        // A phone with no browser has nothing to open the page with.
        try {
            uri.openUri(url)
        } catch (noBrowser: IllegalArgumentException) {
        } catch (noBrowser: android.content.ActivityNotFoundException) {
        }
    }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding()) {
            item {
                Text(
                    stringResource(R.string.settings_credits_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                Text(
                    stringResource(R.string.settings_credits_copyright),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                Text(
                    stringResource(R.string.settings_credits_app),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp),
                )
                ListItem(
                    headlineContent = { Text(stringResource(R.string.settings_credits_read_licence)) },
                    leadingContent = { Icon(Icons.Default.Gavel, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickableCredit { open(Credits.LICENCE_URL) },
                )
            }
            for (group in Credits.groups) {
                item(key = group.title) {
                    Text(
                        stringResource(group.title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 4.dp),
                    )
                }
                items(group.credits, key = { it.name }) { credit ->
                    ListItem(
                        headlineContent = { Text(credit.name) },
                        supportingContent = if (credit.notice.isEmpty() && credit.licence.isEmpty()) null else {
                            {
                                Column {
                                    Text(credit.notice, style = MaterialTheme.typography.bodySmall)
                                    Text(credit.licence, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        },
                        leadingContent = { Icon(iconFor(group.title), contentDescription = null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickableCredit { open(credit.url) },
                    )
                }
            }
            item { androidx.compose.foundation.layout.Spacer(Modifier.padding(bottom = 32.dp)) }
        }
    }
}

private fun iconFor(group: Int) = when (group) {
    R.string.settings_credits_contributors -> Icons.Default.People
    R.string.settings_credits_maps -> Icons.Default.Map
    R.string.settings_credits_weather -> Icons.Default.Cloud
    else -> Icons.AutoMirrored.Filled.LibraryBooks
}

private fun Modifier.clickableCredit(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)
