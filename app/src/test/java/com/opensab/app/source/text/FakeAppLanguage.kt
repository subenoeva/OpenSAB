package com.opensab.app.source.text

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** Follows the phone's locales until one is chosen, and changes everything at once. */
class FakeAppLanguage(
    private val phone: List<Locale> = listOf(Locale.ENGLISH),
    private val isSelectable: Boolean = true,
) : AppLanguage {

    private val current = MutableStateFlow(stateOf(null))
    override val state: StateFlow<AppLanguageState> = current.asStateFlow()

    override fun choose(tag: String?) {
        current.value = stateOf(tag)
    }

    private var outside: AppLanguageState? = null

    /** Chosen in the settings of Android, which the app only learns when it looks. */
    fun changedOutside(tag: String?) {
        outside = stateOf(tag)
    }

    override fun refresh() {
        outside?.let { current.value = it }
        outside = null
    }

    private fun stateOf(tag: String?): AppLanguageState {
        val locales = listOfNotNull(tag?.let(Locale::forLanguageTag)) + phone
        return AppLanguageState(isSelectable, tag, locales, locales.firstOrNull() ?: Locale.ENGLISH)
    }
}
