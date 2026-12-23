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
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Map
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
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.common.ModalBottomSheet

/** Every licence and credit, grouped: maps, weather, libraries, and thanks. A tap opens the credit's page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreditsSheet(onDismiss: () -> Unit) {
    val uri = LocalUriHandler.current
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
                    stringResource(R.string.settings_credits_app),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
            }
            for (group in Credits.groups) {
                item(key = group.title) { GroupTitle(group.title) }
                items(group.credits, key = { it.name }) { credit ->
                    ListItem(
                        headlineContent = { Text(credit.name) },
                        supportingContent = {
                            Column {
                                Text(credit.notice, style = MaterialTheme.typography.bodySmall)
                                Text(credit.licence, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        },
                        leadingContent = { Icon(iconFor(group.title), contentDescription = null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickableCredit { uri.openPage(credit.url) },
                    )
                }
            }
            item(key = R.string.settings_credits_thanks) { GroupTitle(R.string.settings_credits_thanks) }
            items(Credits.thanks, key = { it.name }) { thanks ->
                ListItem(
                    headlineContent = { Text(thanks.name) },
                    supportingContent = { Text(stringResource(thanks.reason), style = MaterialTheme.typography.bodySmall) },
                    leadingContent = { Icon(Icons.Default.Favorite, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickableCredit { uri.openPage(thanks.url) },
                )
            }
            item { androidx.compose.foundation.layout.Spacer(Modifier.padding(bottom = 32.dp)) }
        }
    }
}

@Composable
private fun GroupTitle(title: Int) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 4.dp),
    )
}

/** A phone with no browser has nothing to open the page with. */
private fun UriHandler.openPage(url: String) {
    try {
        openUri(url)
    } catch (noBrowser: IllegalArgumentException) {
    } catch (noBrowser: android.content.ActivityNotFoundException) {
    }
}

private fun iconFor(group: Int) = when (group) {
    R.string.settings_credits_maps -> Icons.Default.Map
    R.string.settings_credits_weather -> Icons.Default.Cloud
    else -> Icons.AutoMirrored.Filled.LibraryBooks
}

private fun Modifier.clickableCredit(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)
