package com.opensab.app.ui.backup

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/** One line of text for the rider; [count] picks the plural. */
sealed interface BackupLine {
    data class Text(@param:StringRes val id: Int, val arg: String? = null) : BackupLine
    data class Count(@param:PluralsRes val id: Int, val count: Int) : BackupLine
}

data class BackupConfirmation(@param:StringRes val title: Int, @param:StringRes val action: Int, val lines: List<BackupLine>) {
    // The lines may name the emergency contact.
    override fun toString(): String = "BackupConfirmation(${lines.size} lines)"
}

data class BackupResult(val failed: Boolean, val lines: List<BackupLine>)

data class BackupUiState(
    val includeSensitive: Boolean = false,
    val busy: Boolean = false,
    val confirmation: BackupConfirmation? = null,
    val result: BackupResult? = null,
)

sealed interface BackupUiIntent {
    data class SetIncludeSensitive(val include: Boolean) : BackupUiIntent
    data class Export(val document: String) : BackupUiIntent
    data class OpenBackup(val document: String) : BackupUiIntent
    data class OpenGpx(val documents: List<String>) : BackupUiIntent
    data object Confirm : BackupUiIntent
    data object Cancel : BackupUiIntent
}
