package com.opensab.app.ui.permissions

/** One row of the screen: what the catalogue says it is, and where it stands on this phone. */
data class PermissionRow(
    val entry: PermissionEntry,
    val status: PermissionStatus
)

data class PermissionsUiState(
    val rows: List<PermissionRow> = emptyList()
)

sealed interface PermissionsUiIntent {

    /** Re-reads every row. Sent on ON_RESUME and by each launcher on its way back. */
    data object Refresh : PermissionsUiIntent

    data class Grant(val id: PermissionId) : PermissionsUiIntent

    data object NavigateBack : PermissionsUiIntent
}

sealed interface PermissionsUiEvent {

    /** Opens the system's dialog, or the screen of Android's settings where it is granted. */
    data class Ask(val id: PermissionId) : PermissionsUiEvent

    data object NavigateBack : PermissionsUiEvent
}
