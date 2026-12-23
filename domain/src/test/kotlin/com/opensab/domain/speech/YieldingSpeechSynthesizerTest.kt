package com.opensab.domain.speech

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class YieldingSpeechSynthesizerTest {

    private val said = mutableListOf<String>()
    private var taken = false
    private val voice = YieldingSpeechSynthesizer(
        object : SpeechSynthesizer {
            override suspend fun speak(text: String, locale: Locale?, onStart: () -> Unit) = said.add(text)
            override fun stop() = Unit
        }
    ) { taken }

    @Test
    fun aPageSaysNothingWhileTheVoiceIsTakenAndSpeaksAgainAfter() = runTest {
        assertTrue(voice.speak("before"))
        taken = true
        assertFalse(voice.speak("meanwhile"))
        taken = false
        assertTrue(voice.speak("after"))
        assertEquals(listOf("before", "after"), said)
    }
}
