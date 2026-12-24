package com.opensab.app.ui.settings

import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class SosContactEditorTest {

    /**
     * Takes [writeMillis] to save, and [echoMillis] more to tell whoever was already listening, each value on
     * its own. As the real one, it gives the last thing saved to whoever starts to listen.
     */
    private class SlowSettings(var writeMillis: (Int) -> Long, var echoMillis: Long, start: SosContact) : SettingsRepository {
        /** Of the writes of the editor, which are the ones that try again. */
        val failedAt = mutableListOf<Long>()
        var clock: () -> Long = { 0 }
        var failure: () -> Exception = { IOException("Disk full") }
        var failedReads = 0
        private val saved = MutableStateFlow(settingsOf(start))
        private val history = mutableListOf(saved.value)
        private val turn = Mutex()
        var writes = 0
        var failures = 0
        val onDisk get() = saved.value.safety.contact()

        override val settingsFlow: Flow<AppSettings> = flow {
            if (failedReads > 0) {
                failedReads--
                throw IOException("Unreadable")
            }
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
                failedAt += clock()
                throw failure()
            }
            history += transform(saved.value)
            saved.value = history.last()
        }

        override suspend fun resetToDefaults() = updateSettings { AppSettings() }
    }

    private val old = SosContact("Ana", "111")

    private fun TestScope.rig(echoMillis: Long = 700, start: SosContact = old, writeMillis: (Int) -> Long = { 300 }): Pair<SlowSettings, SosContactEditor> {
        val settings = SlowSettings(writeMillis, echoMillis, start)
        settings.clock = { testScheduler.currentTime }
        return (settings to SosContactEditor(settings, backgroundScope)).also { runCurrent() }
    }

    private fun SosContactEditor.phone(text: String) = editPhone(text)

    /** As a backup does: what was typed before is dropped from inside its write. */
    private fun TestScope.restore(settings: SlowSettings, contact: SosContact, editor: SosContactEditor?) = backgroundScope.launch {
        settings.updateSettings {
            editor?.discard()
            it.copy(safety = it.safety.copy(emergencyContactName = contact.name, emergencyContactPhone = contact.phone, countdownSeconds = 60))
        }
    }

    private val restored = SosContact("Cruz", "222")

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
        assertEquals("each save takes the last of it", 1, settings.writes)
    }

    @Test
    fun `should not lose the name to the phone`() = runTest {
        val (settings, editor) = rig()
        editor.editName("Eva")
        editor.phone("222")
        advanceTimeBy(2_000)
        assertEquals(SosContact("Eva", "222"), settings.onDisk)
        assertEquals(SosContact("Eva", "222"), editor.contact.value)
    }

    /** The name on its way must not take back the number of a backup. */
    @Test
    fun `should leave alone the field that was not typed in, restored during a retry`() = runTest {
        val (settings, editor) = rig { 10 }
        settings.failures = 1
        editor.editName("Eva")
        advanceTimeBy(20)
        restore(settings, restored, editor = null)
        advanceTimeBy(5_000)
        assertEquals(SosContact("Eva", "222"), settings.onDisk)
        assertEquals(SosContact("Eva", "222"), editor.contact.value)
        assertEquals(60, settings.getSettings().safety.countdownSeconds)
    }

    @Test
    fun `should leave alone the field that was not typed in, restored and not told yet`() = runTest {
        for (typesName in listOf(true, false)) {
            val (settings, editor) = rig(echoMillis = 700) { 10 }
            restore(settings, restored, editor)
            advanceTimeBy(100)
            assertEquals("the restore has not been told yet", old, editor.contact.value)
            if (typesName) editor.editName("Eva") else editor.phone("333")
            advanceTimeBy(5_000)
            val expected = if (typesName) SosContact("Eva", "222") else SosContact("Cruz", "333")
            assertEquals(expected, settings.onDisk)
            assertEquals(expected, editor.contact.value)
        }
    }

    @Test
    fun `should give way to a contact restored after typing, and win over one restored before`() = runTest {
        val (settings, editor) = rig { 10 }
        settings.failures = 3
        editor.editName("Eva")
        editor.phone("333")
        advanceTimeBy(8_000)
        settings.failures = 1
        editor.phone("3334")
        advanceTimeBy(50)
        assertTrue(editor.contact.value!!.isPhoneLate)
        restore(settings, restored, editor)
        advanceTimeBy(60_000)
        assertEquals(restored, settings.onDisk)
        assertEquals(restored, editor.contact.value)

        editor.phone("444")
        advanceTimeBy(5_000)
        assertEquals(SosContact("Cruz", "444"), settings.onDisk)
    }

    /** The same number as before is told apart from no restore at all. */
    @Test
    fun `should give way to a save that was already waiting for the restore, back to the same number too`() = runTest {
        val (settings, editor) = rig { 300 }
        editor.phone("333")
        restore(settings, old, editor)
        advanceTimeBy(5_000)
        assertEquals(old, settings.onDisk)

        restore(settings, old, editor)
        runCurrent()
        editor.phone("444")
        advanceTimeBy(5_000)
        assertEquals("typed while it was being restored", old, settings.onDisk)
        assertEquals(old, editor.contact.value)
    }

    @Test
    fun `should tell that a number is not saved yet, when it fails and when it takes over a second`() = runTest {
        val (settings, editor) = rig { 10 }
        settings.failures = 2
        editor.phone("333")
        assertFalse(editor.contact.value!!.isPhoneLate)
        advanceTimeBy(20)
        assertEquals(SosContact("Ana", "333", isPhoneLate = true), editor.contact.value)
        advanceTimeBy(5_000)
        assertEquals("333", settings.onDisk.phone)
        assertEquals(SosContact("Ana", "333"), editor.contact.value)

        settings.writeMillis = { 1_500 }
        editor.editName("Eva")
        advanceTimeBy(999)
        assertFalse(editor.contact.value!!.isNameLate)
        advanceTimeBy(2)
        assertEquals(SosContact("Eva", "333", isNameLate = true), editor.contact.value)
        advanceTimeBy(500)
        assertEquals(SosContact("Eva", "333"), editor.contact.value)
    }

    @Test
    fun `should not tell it of saves that are quick, however long the typing lasts`() = runTest {
        val (_, editor) = rig { 20 }
        for (length in 1..60) {
            editor.phone("6".repeat(length))
            repeat(10) {
                advanceTimeBy(10)
                runCurrent()
                assertFalse(editor.contact.value!!.isPhoneLate)
            }
        }
    }

    @Test
    fun `should try for ever, each time later up to half a minute, and at once with more typed`() = runTest {
        val (settings, editor) = rig { 0 }
        settings.failures = Int.MAX_VALUE
        editor.phone("333")
        advanceTimeBy(3_600_000)
        val waits = settings.failedAt.zipWithNext { a, b -> b - a }
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L), waits.take(5))
        assertEquals(setOf(30_000L), waits.drop(5).toSet())
        assertTrue(waits.size > 100)

        settings.failures = 0
        editor.phone("3334")
        runCurrent()
        assertEquals("3334", settings.onDisk.phone)
    }

    @Test
    fun `should go on after a write that was cancelled alone`() = runTest {
        val (settings, editor) = rig { 0 }
        settings.failures = 1
        settings.failure = { CancellationException("Only the write") }
        editor.phone("333")
        runCurrent()
        assertTrue(editor.contact.value!!.isPhoneLate)
        advanceTimeBy(1_500)
        assertEquals("333", settings.onDisk.phone)
        editor.phone("444")
        runCurrent()
        assertEquals("444", settings.onDisk.phone)
    }

    @Test
    fun `should read again what could not be read at first`() = runTest {
        val settings = SlowSettings({ 0 }, 0, old).apply { failedReads = 4 }
        val editor = SosContactEditor(settings, backgroundScope)
        advanceTimeBy(14_000)
        assertNull(editor.contact.value)
        advanceTimeBy(2_000)
        assertEquals(old, editor.contact.value)
        editor.phone("333")
        advanceTimeBy(1_000)
        assertEquals("333", settings.onDisk.phone)
    }

    /** The settings back to their defaults, or any other write. */
    @Test
    fun `should show what changes elsewhere, back to an earlier number too`() = runTest {
        val (settings, editor) = rig()
        editor.phone("222")
        advanceTimeBy(5_000)
        restore(settings, old, editor = null)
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
