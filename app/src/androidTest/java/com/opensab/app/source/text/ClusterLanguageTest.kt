package com.opensab.app.source.text

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.opensab.app.R
import com.opensab.app.di.MessageModule
import com.opensab.app.di.SpeechModule
import com.opensab.app.source.nav.ResourceRouteTextResolver
import com.opensab.app.source.speech.HandlebarNames
import com.opensab.app.source.speech.ResourceSpeechTextResolver
import com.opensab.app.source.speech.SpokenLanguage
import com.opensab.app.source.speech.helpString
import com.opensab.cluster.text.ClusterToken
import com.opensab.domain.nav.route.OwnRoute
import com.opensab.domain.nav.route.RouteGuidance
import com.opensab.domain.nav.route.RouteInstructionWriter
import com.opensab.domain.nav.route.RouteStatus
import com.opensab.domain.nav.route.RouteWord
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.ClusterLanguage
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechQuantity
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.domain.weather.WmoCaption
import com.opensab.sab.session.vehicle.VehicleCapabilitiesHolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** The app in one language and the cluster in another, over the real strings. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.TIRAMISU)
class ClusterLanguageTest {

    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val locales = app.getSystemService(LocaleManager::class.java)
    private val before = locales.applicationLocales

    private val language = MutableStateFlow<String?>(null)
    private val cluster = ClusterContext(app, language)
    private val text = ResourceClusterTextResolver(cluster)

    @Before
    fun theAppIsInEnglish() = appIn("en", "Weather")

    @After
    fun restore() {
        locales.applicationLocales = before
    }

