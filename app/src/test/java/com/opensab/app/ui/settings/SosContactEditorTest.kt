package com.opensab.app.ui.settings

import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SosContactEditorTest {

    /**
     * Takes [writeMillis] to save, and [echoMillis] more to tell whoever was already listening, each value on
     * its own. As the real one, it gives the last thing saved to whoever starts to listen.
     */
    private class SlowSettings(var writeMillis: (Int) -> Long, var echoMillis: Long, start: SosContact) : SettingsRepository {
        private val saved = MutableStateFlow(settingsOf(start))
        private val history = mutableListOf(saved.value)
        private val turn = Mutex()
        var writes = 0
        var failures = 0
        val onDisk get() = saved.value.safety.contact()

        override val settingsFlow: Flow<AppSettings> = flow {
            var next = history.size
            emit(history.last())
            while (true) {
                saved.collect {
                    while (next < history.size) {
                        delay(echoMillis)
                        emit(history[next++])
                    }
                }
            }
        }

        override suspend fun getSettings(): AppSettings = saved.value

        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) = turn.withLock {
            delay(writeMillis(writes++))
            if (failures > 0) {
                failures--
                throw IOException("Disk full")
            }
            history += transform(saved.value)
            saved.value = history.last()
        }

        override suspend fun resetToDefaults() = updateSettings { AppSettings() }
    }

    private val old = SosContact("Ana", "111")

    private fun TestScope.rig(echoMillis: Long = 700, start: SosContact = old, writeMillis: (Int) -> Long = { 300 }): Pair<SlowSettings, SosContactEditor> {
        val settings = SlowSettings(writeMillis, echoMillis, start)
        return (settings to SosContactEditor(settings, backgroundScope)).also { runCurrent() }
    }

    private fun SosContactEditor.phone(text: String) = edit { it.copy(phone = text) }

    /** As a field does: each key adds to what is on screen, which is what this shows at that moment. */
    @Test
    fun `should keep every digit however slow and uneven the saving is`() = runTest {
        for (echo in listOf(0L, 40L, 700L, 5_000L)) for (pause in listOf(0L, 7L, 90L, 400L, 1_100L)) {
            val (settings, editor) = rig(echo) { write -> if (write % 2 == 0) 900 else 5 }
            val number = "600000000123456789"
            editor.phone("")
            for (length in 1..number.length) {
                val shown = editor.contact.value!!.phone
                assertEquals("echo $echo, pause $pause", number.take(length - 1), shown)
                editor.phone(shown + number[length - 1])
                advanceTimeBy(pause)
                runCurrent()
            }
            repeat(200) {
                advanceTimeBy(100)
                runCurrent()
                assertEquals("echo $echo, pause $pause", number, editor.contact.value!!.phone)
            }
            assertEquals(SosContact("Ana", number), settings.onDisk)
        }
    }

    @Test
    fun `should save the last of it and skip what was typed over`() = runTest {
        val (settings, editor) = rig()
        editor.phone("6")
        runCurrent()
        for (length in 2..500) editor.phone("6".repeat(length))
        advanceTimeBy(700)
        runCurrent()
        assertEquals(500, settings.onDisk.phone.length)
        assertEquals("one for the first and one for the last", 2, settings.writes)
    }

    @Test
    fun `should not lose the name to the phone`() = runTest {
        val (settings, editor) = rig()
        editor.edit { it.copy(name = "Eva") }
        editor.phone("222")
        advanceTimeBy(2_000)
        assertEquals(SosContact("Eva", "222"), settings.onDisk)
        assertEquals(SosContact("Eva", "222"), editor.contact.value)
    }

    @Test
    fun `should try again what could not be saved, and meanwhile show it`() = runTest {
        val (settings, editor) = rig()
        settings.failures = 3
        editor.phone("222")
        advanceTimeBy(5_000)
        assertEquals(old, settings.onDisk)
        assertEquals("222", editor.contact.value!!.phone)
        advanceTimeBy(10_000)
        assertEquals("222", settings.onDisk.phone)
    }

    /** A restored backup, or the settings back to their defaults. */
    @Test
    fun `should show what changes elsewhere, back to an earlier number too`() = runTest {
        val (settings, editor) = rig()
        editor.phone("222")
        advanceTimeBy(5_000)
        backgroundScope.launch { settings.updateSettings { settingsOf(old) } }
        advanceTimeBy(5_000)
        assertEquals(old, editor.contact.value)
    }

    @Test
    fun `should edit nothing before knowing what there is`() = runTest {
        val settings = SlowSettings({ 0 }, 0, old)
        val editor = SosContactEditor(settings, backgroundScope)
        assertNull(editor.contact.value)
        editor.phone("222")
        advanceTimeBy(1_000)
        assertEquals(old, editor.contact.value)
        assertEquals(old, settings.onDisk)
    }

    @Test
    fun `should not say who it is`() {
        assertFalse(listOf("Ana", "111").any { it in old.toString() })
    }

    private companion object {
        fun settingsOf(contact: SosContact) =
            AppSettings(safety = CrashAlertSettings(emergencyContactName = contact.name, emergencyContactPhone = contact.phone))
    }
}
