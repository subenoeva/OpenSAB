package com.opensab.app.ui.setup

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import com.opensab.app.source.music.InMemoryFavoriteMediaRepository
import com.opensab.app.source.music.MediaAppScanner
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.permissions.FakePermissionStatusReader
import com.opensab.app.ui.permissions.PermissionCatalog
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.InboundCallMode
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.sab.session.vehicle.InMemoryVehicleRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SetupViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeSettingsRepository()
    private val player = InMemoryFavoriteMediaRepository()
    private val status = FakePermissionStatusReader()
    private val memory = SavedStateHandle()

    private fun create(settings: FakeSettingsRepository = this.settings, memory: SavedStateHandle = this.memory, sdk: Int = 36) = mainDispatcherRule.register(
        SetupViewModel(
            savedState = memory,
            settings = settings,
            vehicles = InMemoryVehicleRepository(),
            favoritePlayer = player,
            playerScanner = object : MediaAppScanner {
                override fun getInstalledMediaApps() = emptyList<com.opensab.domain.music.MediaAppInfo>()
            },
            permissions = PermissionCatalog.entriesFor(sdk),
            statusReader = status,
        )
    )

    private fun open(settings: FakeSettingsRepository = this.settings) = create(settings).also { it.sendIntent(SetupUiIntent.Open) }

    private val SetupViewModel.now get() = uiState.value.assistant!!
    private fun SetupViewModel.next() = sendIntent(SetupUiIntent.Next(now.page))
    private fun SetupViewModel.edit(change: (AppSettings) -> AppSettings) = sendIntent(SetupUiIntent.Edit(change))
    private fun grant(vararg ids: PermissionId) {
        status.statuses += ids.associateWith { PermissionStatus.GRANTED }
    }

    private val customized = AppSettings(
        autoConnect = false,
        ridingProfile = RidingProfile.MOUNT,
        voiceVerbosity = VoiceVerbosity.NONE,
        inboundCallMode = InboundCallMode.IGNORE,
        favoriteMediaPackage = "com.example.player",
        safety = CrashAlertSettings(enabled = true, emergencyContactPhone = "600000000"),
    )

    @Test
    fun `going through it without touching anything only marks it as seen`() = runTest {
        for (before in listOf(AppSettings(), customized)) {
            val settings = FakeSettingsRepository(before)
            val viewModel = create(settings, SavedStateHandle()).also { it.sendIntent(SetupUiIntent.Open) }
            while (!viewModel.now.isSummary) viewModel.next()
            assertFalse("not until it is done", settings.getSettings().setupSeen)
            viewModel.sendIntent(SetupUiIntent.Finish)
            assertEquals(before.copy(setupSeen = true), settings.getSettings())
        }
    }

    @Test
    fun `each step is saved as it is accepted, and not before`() = runTest {
        val viewModel = open()
        viewModel.sendIntent(SetupUiIntent.GoTo(SetupStep.MUSIC))
        viewModel.edit { it.copy(favoriteMediaPackage = "com.example.player") }
        assertNull(settings.getSettings().favoriteMediaPackage)

        viewModel.next()
        assertEquals("com.example.player", settings.getSettings().favoriteMediaPackage)
        assertEquals("the other place that has it", "com.example.player", player.favoritePackage.first())
        assertEquals("NAVIGATION", settings.getSettings().setupPage)
    }

    @Test
    fun `only what was touched is written over what changed meanwhile`() = runTest {
        val viewModel = open()
        viewModel.sendIntent(SetupUiIntent.GoTo(SetupStep.CALLS))
        viewModel.edit { it.copy(inboundCallMode = InboundCallMode.IGNORE) }
        settings.updateSettings { it.copy(autoConnect = false, voiceVerbosity = VoiceVerbosity.NONE) }
        viewModel.next()

        val now = settings.getSettings()
        assertEquals(Triple(false, VoiceVerbosity.NONE, InboundCallMode.IGNORE), Triple(now.autoConnect, now.voiceVerbosity, now.inboundCallMode))
    }

    @Test
    fun `the second of two quick taps skips nothing`() {
        val viewModel = open()
        viewModel.sendIntent(SetupUiIntent.Next(0))
        viewModel.sendIntent(SetupUiIntent.Next(0))
        assertEquals(1, viewModel.now.page)
    }

    @Test
    fun `going back undoes the step, and from the welcome it closes for good`() = runTest {
        val viewModel = open()
        viewModel.next()
        viewModel.uiEvents.test {
            viewModel.sendIntent(SetupUiIntent.Back(1))
            expectNoEvents()
            assertFalse(settings.getSettings().setupSeen)
            viewModel.sendIntent(SetupUiIntent.Back(0))
            assertEquals(SetupUiEvent.Leave, awaitItem())
        }
        assertEquals(AppSettings(setupSeen = true), settings.getSettings())
    }

    @Test
    fun `left for later it does not come back by itself, and goes on from there`() = runTest {
        val viewModel = open()
        viewModel.sendIntent(SetupUiIntent.GoTo(SetupStep.CALLS))
        viewModel.sendIntent(SetupUiIntent.Pause)
        assertEquals(true to "CALLS", settings.getSettings().run { setupSeen to setupPage })

        viewModel.sendIntent(SetupUiIntent.Open)
        assertEquals(SetupStep.CALLS, viewModel.now.step)
        assertEquals("another day", SetupStep.CALLS, create(memory = SavedStateHandle()).also { it.sendIntent(SetupUiIntent.Open) }.now.step)
    }

    @Test
    fun `finished, it starts over with what there is now`() {
        val viewModel = open()
        viewModel.sendIntent(SetupUiIntent.GoTo(SetupStep.CRASH))
        viewModel.sendIntent(SetupUiIntent.Finish)
        viewModel.sendIntent(SetupUiIntent.Open)
        assertEquals(0, viewModel.now.page)
        assertTrue("for somebody who knows the app", viewModel.now.isReview)
    }

    /** The motorcycle takes the screen away and the ViewModel stays; a process that ends leaves the saved state. */
    @Test
    fun `half a step survives the screen and the process`() {
        val viewModel = open()
        viewModel.sendIntent(SetupUiIntent.GoTo(SetupStep.CRASH))
        viewModel.edit { it.copy(safety = it.safety.copy(enabled = true, emergencyContactName = "Ana")) }
        viewModel.sendIntent(SetupUiIntent.Open)
        val half = viewModel.now
        assertEquals("Ana", half.draft.safety.emergencyContactName)

        assertEquals(half, open().now)
        assertFalse("and nothing of it is in force", half.saved.safety.enabled)
    }

    @Test
    fun `one question goes on until it has all it needs`() = runTest {
        val viewModel = open()
        viewModel.uiEvents.test {
            viewModel.sendIntent(SetupUiIntent.Ask(SetupAsk.BLUETOOTH))
            assertEquals(listOf("android.permission.BLUETOOTH_SCAN", "android.permission.BLUETOOTH_CONNECT"), (awaitItem() as SetupUiEvent.RequestRuntime).permissions)
            grant(PermissionId.BLUETOOTH)
            viewModel.sendIntent(SetupUiIntent.Answered(isBlocked = false))
            assertEquals(SetupUiEvent.OpenSystemScreen(PermissionId.BLUETOOTH_ENABLED), awaitItem())
            grant(PermissionId.BLUETOOTH_ENABLED)
            viewModel.sendIntent(SetupUiIntent.Answered(isBlocked = false))
            expectNoEvents()
        }
        assertEquals(mapOf(SetupAsk.BLUETOOTH to true), viewModel.now.answers)
        assertEquals("it stays in sight as granted", true, SetupAsk.BLUETOOTH in viewModel.now.asks(SetupStep.CONNECTION))
    }

    @Test
    fun `a refusal is told, asks for nothing else and stops nothing`() = runTest {
        val viewModel = open()
        viewModel.sendIntent(SetupUiIntent.GoTo(SetupStep.RIDES))
        viewModel.uiEvents.test {
            viewModel.sendIntent(SetupUiIntent.Ask(SetupAsk.RIDES))
            awaitItem()
            viewModel.sendIntent(SetupUiIntent.Answered(isBlocked = false))
            assertTrue(viewModel.now.isRefused(SetupAsk.RIDES))
            viewModel.next()
            assertEquals(SetupStep.CRASH, viewModel.now.step)
            expectNoEvents()
        }
    }

    @Test
    fun `once Android stops asking, the way is the settings of the app`() = runTest {
        val viewModel = open()
        viewModel.uiEvents.test {
            viewModel.sendIntent(SetupUiIntent.Ask(SetupAsk.DICTATION))
            awaitItem()
            viewModel.sendIntent(SetupUiIntent.Answered(isBlocked = true))
            viewModel.sendIntent(SetupUiIntent.Ask(SetupAsk.DICTATION))
            assertEquals(SetupUiEvent.OpenAppSettings, awaitItem())
        }
    }

    @Test
    fun `a screen of Android that outlived the process is answered by what it left`() = runTest {
        open().sendIntent(SetupUiIntent.Ask(SetupAsk.BATTERY))
        grant(PermissionId.BATTERY_UNRESTRICTED)
        assertEquals(true, open().now.answers[SetupAsk.BATTERY])
    }

    @Test
    fun `nothing is asked for by going through it`() = runTest {
        val viewModel = open()
        viewModel.uiEvents.test {
            while (!viewModel.now.isSummary) viewModel.next()
            expectNoEvents()
        }
        assertFalse(settings.getSettings().safety.enabled)
    }

    @Test
    fun `a phone that cannot answer calls is not asked for it`() {
        status.statuses = mapOf(PermissionId.ANSWER_CALLS to PermissionStatus.UNSUPPORTED)
        val viewModel = open()
        assertFalse(SetupAsk.ANSWERING in viewModel.now.asks(SetupStep.CALLS))
    }
}
