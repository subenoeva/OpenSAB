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
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import kotlinx.coroutines.flow.MutableStateFlow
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

    /** The system hands the new configuration to the process a moment later. */
    private fun ClusterTextResolver.waitFor(text: String): String {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (resolve(ClusterToken.CRASH_CANCEL) != text && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50)
        return resolve(ClusterToken.CRASH_CANCEL)
    }
}
