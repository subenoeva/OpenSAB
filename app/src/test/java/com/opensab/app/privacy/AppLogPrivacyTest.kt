package com.opensab.app.privacy

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.opensab.app.logging.FileLoggingTree
import com.opensab.app.logging.TimberLogSink
import com.opensab.app.persistence.DataStoreSettingsRepository
import com.opensab.app.persistence.DataStoreVehicleRepository
import com.opensab.app.persistence.DataStoreWeatherCache
import com.opensab.app.source.weather.JdkHttpGetClient
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.domain.settings.TemperatureUnit
import com.opensab.domain.weather.DefaultWeatherSource
import com.opensab.domain.weather.GeoPosition
import com.opensab.domain.weather.HttpGetClient
import com.opensab.domain.weather.LocationSource
import com.opensab.logging.Log
import com.opensab.logging.LogSink
import com.opensab.sab.session.vehicle.VehicleProfile
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import timber.log.Timber
import java.io.IOException
import java.util.Collections
import kotlin.time.Duration.Companion.minutes

/** What the app writes to the journal the rider may share, with the data that must not be there. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppLogPrivacyTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val lines = Collections.synchronizedList(mutableListOf<String>())
    private val sink = LogSink { _, t, message, args ->
        lines += (if (args.isEmpty()) message.orEmpty() else String.format(message.orEmpty(), *args)) +
            t?.stackTraceToString().orEmpty()
    }
    private val tree = object : Timber.Tree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            lines += message
        }
    }

    @Before
    fun install() {
        Log.install(sink)
        Timber.plant(tree)
    }

    @After
    fun uninstall() {
        Log.uninstall(sink)
        Timber.uproot(tree)
    }

    private fun assertPrivate() {
        assertTrue("nothing was recorded", lines.isNotEmpty())
        val leaks = lines.filter { line -> SECRETS.any { line.contains(it) } }
        assertEquals("personal data in clear", emptyList<String>(), leaks)
    }

    @Test
    fun `corrupt settings are reported without their content`() = runBlocking {
        val store = StoredText("app_settings_v1", """{"safety":{"emergencyContactPhone":"$PHONE"},""")
        DataStoreSettingsRepository(store).getSettings()
        assertPrivate()
    }

    @Test
    fun `a corrupt forecast is reported without its content`() = runBlocking {
        val store = StoredText("weather_last_reading", """{"locationName":"$STREET","latitude":$LATITUDE,""")
        DataStoreWeatherCache(store, nowMillis = { 0L }).load()
        assertPrivate()
    }

    @Test
    fun `saving a motorcycle does not write its address`() = runBlocking {
        DataStoreVehicleRepository(StoredText("x", "y")).saveProfile(MAC, VehicleProfile())
        assertPrivate()
    }

    /** The address of the forecast carries the coordinates of the rider. */
    @Test
    fun `an http failure does not carry the address asked for`() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(503))
            val url = server.url("/v1/forecast?latitude=$LATITUDE").toString()
            val failure = runCatching { JdkHttpGetClient().get(url) }.exceptionOrNull()
            Log.w(failure, "failed")
        }
        assertTrue("the status is what a diagnosis needs, got $lines", lines.any { "503" in it })
        assertPrivate()
    }

    /** The way a release build writes it: facade, Timber, journal. */
    @Test
    fun `a forecast that fails with its address in the cause reaches the journal without it`() = runTest {
        Log.uninstall(sink)
        val journal = mutableListOf<String>()
        val facade = TimberLogSink { true }
        val journalTree = FileLoggingTree { _, _, text -> journal += text }
        Log.install(facade)
        Timber.plant(journalTree)
        try {
            DefaultWeatherSource(
                locationSource = object : LocationSource {
                    override suspend fun currentPosition() = GeoPosition(LATITUDE, LATITUDE, STREET)
                },
                httpClient = object : HttpGetClient {
                    override suspend fun get(url: String): String = throw IOException("failed", IOException("GET $url"))
                },
                cache = DataStoreWeatherCache(StoredText("x", "y"), nowMillis = { 0L }),
                temperatureUnit = flowOf(TemperatureUnit.CELSIUS),
                nowMillis = { testScheduler.currentTime },
                refreshInterval = { 15.minutes }
            ).start(backgroundScope)
            runCurrent()
        } finally {
            Timber.uproot(journalTree)
            Log.uninstall(facade)
        }

        assertTrue("got $journal", journal.any { "Weather request failed" in it && "Caused by: java.io.IOException" in it })
        assertEquals(emptyList<String>(), journal.filter { "43.36" in it || "latitude" in it || "http" in it })
    }

    @Test
    fun `a failed intent is named and not printed`() = runTest {
        val viewModel = mainDispatcherRule.register(FailingViewModel())
        viewModel.sendIntent(SetNotes(PHONE))
        assertTrue("got $lines", lines.any { "SetNotes" in it })
        assertPrivate()
    }

    private data class SetNotes(val notes: String)

    private class FailingViewModel : BaseViewModel<Int, SetNotes, Nothing>(0) {
        override suspend fun handleIntent(intent: SetNotes) = error("the store would not answer")
    }

    private class StoredText(key: String, text: String) : DataStore<Preferences> {
        private val stored = preferencesOf(stringPreferencesKey(key) to text)
        override val data = flowOf(stored)
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences) = transform(stored)
    }

    private companion object {
        const val PHONE = "600123456"
        const val STREET = "Avenida Finisterre"
        const val MAC = "02:00:00:AB:CD:EF"
        const val LATITUDE = 43.36234
        val SECRETS = listOf(PHONE, STREET, MAC, "43.36")
    }
}
