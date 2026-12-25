package com.opensab.app.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.StateFlow

/**
 * The text of a field that changes something as it is typed, with no Save button.
 *
 * What is typed must never be drawn from something that takes its time to come back, as a saved setting
 * does: by then there is more typed, and it would be lost. So [owner] has to know of each change before
 * `onValueChange` returns, on the main thread. Then what this reads from it is never older than what is on
 * screen, and what changes from elsewhere is still shown.
 */
@Composable
internal fun <T> rememberFieldText(owner: StateFlow<T>, text: (T) -> String): MutableState<String> {
    val shown = remember(owner) { mutableStateOf(text(owner.value)) }
    LaunchedEffect(owner) { owner.collect { shown.value = text(it) } }
    return shown
}