    /** The system hands the new configuration to the process a moment later. */
    private fun appIn(tag: String, weather: String) {
        val requested = Locale.forLanguageTag(tag)
        locales.applicationLocales = LocaleList(requested)
        // The text alone cannot distinguish the device default en-US from an explicit en.
        // Wait for the process and its resources before measuring cluster isolation.
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline &&
            (Locale.getDefault() != requested || app.resources.configuration.locales[0] != requested ||
                inTheApp() != weather)
        ) SystemClock.sleep(50)
        assertEquals(requested, Locale.getDefault())
        assertEquals(requested, app.resources.configuration.locales[0])
        assertEquals(weather, inTheApp())
    }

    private fun inTheApp() = app.getString(R.string.cluster_header_weather)

    @Test
    fun theClusterSpeaksEveryLanguageWhileTheAppStaysInItsOwn() {
        val expected = mapOf(
            "en" to "Cancel?", "es" to "¿Cancelar?", "de" to "Abbrechen?",
            "fr" to "Annuler ?", "it" to "Annullare?", "pt" to "Cancelar?",
        )
        assertEquals(ClusterLanguage.TAGS.toSet(), expected.keys)
        val defaultBefore = Locale.getDefault()
        for ((tag, words) in expected) {
            language.value = tag
            assertEquals(tag, words, text.resolve(ClusterToken.CRASH_CANCEL))
            assertEquals("the app", "Weather", inTheApp())
        }
        assertEquals(defaultBefore, Locale.getDefault())
    }

    @Test
    fun untouchedItFollowsTheAppAndChosenItDoesNot() {
        appIn("es", app.speaking(Locale.forLanguageTag("es")).getString(R.string.cluster_header_weather))
        assertEquals("¿Cancelar?", text.resolve(ClusterToken.CRASH_CANCEL))

        language.value = "it"
        assertEquals("Annullare?", text.resolve(ClusterToken.CRASH_CANCEL))
        appIn("en", "Weather")
        assertEquals("Annullare?", text.resolve(ClusterToken.CRASH_CANCEL))

        language.value = null
        assertEquals("Cancel?", text.resolve(ClusterToken.CRASH_CANCEL))
    }

    @Test
    fun everythingThatReachesTheClusterIsInItsLanguage() {
        val italian = app.speaking(Locale.ITALIAN)
        val route = ResourceRouteTextResolver(cluster::current)
        val spoken = MutableStateFlow(SpokenLanguage(Locale.ENGLISH, app.speaking(Locale.ENGLISH)))
        val speech = ResourceSpeechTextResolver(spoken, VehicleCapabilitiesHolder().state)
        val forecast = SpeechRequest(
            SpeechToken.WEATHER_FORECAST_LINE,
            SpeechArg.Quantity(SpeechQuantity.HOURS, 3), SpeechArg.Text("x"), SpeechArg.Quantity(SpeechQuantity.DEGREES, 21),
        )
        val inEnglish = speech.resolve(forecast)

        language.value = "it"
        spoken.value = SpokenLanguage(Locale.ITALIAN, italian)

        assertEquals(italian.getString(R.string.cluster_weather_rain), text.resolve(WmoCaption.RAIN))
        assertEquals(italian.getString(R.string.gpx_route_off), route.resolve(RouteWord.OFF_ROUTE))
        assertEquals("it", route.locale.language)
        val inItalian = speech.resolve(forecast)
        assertEquals("$inEnglish / $inItalian", true, "3 ore" in inItalian && "3 hours" in inEnglish)
        val phone = SpeechRequest(SpeechToken.ROOT_CALL)
        val names = HandlebarNames.of(VehicleCapabilitiesHolder().state.value.fourWayPad).inOrder.map(italian::getString)
        assertEquals(italian.getString(phone.helpString()!!, *names.toTypedArray()), speech.help(phone))
    }

    @Test
    fun theClusterAndTheVoiceSpeakTwoLanguagesAtOnce() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val settings = Settings()
            val voice = SpeechModule.provideVoiceLanguage(app, settings, AndroidAppLanguage(app), scope)
            val speech = ResourceSpeechTextResolver(voice, VehicleCapabilitiesHolder().state)
            val forecast = SpeechRequest(
                SpeechToken.WEATHER_FORECAST_LINE,
                SpeechArg.Quantity(SpeechQuantity.HOURS, 3), SpeechArg.Text("x"), SpeechArg.Quantity(SpeechQuantity.DEGREES, 21),
            )
            val before = speech.now()
            val wordsBefore = before.resolve(forecast)
            val localeBefore = before.locale

            language.value = "it"
            settings.updateSettings { it.copy(clusterLanguageTag = "it", voiceLanguageTag = "de") }
            withTimeout(5_000) { voice.first { it.locale.language == "de" } }

            assertEquals(app.speaking(Locale.ITALIAN).getString(R.string.cluster_weather_rain), text.resolve(WmoCaption.RAIN))
            val now = speech.now()
            assertEquals("de", now.locale?.language)
            assertEquals(now.resolve(forecast), true, "3 Stunden" in now.resolve(forecast))
            assertEquals(wordsBefore, before.resolve(forecast))
            assertEquals(localeBefore, before.locale)
            assertEquals("en", localeBefore?.language)
        } finally {
            scope.cancel()
        }
        Unit
    }

    @Test
    fun theRouteIsPaintedInOneLanguageAndSaidInAnother() {
        val german = app.speaking(Locale.GERMAN)
        val speech = ResourceSpeechTextResolver(MutableStateFlow(SpokenLanguage(Locale.GERMAN, german)), VehicleCapabilitiesHolder().state)
        val writer = RouteInstructionWriter(ResourceRouteTextResolver(cluster::current))
        fun said(arg: SpeechArg) = speech.now().resolve(SpeechRequest(SpeechToken.NAV_MANEUVER, arg))
        language.value = "it"

        val searching = OwnRoute.searching()
        assertEquals(app.speaking(Locale.ITALIAN).getString(R.string.gpx_route_searching), writer.write(searching).title)
        assertEquals(german.getString(R.string.gpx_route_searching), said(SpeechArg.RouteHeadline(searching.route!!.headline)))

        val cue = OwnRoute.guiding(RouteGuidance(RouteStatus.ON_ROUTE, 1_300.0, 0.0, pointName = "Café 100%")).route!!
        assertEquals("1,3 km", said(SpeechArg.RouteHeadline(cue.headline)))
        val detail = said(SpeechArg.RouteDetail(cue.detail))
        assertEquals(detail, true, "Café 100%" in detail)
    }

    @Test
    fun theRepliesItOffersAreInItsLanguageUnlessTheRiderWroteThem() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val settings = Settings()
            val replies = MessageModule.provideQuickReplies(cluster, settings, AndroidAppLanguage(app), scope)
            val messages = MessageModule.provideQuickMessages(cluster, settings, AndroidAppLanguage(app), scope)
            val italian = app.speaking(Locale.ITALIAN).resources
            assertEquals(app.resources.getStringArray(R.array.default_quick_replies).toList(), replies.value)

            settings.updateSettings { it.copy(clusterLanguageTag = "it", quickMessagesEnabled = true) }
            withTimeout(5_000) {
                replies.first { it == italian.getStringArray(R.array.default_quick_replies).toList() }
                messages.first { it == italian.getStringArray(R.array.default_quick_messages).toList() }
            }
            settings.updateSettings { it.copy(quickReplies = listOf("On my way")) }
            withTimeout(5_000) { replies.first { it == listOf("On my way") } }
        } finally {
            scope.cancel()
        }
        Unit
    }

    @Test
    fun theRepliesItOffersFollowTheAppWhileTheClusterDoes() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            val settings = Settings().apply { updateSettings { it.copy(quickMessagesEnabled = true) } }
            val appLanguage = AndroidAppLanguage(app)
            val replies = MessageModule.provideQuickReplies(cluster, settings, appLanguage, scope)
            val messages = MessageModule.provideQuickMessages(cluster, settings, appLanguage, scope)
            val spanish = app.speaking(Locale.forLanguageTag("es")).resources
            val italian = app.speaking(Locale.ITALIAN).resources

            appIn("es", spanish.getString(R.string.cluster_header_weather))
            appLanguage.refresh()
            withTimeout(5_000) {
                replies.first { it == spanish.getStringArray(R.array.default_quick_replies).toList() }
                messages.first { it == spanish.getStringArray(R.array.default_quick_messages).toList() }
            }

            settings.updateSettings { it.copy(clusterLanguageTag = "it") }
            val inItalian = italian.getStringArray(R.array.default_quick_replies).toList()
            withTimeout(5_000) { replies.first { it == inItalian } }
            appIn("en", "Weather")
            appLanguage.refresh()
            delay(200)
            assertEquals(inItalian, replies.value)
            assertEquals(italian.getStringArray(R.array.default_quick_messages).toList(), messages.value)
        } finally {
            scope.cancel()
        }
        Unit
    }

    private class Settings : SettingsRepository {
        override val settingsFlow = MutableStateFlow(AppSettings())
        override suspend fun getSettings() = settingsFlow.value
        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) = settingsFlow.update(transform)
        override suspend fun resetToDefaults() = updateSettings { AppSettings() }
    }
}
