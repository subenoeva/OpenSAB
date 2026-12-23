package com.opensab.app.ui.permissions

import com.opensab.app.ui.base.BaseViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** Everything OpenSAB can ask the phone for, in one list. The setup assistant asks step by step. */
@HiltViewModel
class PermissionsViewModel @Inject constructor(
    private val entries: List<PermissionEntry>,
    private val statusReader: PermissionStatusReader
) : BaseViewModel<PermissionsUiState, PermissionsUiIntent, PermissionsUiEvent>(PermissionsUiState()) {

    init {
        refresh()
    }

    override suspend fun handleIntent(intent: PermissionsUiIntent) {
        when (intent) {
            is PermissionsUiIntent.Refresh -> refresh()
            is PermissionsUiIntent.Grant -> grant(intent.id)
            is PermissionsUiIntent.NavigateBack -> sendEvent(PermissionsUiEvent.NavigateBack)
        }
    }

    /**
     * `statusOf` does not suspend, so this runs from `init` too, before there is a collector, and the
     * first state the screen sees is already true.
     */
    private fun refresh() {
        updateState { copy(rows = entries.map { PermissionRow(it, statusReader.statusOf(it)) }) }
    }

    /**
     * Nothing happens for an `UNSUPPORTED` row. The composable paints it disabled, and this does not
     * take the composable's word for it.
     */
    private fun grant(id: PermissionId) {
        val row = currentState.rows.firstOrNull { it.entry.id == id } ?: return
        if (row.status == PermissionStatus.UNSUPPORTED) return

        when (row.entry.kind) {
            PermissionKind.RUNTIME ->
                sendEvent(PermissionsUiEvent.RequestRuntime(row.entry.permissions))
            PermissionKind.SPECIAL_ACCESS, PermissionKind.SYSTEM_TOGGLE ->
                sendEvent(PermissionsUiEvent.OpenSystemScreen(id))
        }
    }
}
