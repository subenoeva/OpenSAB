package com.opensab.app.di

import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
}
