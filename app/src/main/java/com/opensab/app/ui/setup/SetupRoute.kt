package com.opensab.app.ui.setup

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.opensab.app.R
import com.opensab.app.ui.common.ObserveAsEvents
import com.opensab.app.ui.common.OpenSabCard
import com.opensab.app.ui.permissions.rememberPermissionsRequest

/** The setup assistant with Android behind it: its dialogs, its screens and what they answered. */
@Composable
internal fun SetupRoute(viewModel: SetupViewModel, onLeave: () -> Unit, onNavigateToPermissions: () -> Unit) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val ask = rememberPermissionsRequest { viewModel.sendIntent(SetupUiIntent.Answered) }

    LaunchedEffect(viewModel) { viewModel.sendIntent(SetupUiIntent.Open) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.sendIntent(SetupUiIntent.Refresh) }
    ObserveAsEvents(viewModel.uiEvents) { event ->
        when (event) {
            is SetupUiEvent.Ask -> ask(event.ids)
            SetupUiEvent.NavigateToPermissions -> onNavigateToPermissions()
            SetupUiEvent.Leave -> onLeave()
        }
    }

    val assistant = state.assistant
    BackHandler { if (assistant != null) viewModel.sendIntent(SetupUiIntent.Back(assistant.page)) }
    if (assistant != null) SetupScreen(assistant, state.players, viewModel::sendIntent)
}

/** The way back to an assistant that the motorcycle put aside, or that never found a moment to come up. */
@Composable
internal fun SetupCard(isHalfway: Boolean, onOpen: () -> Unit) {
    OpenSabCard(onClick = onOpen) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.setup_card_title), style = MaterialTheme.typography.titleSmall)
            Text(
                text = stringResource(if (isHalfway) R.string.setup_resume else R.string.setup_card_start),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
