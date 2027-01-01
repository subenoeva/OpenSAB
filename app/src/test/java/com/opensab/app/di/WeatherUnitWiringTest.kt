package com.opensab.app.di

import app.cash.turbine.test
import com.opensab.app.source.text.FakeAppLanguage
import com.opensab.app.source.text.PhoneCountry
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.TemperatureUnit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** The unit of whoever never chose one: where the phone is, and no language has a say in it. */
@OptIn(ExperimentalCoroutinesApi::class)
class WeatherUnitWiringTest {

    private val american = Locale.forLanguageTag("en-US")
    private val spanish = Locale.forLanguageTag("es-ES")

    @Test
    fun whoeverNeverChoseAUnitGetsTheOneOfThePhone() = runTest {
        suspend fun unitOf(stored: String) =
            temperatureUnit(flowOf(Json.decodeFromString(AppSettings.serializer(), stored)), flowOf("US")).first()

        assertEquals(TemperatureUnit.FAHRENHEIT, unitOf("""{"autoConnect":false}"""))
        assertEquals(TemperatureUnit.CELSIUS, unitOf("""{"temperatureUnit":"CELSIUS"}"""))
    }

    @Test
    fun noLanguageChangesTheUnit() = runTest {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.US)
            val phone = listOf(american, spanish)
            val settings = FakeSettingsRepository()
            val app = FakeAppLanguage(phone)
            val country = PhoneCountry { phone }
            temperatureUnit(settings.settingsFlow, country.state).test {
                assertEquals(TemperatureUnit.FAHRENHEIT, awaitItem())
                for (tag in listOf("es", "en", null)) {
                    app.choose(tag)
                    Locale.setDefault(app.state.value.spoken)
                    country.refresh()
                    settings.updateSettings { it.copy(autoConnect = !it.autoConnect) }
                    runCurrent()
                    expectNoEvents()
                }
            }
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun anotherMainRegionOfThePhoneChangesItOnceWithoutSaving() = runTest {
        var phone = listOf(american)
        val settings = FakeSettingsRepository()
        val country = PhoneCountry { phone }
        temperatureUnit(settings.settingsFlow, country.state).test {
            assertEquals(TemperatureUnit.FAHRENHEIT, awaitItem())
            phone = listOf(spanish)
            repeat(2) { country.refresh() }
            assertEquals(TemperatureUnit.CELSIUS, awaitItem())
            runCurrent()
            expectNoEvents()
        }
        assertEquals(0, settings.updateCount)
    }
}
