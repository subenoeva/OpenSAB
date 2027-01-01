package com.opensab.app.source.text

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.opensab.app.OpenSabApplication
import com.opensab.app.di.ReceiverEntryPoint
import com.opensab.app.source.speech.crashAlertText
import com.opensab.cluster.safety.CrashPhrase
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import dagger.hilt.android.EntryPointAccessors
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The alert is written with the language of that moment, by a resolver that lives as long as the process. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.TIRAMISU)
class CrashAlertLanguageTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val locales = context.getSystemService(LocaleManager::class.java)
    private val before = locales.applicationLocales

    @After
    fun restore() {
        locales.applicationLocales = before
    }

    @Test
    fun theAlertFollowsTheLanguageOfTheApp() {
        val resolver = ResourceClusterTextResolver(ClusterContext(context, MutableStateFlow(null)))
        val expected = mapOf(
            "es" to "¿Cancelar?",
            "de" to "Abbrechen?",
            "fr" to "Annuler ?",
            "it" to "Annullare?",
            "pt" to "Cancelar?",
            "en" to "Cancel?",
        )
        for ((language, text) in expected) {
            locales.applicationLocales = LocaleList.forLanguageTags(language)
            assertEquals(language, text, resolver.waitFor(text))
        }
    }

    /** With no screen open and nobody asking: the application is told, and the words are read again. */
    @Test
    fun theWordsInMemoryFollowTheLanguageByThemselves() {
        val words = (context as OpenSabApplication).readyClusterText.get()
        for ((language, text) in listOf("es" to "¿Cancelar?", "de" to "Abbrechen?", "en" to "Cancel?")) {
            locales.applicationLocales = LocaleList.forLanguageTags(language)
            assertEquals(language, text, words.waitFor(text))
        }
    }

    /** A language chosen for the motorcycle may have no voice here, and that cannot leave the alert mute. */
    @Test
    fun theAlertIgnoresTheLanguagesOfTheClusterAndTheVoice() = runBlocking {
        val settings = EntryPointAccessors.fromApplication(context, ReceiverEntryPoint::class.java).settingsRepository()
        val saved = settings.getSettings()
        try {
            settings.updateSettings { it.copy(clusterLanguageTag = "it", voiceLanguageTag = "de") }
            val spanish = context.speaking(Locale.forLanguageTag("es"))
            val phrases = listOf(
                CrashPhrase.Started(handlebarHeard = true, isSimulation = false), CrashPhrase.SecondsLeft(10),
                CrashPhrase.Cancelled, CrashPhrase.Sent, CrashPhrase.NotSent,
            )
            locales.applicationLocales = LocaleList.forLanguageTags("es")
            val deadline = SystemClock.uptimeMillis() + 5_000
            while (context.resources.configuration.locales[0].language != "es" && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)

            for (phrase in phrases) assertEquals(spanish.crashAlertText(phrase), context.crashAlertText(phrase))
        } finally {
            settings.updateSettings {
                it.copy(clusterLanguageTag = saved.clusterLanguageTag, voiceLanguageTag = saved.voiceLanguageTag)
            }
        }
    }

    /** The system hands the new configuration to the process a moment later. */
    private fun ClusterTextResolver.waitFor(text: String): String {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (resolve(ClusterToken.CRASH_CANCEL) != text && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        return resolve(ClusterToken.CRASH_CANCEL)
    }
}
