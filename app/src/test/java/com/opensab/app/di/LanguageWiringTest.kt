package com.opensab.app.di

import app.cash.turbine.test
import com.opensab.app.source.text.AppLanguageState
import com.opensab.app.source.text.FakeAppLanguage
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.resolveQuickReplies
import java.util.Locale
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Who hears about a change of language, over the providers of the real graph. */
@OptIn(ExperimentalCoroutinesApi::class)
class LanguageWiringTest {

    @Test
    fun aLanguageTheClusterDoesNotHaveIsTheOneOfTheApp() = runTest {
        val unknown = TextModule.provideClusterLanguage(FakeSettingsRepository(AppSettings(clusterLanguageTag = "ja")), backgroundScope)
        val italian = TextModule.provideClusterLanguage(FakeSettingsRepository(AppSettings(clusterLanguageTag = "it")), backgroundScope)
        runCurrent()

        assertNull(unknown.value)
        assertEquals("it", italian.value)
    }

    @Test
    fun theClusterIsDrawnAgainWithTheAppOnlyWhileItFollowsIt() = runTest {
        val cluster = MutableStateFlow<String?>(null)
        val app = FakeAppLanguage()
        TextModule.provideClusterRedrawLanguage(cluster, app, backgroundScope).test {
            assertEquals("en", awaitItem())
            app.choose("es")
            assertEquals("es", awaitItem())
            cluster.value = "it"
            assertEquals("it", awaitItem())
            app.choose("de")
            runCurrent()
            expectNoEvents()
        }
    }

    @Test
    fun theRegionOfTheAppCounts() = runTest {
        val app = FakeAppLanguage(phone = listOf(Locale.forLanguageTag("es-ES")))
        TextModule.provideClusterRedrawLanguage(MutableStateFlow(null), app, backgroundScope).test {
            assertEquals("es-ES", awaitItem())
            app.choose("es-MX")
            assertEquals("es-MX", awaitItem())
        }
    }

    @Test
    fun aPhoneWithNoLocalesDoesNotBreak() {
        assertEquals("", AppLanguageState(false, null, emptyList(), Locale.ENGLISH).effective)
    }

    @Test
    fun theRepliesOfTheAppAreReadAgainWithoutSavingAnySetting() = runTest {
        val settings = FakeSettingsRepository()
        val app = FakeAppLanguage()
        readAgainWithTheApp(settings.settingsFlow, app.state) {
            resolveQuickReplies(it.quickReplies, listOf(app.state.value.effective))
        }.test {
            assertEquals(listOf("en"), awaitItem())
            app.choose("es")
            assertEquals(listOf("es"), awaitItem())
        }
        assertEquals(0, settings.updateCount)
    }

    @Test
    fun theRepliesTheRiderWroteAreNeverTranslated() = runTest {
        val app = FakeAppLanguage()
        readAgainWithTheApp(FakeSettingsRepository(AppSettings(quickReplies = listOf("Voy"))).settingsFlow, app.state) {
            resolveQuickReplies(it.quickReplies, listOf(app.state.value.effective))
        }.test {
            assertEquals(listOf("Voy"), awaitItem())
            app.choose("de")
            runCurrent()
            expectNoEvents()
        }
    }
}
