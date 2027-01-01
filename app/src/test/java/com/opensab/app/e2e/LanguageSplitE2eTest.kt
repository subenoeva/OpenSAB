package com.opensab.app.e2e

import com.opensab.app.di.WeatherModule
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.domain.nav.route.GpxReadResult
import com.opensab.domain.nav.route.RouteTextResolver
import com.opensab.domain.nav.route.RouteWord
import com.opensab.domain.ride.Fix
import com.opensab.domain.weather.GeoPosition
import com.opensab.domain.weather.HttpGetClient
import com.opensab.domain.weather.LocationSource
import com.opensab.domain.weather.WeatherCache
import com.opensab.domain.weather.WeatherInfo
import com.opensab.domain.weather.WeatherSource
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.CommandId
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app, the cluster and the voice, each in its language, from the setting to the wire. */
@OptIn(ExperimentalCoroutinesApi::class)
class LanguageSplitE2eTest {

    private suspend fun TestScope.ride(harness: SessionHarness) {
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()
    }

    private val SessionHarness.bases get() = btu.baseFrames().size
    private fun SessionHarness.paints(words: String) = btu.baseFrames().last().payload.containsUtf8(words)

    @Test
    fun `the page follows the app when the cluster does`() = runTest {
        lateinit var harness: SessionHarness
        harness = SessionHarness(
            backgroundScope,
            clusterResolver = ClusterTextResolver { token ->
                if (token != ClusterToken.HEADER_WEATHER) token.name
                else if (harness.appLanguage.state.value.effective == "es") "Tiempo" else "Weather"
            },
        )
        ride(harness)
        assertTrue(harness.paints("Weather"))
        val before = harness.bases

        harness.appLanguage.choose("es")
        runCurrent()

        assertEquals(before + 1, harness.bases)
        assertTrue(harness.paints("Tiempo"))
    }

    @Test
    fun `a cluster with its own language does not hear about the app`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.settings.set { it.copy(clusterLanguageTag = "it") }
        ride(harness)
        val before = harness.bases

        harness.appLanguage.choose("es")
        runCurrent()

