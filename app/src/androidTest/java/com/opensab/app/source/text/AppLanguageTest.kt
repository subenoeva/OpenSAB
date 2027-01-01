package com.opensab.app.source.text

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

/** The language of the app over the one Android keeps for it. */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.TIRAMISU)
class AppLanguageTest {

    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val locales = app.getSystemService(LocaleManager::class.java)
    private val before = locales.applicationLocales
    private val language = AndroidAppLanguage(app)

    @After
    fun restore() {
        locales.applicationLocales = before
    }

    /** The system hands the new configuration to the process a moment later. */
    private fun waitFor(tag: String) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline &&
            (Locale.getDefault().toLanguageTag() != tag || app.resources.configuration.locales[0].toLanguageTag() != tag)
        ) SystemClock.sleep(50)
        assertEquals(tag, Locale.getDefault().toLanguageTag())
        assertEquals(tag, app.resources.configuration.locales[0].toLanguageTag())
    }

    @Test
    fun choosingAndGoingBackToTheSystem() {
        assertTrue(language.state.value.isSelectable)

        language.choose("it")
        assertEquals("it", locales.applicationLocales.toLanguageTags())
        assertEquals("it", language.state.value.chosen)
        waitFor("it")
        language.refresh()
        val italian = language.state.value
        assertEquals("it", italian.chosen)
        assertEquals("it", italian.locales.first().language)
        assertEquals("it", italian.spoken.language)

        language.choose(null)
        assertTrue(locales.applicationLocales.isEmpty)
        assertNull(language.state.value.chosen)
    }

    @Test
    fun aChangeMadeInTheSettingsOfAndroidIsRead() {
        locales.applicationLocales = LocaleList.forLanguageTags("pt-BR")
        waitFor("pt-BR")
        language.refresh()
        assertEquals("pt-BR", language.state.value.chosen)
    }
}
