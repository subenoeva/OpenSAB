package com.opensab.app.ui.settings.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Garage
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.opensab.app.R
import com.opensab.app.ui.settings.SettingsHubDivider
import com.opensab.app.ui.settings.SettingsHubRow

/** More than any setting needs, so that something pasted by mistake does not fill the saved state. */
internal const val MAX_QUERY = 100

/** For the tests: the pages of Settings have text fields of their own. */
internal const val SEARCH_FIELD_TAG = "settingsSearchField"

@Composable
internal fun SettingsSearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = query,
        onValueChange = onQueryChange,
        modifier = modifier.fillMaxWidth().testTag(SEARCH_FIELD_TAG),
        singleLine = true,
        shape = RoundedCornerShape(28.dp),
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onQueryChange("") }) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.settings_search_clear))
                }
            }
        } else {
            null
        },
        placeholder = { Text(stringResource(R.string.settings_search_hint)) },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        // The results are already there: the key only makes room for them.
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
    )
}

/** What was [found], in one card. A row opens the page of its setting and never changes it. */
@Composable
internal fun SettingsSearchResults(
    found: List<SearchableSetting>,
    canOpenSetup: Boolean,
    onOpen: (SettingsPlace) -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
) {
    LazyColumn(modifier = modifier, state = listState, contentPadding = contentPadding) {
        if (found.isEmpty()) item(key = "nothing") { NothingFound() }
        itemsIndexed(found, key = { _, setting -> setting.entry.name }) { index, setting ->
            val isOff = setting.entry == SettingsSearchEntry.PAGE_SETUP && !canOpenSetup
            Surface(
                shape = cardSlice(isFirst = index == 0, isLast = index == found.lastIndex),
                color = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                Column {
                    if (index > 0) SettingsHubDivider()
                    SettingsHubRow(
                        icon = setting.entry.place.icon(),
                        title = setting.title,
                        subtitle = if (isOff) stringResource(R.string.setup_settings_linked) else setting.path,
                        onClick = { onOpen(setting.entry.place) },
                        enabled = !isOff,
                    )
                }
            }
        }
    }
}

/** The rows are separate items of the list, and together look like one card. */
private fun cardSlice(isFirst: Boolean, isLast: Boolean): RoundedCornerShape {
    val top = if (isFirst) 20.dp else 0.dp
    val bottom = if (isLast) 20.dp else 0.dp
    return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom)
}

@Composable
private fun NothingFound() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Default.SearchOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(40.dp),
        )
        Text(
            text = stringResource(R.string.settings_search_empty),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Text(
            text = stringResource(R.string.settings_search_empty_desc),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** The ones of the index. */
private fun SettingsPlace.icon(): ImageVector = when (this) {
    SettingsPlace.PERMISSIONS -> Icons.Default.Lock
    SettingsPlace.BIKE -> Icons.Default.TwoWheeler
    SettingsPlace.DISPLAY -> Icons.Default.Tv
    SettingsPlace.RIDE_LOG -> Icons.Default.Route
    SettingsPlace.MAINTENANCE -> Icons.Default.Build
    SettingsPlace.AUDIO -> Icons.Default.MusicNote
    SettingsPlace.CALLS -> Icons.AutoMirrored.Filled.Chat
    SettingsPlace.NAVIGATION -> Icons.Default.Directions
    SettingsPlace.SAFETY -> Icons.Default.HealthAndSafety
    SettingsPlace.GARAGE -> Icons.Default.Garage
    SettingsPlace.SETUP -> Icons.Default.Checklist
    SettingsPlace.LOCAL_AI -> Icons.Default.AutoAwesome
    SettingsPlace.ADVANCED -> Icons.Default.Tune
    SettingsPlace.BACKUP -> Icons.Default.SaveAlt
    SettingsPlace.UPDATES -> Icons.Default.SystemUpdate
    SettingsPlace.ABOUT -> Icons.Default.Info
}
