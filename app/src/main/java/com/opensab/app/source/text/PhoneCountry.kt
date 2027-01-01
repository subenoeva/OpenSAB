package com.opensab.app.source.text

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** Where the phone says it is. The languages chosen in the app have no say in it. */
internal fun phoneCountry(phone: List<Locale>): String = phone.firstOrNull()?.country.orEmpty()

/** The country of [phone], its own languages and never the ones of the app. Android tells nobody when they change. */
class PhoneCountry(private val phone: () -> List<Locale>) {

    private val current = MutableStateFlow(phoneCountry(phone()))
    val state: StateFlow<String> = current.asStateFlow()

    fun refresh() {
        current.value = phoneCountry(phone())
    }
}
