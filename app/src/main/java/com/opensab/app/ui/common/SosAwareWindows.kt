package com.opensab.app.ui.common

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier

/**
 * Whether a crash alert covers the app. A dialog is a window of its own, above anything the app draws,
 * so it has to step aside by itself. That is why the app uses the ones below and not Material's.
 */
val LocalSosShown = compositionLocalOf { false }

/**
 * Material's dialog, gone while there is a crash alert. It comes back as it was, unless it is
 * [destructive]: that one is dismissed, because nobody should find it waiting for a last tap.
 */
@Composable
fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
) {
    if (LocalSosShown.current) {
        if (destructive) LaunchedEffect(Unit) { onDismissRequest() }
        return
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        icon = icon,
        title = title,
        text = text,
    )
}

/** Material's bottom sheet, gone while there is a crash alert. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModalBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalSosShown.current) return
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        content = content,
    )
}

/** Material's date dialog, gone while there is a crash alert. The date is in the caller's picker state. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePickerDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (LocalSosShown.current) return
    androidx.compose.material3.DatePickerDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
        content = content,
    )
}

/** Material's menu, closed for good by a crash alert. */
@Composable
fun DropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val sosShown = LocalSosShown.current
    if (sosShown && expanded) LaunchedEffect(Unit) { onDismissRequest() }
    androidx.compose.material3.DropdownMenu(
        expanded = expanded && !sosShown,
        onDismissRequest = onDismissRequest,
        content = content,
    )
}