        assertEquals(before, harness.bases)
    }

    /** What a forecast server answers, and what it was asked. */
    private class Forecasts : HttpGetClient {
        val urls = mutableListOf<String>()
        override suspend fun get(url: String): String {
            urls += url
            return """{"current_units":{"temperature_2m":"°F"},"current":{"temperature_2m":70.0,"weather_code":2}}"""
        }
    }

    private class MemoryWeatherCache : WeatherCache {
        private var stored: WeatherInfo? = null
        override suspend fun load() = stored
        override suspend fun lastPosition(): GeoPosition? = null
        override suspend fun save(info: WeatherInfo) {
            stored = info
        }
    }

    @Test
    fun `choosing a language for the app asks for no forecast and writes nothing`() = runTest {
        val before = Locale.getDefault()
        Locale.setDefault(Locale.US)
        try {
            val http = Forecasts()
            lateinit var source: WeatherSource
            val harness = SessionHarness(
                backgroundScope,
                phoneLocales = listOf("en-US", "es-ES").map(Locale::forLanguageTag),
                weatherSource = { settings, country ->
                    val here = object : LocationSource {
                        override suspend fun currentPosition() = GeoPosition(40.4, -3.7, "Madrid")
                    }
                    WeatherModule.provideWeatherSource(here, http, MemoryWeatherCache(), settings, country).also { source = it }
                },
            )
            harness.settings.set { it.copy(clusterLanguageTag = "pt") }
            ride(harness)
            harness.btu.press(FunctionId.SELECT)
            runCurrent()
            assertEquals("WeatherPage", harness.engine.stack.peek()?.name)
            assertTrue(http.urls.single(), "temperature_unit=fahrenheit" in http.urls.single())
            assertEquals("°F", source.currentWeather.value?.temperatureUnit)
            val frames = harness.bases

            for (tag in listOf("es", "en")) {
                harness.appLanguage.choose(tag)
                Locale.setDefault(Locale.forLanguageTag(tag))
                harness.phoneCountry.refresh()
                harness.settings.updateSettings { it.copy(verboseLogging = tag == "es") }
                runCurrent()

                assertEquals(tag, 1, http.urls.size)
                assertEquals(tag, frames, harness.bases)
                assertEquals(tag, "°F", source.currentWeather.value?.temperatureUnit)
            }
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test
    fun `the cluster is read in one language and heard in another`() = runTest {
        lateinit var harness: SessionHarness
        harness = SessionHarness(
            backgroundScope,
            clusterResolver = ClusterTextResolver { token ->
                if (token == ClusterToken.HEADER_NAVIGATION && harness.clusterLanguage.value == "it") "Navigazione" else token.name
            },
        )
        harness.settings.set { it.copy(clusterLanguageTag = "it", voiceLanguageTag = "en") }
        ride(harness)

        harness.btu.press(FunctionId.NEXT)
        runCurrent()

        assertTrue(harness.paints("Navigazione"))
        assertEquals(Locale.ENGLISH, harness.spoken.utterances.last().locale)
    }

    @Test
    fun `another voice writes nothing on the cluster`() = runTest {
        val harness = SessionHarness(backgroundScope)
        ride(harness)
        val before = harness.bases

        harness.settings.updateSettings { it.copy(voiceLanguageTag = "de") }
        runCurrent()
        assertEquals(before, harness.bases)

        harness.btu.press(FunctionId.NEXT)
        runCurrent()
        assertEquals(Locale.GERMAN, harness.spoken.utterances.last().locale)
    }

    private val gpx = "<gpx><trk><trkseg>" +
        (0..40).joinToString("") { "<trkpt lat=\"${42.5 + it * 0.001}\" lon=\"-8.8\"/>" } + "</trkseg></trk></gpx>"

    private val SessionHarness.strips get() = btu.frames.filter { it.commandId == CommandId.POP_UP.value }

    private suspend fun TestScope.press(harness: SessionHarness, vararg keys: FunctionId) = keys.forEach {
        harness.btu.press(it)
        runCurrent()
    }

    private suspend fun TestScope.rideWithRoute(harness: SessionHarness) {
        assertTrue(harness.routeNavigator.load(gpx.byteInputStream()) is GpxReadResult.Success)
        ride(harness)
    }

    @Test
    fun `another voice writes nothing while the route looks for the GPS`() = runTest {
        val harness = SessionHarness(backgroundScope)
        rideWithRoute(harness)
        press(harness, FunctionId.NEXT, FunctionId.SELECT)
        assertEquals("NavigationPage", harness.engine.stack.peek()?.name)
        val bases = harness.bases
        val strips = harness.strips.size

        harness.settings.updateSettings { it.copy(voiceLanguageTag = "de") }
        runCurrent()
        assertEquals(bases, harness.bases)
        assertEquals(strips, harness.strips.size)

        press(harness, FunctionId.SELECT)
        assertEquals("NAV_MANEUVER[SEARCHING_GPS]" to Locale.GERMAN, harness.spoken.utterances.last().let { it.text to it.locale })
    }

    @Test
    fun `another voice leaves the strip alone`() = runTest {
        val harness = SessionHarness(backgroundScope)
        rideWithRoute(harness)
        harness.ridePositions.emit(Fix(1_000L, 42.5, -8.8, horizontalAccuracyMeters = 4.0))
        runCurrent()
        val strips = harness.strips.size
        assertTrue(harness.strips.last().payload.containsAscii("km - NORTH"))

        harness.settings.updateSettings { it.copy(voiceLanguageTag = "de") }
        runCurrent()

        assertEquals(strips, harness.strips.size)
    }

    @Test
    fun `the page, the menu and the strip change language without another position`() = runTest {
        lateinit var harness: SessionHarness
        harness = SessionHarness(
            backgroundScope,
            routeWords = object : RouteTextResolver {
                override val locale = Locale.ENGLISH
                override fun resolve(word: RouteWord) = if (harness.clusterLanguage.value == "it") "Ricerca" else "Searching"
            },
        )
        rideWithRoute(harness)
        press(harness, FunctionId.NEXT, FunctionId.SELECT)
        assertTrue(harness.paints("Searching"))

        harness.settings.updateSettings { it.copy(clusterLanguageTag = "it") }
        runCurrent()
        assertTrue("the page", harness.paints("Ricerca"))

        press(harness, FunctionId.BACK)
        for ((language, words) in listOf("it" to "Ricerca", null to "Searching")) {
            harness.settings.updateSettings { it.copy(clusterLanguageTag = language) }
            runCurrent()
            assertTrue("the menu, $words", harness.paints(words))
            assertTrue("the strip, $words", harness.strips.last().payload.containsAscii(words))
        }
    }
}
