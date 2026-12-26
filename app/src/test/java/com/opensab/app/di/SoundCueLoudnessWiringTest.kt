package com.opensab.app.di

import com.opensab.app.ui.HeldSettings
import com.opensab.domain.audio.CueLoudness
import com.opensab.domain.settings.AppSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SoundCueLoudnessWiringTest {

    @Test
    fun theLoudnessTheRiderChoseGovernsTheNextCue() = runTest {
        val settings = HeldSettings(AppSettings(soundCueLoudness = CueLoudness.SOFT))
        val loudness = AudioModule.provideSoundCueLoudness(settings, backgroundScope)
        runCurrent()
        assertEquals(CueLoudness.SOFT, loudness.value)

        settings.updateSettings { it.copy(soundCueLoudness = CueLoudness.LOUD) }
        runCurrent()
        assertEquals(CueLoudness.LOUD, loudness.value)
    }
}
