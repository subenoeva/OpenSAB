package com.opensab.app.di

import com.opensab.domain.audio.NoAudioFocus
import com.opensab.domain.call.CallNotificationDriver
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.NoPhoneCalls
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.domain.settings.RootMenuEntry.CALL
import com.opensab.domain.settings.RootMenuEntry.MUSIC
import com.opensab.domain.settings.RootMenuRow
import com.opensab.domain.settings.rootMenuRows
import com.opensab.domain.settings.visibleEntries
import com.opensab.domain.settings.withRootMenu
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Phone is the way back to a call sent away, so it is in the carousel while there is one. */
@OptIn(ExperimentalCoroutinesApi::class)
class RootMenuEntriesDuringACallTest {

    private class Rig(private val test: TestScope) {
        private val settings = FakeSettingsRepository()
        private val bus = NotificationModule.provideCallNotificationBus()
        private val calls = OrchestratorModule.provideDefaultCallManager(NoAudioFocus, bus, NoPhoneCalls)
        private val phone = CallNotificationDriver(bus)

        suspend fun show(vararg visible: RootMenuEntry) {
            val hidden = RootMenuEntry.entries - visible.toSet()
            settings.updateSettings { now ->
                now.withRootMenu(visible.map { RootMenuRow(it, true) } + hidden.map { RootMenuRow(it, false) })
            }
            test.runCurrent()
        }

        suspend fun stored() = settings.settingsFlow.first().rootMenuRows().visibleEntries()

        fun call(status: CallStatus?) {
            if (status == null) phone.remove() else phone.post("Ana", callType = if (status == CallStatus.RINGING) 1 else 2)
            test.runCurrent()
            assertEquals(status, calls.activeCall.value?.status)
        }

        val entries = OrchestratorModule.provideRootMenuEntries(settings, calls, test.backgroundScope)

        init {
            calls.start(test.backgroundScope)
            test.runCurrent()
        }
    }

    private fun rigTest(body: suspend TestScope.(Rig) -> Unit) = runTest(UnconfinedTestDispatcher()) { body(Rig(this)) }

    @Test
    fun aHiddenPhoneIsOfferedWhileACallIsUp() = rigTest { rig ->
        rig.show(MUSIC)
        assertEquals(listOf(MUSIC), rig.entries.value)

        for (status in listOf(CallStatus.RINGING, CallStatus.ACTIVE)) {
            rig.call(status)
            assertEquals("$status", listOf(MUSIC, CALL), rig.entries.value)
        }
        assertEquals("what the rider chose stays", listOf(MUSIC), rig.stored())

        rig.call(null)
        assertEquals(listOf(MUSIC), rig.entries.value)
    }

    @Test
    fun aPhoneInSightKeepsItsPlace() = rigTest { rig ->
        rig.show(CALL, MUSIC)
        assertEquals(listOf(CALL, MUSIC), rig.entries.value)

        for (status in listOf(CallStatus.ACTIVE, null)) {
            rig.call(status)
            assertEquals("$status", listOf(CALL, MUSIC), rig.entries.value)
        }
    }

    @Test
    fun hidingPhoneDuringACallWaitsForItsEnd() = rigTest { rig ->
        rig.show(CALL, MUSIC)
        rig.call(CallStatus.ACTIVE)

        rig.show(MUSIC)
        assertEquals(listOf(MUSIC, CALL), rig.entries.value)

        rig.call(null)
        assertEquals(listOf(MUSIC), rig.entries.value)
    }
}
