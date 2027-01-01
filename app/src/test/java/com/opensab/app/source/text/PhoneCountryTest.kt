package com.opensab.app.source.text

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class PhoneCountryTest {

    private fun country(vararg tags: String) = phoneCountry(tags.map(Locale::forLanguageTag))

    @Test
    fun onlyTheFirstLanguageOfThePhoneCounts() {
        assertEquals("US", country("en-US", "es-ES"))
        assertEquals("ES", country("es-ES", "en-US"))
        assertEquals("", country())
        assertEquals("", country("en", "es-ES"))
    }
}
