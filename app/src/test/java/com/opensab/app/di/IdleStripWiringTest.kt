package com.opensab.app.di

import com.opensab.cluster.strip.IdleStripChoices
import com.opensab.cluster.strip.StripChoice
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.HoldDownAction
import com.opensab.domain.settings.InboundMessageMode.IGNORE
import com.opensab.domain.settings.InboundMessageMode.PROMPT
import com.opensab.domain.settings.MessagePreviewMode
import com.opensab.domain.settings.MessagePreviewMode.OFF
import com.opensab.domain.settings.MessagePreviewMode.SENDER
import com.opensab.domain.settings.MessagePreviewMode.SENDER_AND_TEXT
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** From the rider's settings to what the strips read, which counts the changes of each one. */
@OptIn(ExperimentalCoroutinesApi::class)
class IdleStripWiringTest {

    private val allOn = AppSettings(
        inboundMessageMode = IGNORE,
        messagePreviewMode = SENDER_AND_TEXT,
        nowPlayingStrip = true,
        rideSummaryStrip = true
    )
    private val settings = FakeSettingsRepository(allOn)

    private fun TestScope.choices(repository: SettingsRepository = settings) =
        OrchestratorModule.provideIdleStripChoices(repository, backgroundScope)

    private fun TestScope.write(transform: (AppSettings) -> AppSettings) {
        settings.set(transform)
        runCurrent()
    }

    @Test
    fun nothingIsOnUntilTheSettingsAreRead() = runTest {
        val unread = object : SettingsRepository by settings {
            override val settingsFlow: Flow<AppSettings> = MutableSharedFlow()
        }
        val choices = choices(unread)
        runCurrent()
        assertEquals(IdleStripChoices(), choices.value)
    }

    @Test
    fun aMessageWithAPageHasNoPreview() = runTest {
        val choices = choices()
        runCurrent()
        assertEquals(
            listOf(SENDER_AND_TEXT, true, true),
            choices.value.run { listOf(message.value, nowPlaying.value, rideSummary.value) }
        )
        write { it.copy(inboundMessageMode = PROMPT) }
        assertEquals(
            listOf(OFF, true, true),
            choices.value.run { listOf(message.value, nowPlaying.value, rideSummary.value) }
        )
    }

    @Test
    fun turningItOffAndOnIsAnotherVersion() = runTest {
        val choices = choices()
        runCurrent()

        fun <T> assertCounted(read: (IdleStripChoices) -> StripChoice<T>, off: (AppSettings) -> AppSettings) {
            val before = choices.value
            write(off)
            write { allOn }
            assertEquals(read(before).value, read(choices.value).value)
            assertEquals(read(before).version + 2, read(choices.value).version)
            val others = listOf(before, choices.value)
                .map { listOf(it.message, it.nowPlaying, it.rideSummary) - read(it) }
            assertEquals("and the others are as they were", others[0], others[1])
        }
        assertCounted({ it.message }) { it.copy(messagePreviewMode = OFF) }
        assertCounted({ it.nowPlaying }) { it.copy(nowPlayingStrip = false) }
        assertCounted({ it.rideSummary }) { it.copy(rideSummaryStrip = false) }
        assertCounted({ it.message }) { it.copy(inboundMessageMode = PROMPT) }

        val seen = mutableListOf<IdleStripChoices>()
        backgroundScope.launch { choices.collect { seen += it } }
        runCurrent()
        write { it.copy(holdDownAction = HoldDownAction.entries.first { action -> action != it.holdDownAction }) }
        assertEquals("another setting is none of theirs", 1, seen.size)
    }

    /** What is written and undone before the settings are read again leaves no trace. */
    @Test
    fun aChangeNobodySawIsNoChange() = runTest {
        val choices = choices()
        runCurrent()
        val before = choices.value

        settings.set { it.copy(nowPlayingStrip = false, rideSummaryStrip = false) }
        settings.set { allOn }
        fun ask(vararg modes: MessagePreviewMode) = modes.forEach { mode -> settings.set { it.copy(messagePreviewMode = mode) } }
        ask(SENDER, SENDER_AND_TEXT)
        runCurrent()
        assertEquals(before, choices.value)

        ask(SENDER, SENDER_AND_TEXT, SENDER)
        runCurrent()
        assertEquals(StripChoice(SENDER, before.message.version + 1), choices.value.message)
    }
}
