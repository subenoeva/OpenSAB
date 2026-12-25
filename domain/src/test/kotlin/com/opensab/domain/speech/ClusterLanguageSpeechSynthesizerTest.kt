package com.opensab.domain.speech

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.Locale

class ClusterLanguageSpeechSynthesizerTest {

    private class Recorder(private val answer: Boolean = true) : SpeechSynthesizer {
        val asked = mutableListOf<Locale?>()
        var stops = 0
        override suspend fun speak(text: String, locale: Locale?, onStart: () -> Unit): Boolean {
            asked += locale
            return answer
        }

        override fun stop() {
            stops++
        }
    }

    @Test
    fun theVoiceSpeaksTheLanguageOfTheWordsAsItIsNow() = runBlocking {
        var chosen: Locale? = null
        val engine = Recorder()
        val voice = ClusterLanguageSpeechSynthesizer(engine) { chosen }

        voice.speak("Phone")
        chosen = Locale.ITALIAN
        voice.speak("Telefono")
        chosen = null
        voice.speak("Phone")

        assertEquals(listOf(null, Locale.ITALIAN, null), engine.asked)
    }

    @Test
    fun aMessageInAnotherAlphabetKeepsItsOwnVoice() = runBlocking {
        val engine = Recorder()
        ClusterLanguageSpeechSynthesizer(engine) { Locale.ITALIAN }.speak("你好", Locale.CHINESE)
        assertEquals(listOf<Locale?>(Locale.CHINESE), engine.asked)
    }

    @Test
    fun whatTheEngineSaysAndIsToldGoesThrough() = runBlocking {
        val engine = Recorder(answer = false)
        val voice = ClusterLanguageSpeechSynthesizer(engine) { null }
        assertFalse(voice.speak("Phone"))
        voice.stop()
        assertEquals(1, engine.stops)
    }
}
