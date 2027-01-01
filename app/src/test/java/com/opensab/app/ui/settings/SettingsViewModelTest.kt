package com.opensab.app.ui.settings

import app.cash.turbine.test
import com.opensab.app.R
import com.opensab.app.logging.JournalUsageSource
import com.opensab.app.source.ai.ActiveModelDescriptor
import com.opensab.app.source.ai.GatedStream
import com.opensab.app.source.ai.LocalAiHarness
import com.opensab.app.source.ai.LocalModelCoordinator
import com.opensab.app.source.ai.LocalModelDownloader
import com.opensab.app.source.ai.LocalModelImporter
import com.opensab.app.source.ai.LocalModelLibrary
import com.opensab.app.source.ai.LocalModelStore
import com.opensab.app.source.ai.ModelOperation
import com.opensab.app.source.ai.ModelSlot
import com.opensab.app.source.ai.ModelTrialResult
import com.opensab.app.source.ai.ModelTrialRunner
import com.opensab.app.source.ai.liteRtLmBytes
import com.opensab.app.source.ai.reached
import com.opensab.app.source.ai.testModelStore
import com.opensab.app.source.music.FakeMediaAppScanner
import com.opensab.app.source.music.InMemoryFavoriteMediaRepository
import com.opensab.app.ui.HeldSettings
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.permissions.FakePermissionStatusReader
import com.opensab.app.ui.permissions.PermissionCatalog
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import androidx.lifecycle.viewModelScope
import com.opensab.cluster.cancelShown
import com.opensab.domain.music.FakeMediaLibraryBrowser
import com.opensab.domain.music.MediaAppInfo
import com.opensab.domain.music.MediaControllerAdapter
import com.opensab.domain.music.MediaLibraryBrowser
import com.opensab.domain.music.MediaLibraryNode
import com.opensab.domain.music.MockMediaControllerAdapter
import com.opensab.domain.safety.SosLocationGap
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.MuteAction
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.SettingsRepository
import com.opensab.domain.settings.ThemeMode
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.logging.journal.ExportRequest
import com.opensab.logging.journal.JournalReader
import com.opensab.logging.journal.JournalUsage
import com.opensab.logging.journal.SessionListing
import com.opensab.sab.protocol.vehicle.DestinationId
import com.opensab.sab.protocol.vehicle.SwitchType
import com.opensab.sab.protocol.vehicle.VehicleInformation
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.crypto.InMemorySecureKeyStore
import com.opensab.sab.session.crypto.SecuritySession
import com.opensab.sab.session.vehicle.BodyStyle
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.InMemoryVehicleRepository
import com.opensab.sab.session.vehicle.KnownVehicle
import java.io.File
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val mac = "AA:BB:CC:11:22:33"

    private val mediaApps = listOf(
        MediaAppInfo("com.spotify.music", "Spotify"),
        MediaAppInfo("com.google.android.apps.youtube.music", "YouTube Music")
    )

    /** More of them at once than intents may wait, and the screen gone right after the last one. */
    @Test
    fun `the emergency number is saved whole though the screen closes as it is typed`() = runTest {
        val repository = HeldSettings(AppSettings())
        val viewModel = createViewModel(settingsRepository = repository)
        runCurrent()

        for (length in 1..200) viewModel.sendIntent(SettingsUiIntent.EditSosContactPhone("6".repeat(length)))
        assertEquals(200, viewModel.sosContact.value?.phone?.length)
        viewModel.viewModelScope.cancel()
        runCurrent()

        assertEquals(200, repository.getSettings().safety.emergencyContactPhone.length)
    }

    @Test
    fun initialStateLoadsSettingsKnownVehiclesAndInstalledMediaApps() = runTest {
        val vehicleRepo = InMemoryVehicleRepository().apply { saveVehicle(knownVehicle()) }
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(AppSettings(verboseLogging = true)),
            vehicleRepository = vehicleRepo
        )

        assertEquals(true, viewModel.uiState.value.settings.verboseLogging)
        assertEquals(listOf(mac), viewModel.uiState.value.knownVehicles.map { it.macAddress })
        assertEquals(2, viewModel.uiState.value.installedMediaApps.size)
    }

    @Test
    fun verboseLoggingShowsOnInADebugBuildWhenUnchosen() = runTest {
        val viewModel = createViewModel(settingsRepository = FakeSettingsRepository(AppSettings()), isDebuggable = true)
        runCurrent()
        assertTrue(viewModel.uiState.value.verboseLogging)
    }

    @Test
    fun verboseLoggingShowsOffInAReleaseWhenUnchosen() = runTest {
        val viewModel = createViewModel(settingsRepository = FakeSettingsRepository(AppSettings()), isDebuggable = false)
        runCurrent()
        assertFalse(viewModel.uiState.value.verboseLogging)
    }

    @Test
    fun updateSettingsIntentPersistsChangesInTheRepository() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val viewModel = createViewModel(settingsRepository = settingsRepo)

        viewModel.sendIntent(
            SettingsUiIntent.UpdateSettings {
                it.copy(autoConnect = false, themeMode = ThemeMode.DARK)
            }
        )

        assertFalse(settingsRepo.getSettings().autoConnect)
        assertEquals(ThemeMode.DARK, settingsRepo.getSettings().themeMode)
        assertEquals(
            "The screen renders from the repository stream, not from the intent",
            ThemeMode.DARK,
            viewModel.uiState.value.settings.themeMode
        )
    }

    @Test
    fun setFavoriteMediaPackageWritesBothTheMediaRepositoryAndTheSettings() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val favoriteRepo = InMemoryFavoriteMediaRepository()
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            favoriteMediaRepository = favoriteRepo
        )

        viewModel.sendIntent(SettingsUiIntent.SetFavoriteMediaPackage("com.spotify.music"))

        assertEquals("com.spotify.music", favoriteRepo.favoritePackage.first())
        assertEquals("com.spotify.music", settingsRepo.getSettings().favoriteMediaPackage)
        assertEquals("com.spotify.music", viewModel.uiState.value.settings.favoriteMediaPackage)

        viewModel.sendIntent(SettingsUiIntent.SetFavoriteMediaPackage(null))

        assertNull(favoriteRepo.favoritePackage.first())
        assertNull(settingsRepo.getSettings().favoriteMediaPackage)
    }

    @Test
    fun forgettingAVehicleKeepsItsSessionKey() = runTest {
        val vehicleRepo = InMemoryVehicleRepository().apply { saveVehicle(knownVehicle()) }
        val keyStore = InMemorySecureKeyStore().apply { saveSessionKey(mac, ByteArray(16)) }
        val viewModel = createViewModel(vehicleRepository = vehicleRepo, keyStore = keyStore)

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.ForgetVehicle(mac))

            assertEquals(
                SettingsUiEvent.ShowToast(R.string.settings_toast_vehicle_forgotten),
                awaitItem()
            )
            cancelAndIgnoreRemainingEvents()
        }

        assertTrue(vehicleRepo.getAllVehicles().isEmpty())
        assertTrue("The cluster keeps its half, so ours is still needed", keyStore.hasSessionKey(mac))
        assertTrue(viewModel.uiState.value.knownVehicles.isEmpty())
    }

    @Test
    fun forgettingAVehicleErasesItsKeyOnlyWhenAsked() = runTest {
        val vehicleRepo = InMemoryVehicleRepository().apply { saveVehicle(knownVehicle()) }
        val keyStore = InMemorySecureKeyStore().apply { saveSessionKey(mac, ByteArray(16)) }
        val viewModel = createViewModel(vehicleRepository = vehicleRepo, keyStore = keyStore)

        viewModel.sendIntent(SettingsUiIntent.ForgetVehicle(mac, eraseKey = true))

        assertTrue(vehicleRepo.getAllVehicles().isEmpty())
        assertFalse(keyStore.hasSessionKey(mac))
    }

    @Test
    fun savingAProfileWritesItToTheRepository() = runTest {
        val vehicleRepo = InMemoryVehicleRepository().apply { saveVehicle(knownVehicle()) }
        val viewModel = createViewModel(vehicleRepository = vehicleRepo)

        viewModel.sendIntent(
            SettingsUiIntent.SaveVehicleProfile(
                mac,
                VehicleProfileDraft("Rebelde", BodyStyle.GENERIC, ClusterDisplay.COLOR)
            )
        )

        assertEquals("Rebelde", vehicleRepo.getVehicle(mac)!!.displayName)
    }

    @Test
    fun savingAProfileTellsTheRider() = runTest {
        val vehicleRepo = InMemoryVehicleRepository().apply { saveVehicle(knownVehicle()) }
        val viewModel = createViewModel(vehicleRepository = vehicleRepo)

        viewModel.uiEvents.test {
            viewModel.sendIntent(
                SettingsUiIntent.SaveVehicleProfile(
                    mac,
                    VehicleProfileDraft("Rebelde", BodyStyle.GENERIC, ClusterDisplay.COLOR)
                )
            )

            assertEquals(SettingsUiEvent.ShowToast(R.string.settings_toast_vehicle_saved), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /**
     * A profile edit racing a `ForgetVehicle` must not bring the motorcycle back: `updateProfile`
     * only writes with the identity record still there, which is why this stays silent instead of
     * toasting a save that never happened.
     */
    @Test
    fun savingAForgottenVehicleDoesNotResurrectIt() = runTest {
        val vehicleRepo = InMemoryVehicleRepository()
        val viewModel = createViewModel(vehicleRepository = vehicleRepo)
        val forgottenMac = "02:00:00:00:00:99"

        viewModel.uiEvents.test {
            viewModel.sendIntent(
                SettingsUiIntent.SaveVehicleProfile(
                    forgottenMac,
                    VehicleProfileDraft("Rebelde", BodyStyle.GENERIC, ClusterDisplay.COLOR)
                )
            )
            expectNoEvents()
        }

        assertNull(vehicleRepo.getVehicle(forgottenMac))
        assertNull(vehicleRepo.getProfile(forgottenMac))
    }

    @Test
    fun resetSessionKeysClearsTheKeyStore() = runTest {
        val keyStore = InMemorySecureKeyStore().apply {
            saveSessionKey(mac, ByteArray(16))
            saveSessionKey("11:22:33:44:55:66", ByteArray(16))
        }
        val viewModel = createViewModel(keyStore = keyStore)

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.ResetSessionKeys)
            assertEquals(
                SettingsUiEvent.ShowToast(R.string.settings_toast_session_keys_reset),
                awaitItem()
            )
            cancelAndIgnoreRemainingEvents()
        }

        assertFalse(keyStore.hasSessionKey(mac))
        assertFalse(keyStore.hasSessionKey("11:22:33:44:55:66"))
    }

    @Test
    fun resetSettingsToDefaultsRestoresTheFactoryValues() = runTest {
        val settingsRepo = FakeSettingsRepository(
            AppSettings(verboseLogging = true, themeMode = ThemeMode.DARK)
        )
        val viewModel = createViewModel(settingsRepository = settingsRepo)

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.ResetSettingsToDefaults)
            assertEquals(
                SettingsUiEvent.ShowToast(R.string.settings_toast_settings_reset),
                awaitItem()
            )
            cancelAndIgnoreRemainingEvents()
        }

        assertEquals(AppSettings(), settingsRepo.getSettings())
        assertEquals(AppSettings(), viewModel.uiState.value.settings)
    }

    @Test
    fun navigateBackIntentEmitsNavigateBack() = runTest {
        val viewModel = createViewModel()

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.NavigateBack)
            assertTrue(awaitItem() is SettingsUiEvent.NavigateBack)
            cancelAndIgnoreRemainingEvents()
        }
    }

    // region Session log

    @Test
    fun theJournalSectionIsVisibleAndEnabledByDefaultInRelease() = runTest {
        val viewModel = createViewModel(isDebuggable = false)
        runCurrent()

        assertEquals(
            JournalSettingsUi(0L, 50, overLimit = false, enabled = true),
            viewModel.uiState.value.journal
        )
        assertFalse(viewModel.uiState.value.verboseLogging)
    }

    @Test
    fun togglingSessionJournalStoresIt() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val viewModel = createViewModel(settingsRepository = settingsRepo, isDebuggable = false)
        runCurrent()

        viewModel.sendIntent(SettingsUiIntent.SetSessionJournalEnabled(false))
        runCurrent()

        assertFalse(settingsRepo.getSettings().sessionJournalEnabled)
        assertEquals(false, viewModel.uiState.value.journal?.enabled)
    }

    @Test
    fun theJournalSectionShowsUsageAgainstTheLimit() = runTest {
        val usage = MutableStateFlow(JournalUsage(13_002_342, 50L shl 20))
        val viewModel = createViewModel(isDebuggable = true, usage = usage)
        runCurrent()

        assertEquals(
            JournalSettingsUi(13_002_342, 50, overLimit = false, enabled = true),
            viewModel.uiState.value.journal
        )
    }

    @Test
    fun theJournalSectionJudgesOverLimitAgainstTheStoredSettingNotTheJournalsUnboundedLimit() = runTest {
        val settingsRepo = FakeSettingsRepository(AppSettings(sessionLogLimitMb = 50))
        val usage = MutableStateFlow(JournalUsage(60L shl 20, Long.MAX_VALUE))
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            isDebuggable = true,
            usage = usage
        )
        runCurrent()

        assertEquals(
            JournalSettingsUi(60L shl 20, 50, overLimit = true, enabled = true),
            viewModel.uiState.value.journal
        )
    }

    @Test
    fun theJournalSectionNormalizesAnOutOfRangeStoredLimit() = runTest {
        val settingsRepo = FakeSettingsRepository(AppSettings(sessionLogLimitMb = 37))
        val usage = MutableStateFlow(JournalUsage(0, 50L shl 20))
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            isDebuggable = true,
            usage = usage
        )
        runCurrent()

        assertEquals(50, viewModel.uiState.value.journal?.limitMb)
    }

    @Test
    fun choosingALimitStoresIt() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val viewModel = createViewModel(settingsRepository = settingsRepo, isDebuggable = true)

        viewModel.sendIntent(SettingsUiIntent.SetSessionLogLimit(100))
        runCurrent()

        assertEquals(100, settingsRepo.getSettings().sessionLogLimitMb)
    }

    @Test
    fun openSessionsNavigates() = runTest {
        val viewModel = createViewModel(isDebuggable = true)

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.OpenSessions)
            runCurrent()
            assertEquals(SettingsUiEvent.NavigateToSessions, awaitItem())
        }
    }

    // endregion

    /**
     * The settings and vehicle streams run under `whileSubscribed()`, so they only start once
     * something observes `uiState`.
     */
    // region Permissions row

    @Test
    fun `should count the granted permissions against the ones that can be granted`() = runTest {
        val viewModel = createViewModel(permissionStatusReader = readerWithThreeOfThirteenGranted())

        assertEquals(PermissionSummary(granted = 3, total = 13), viewModel.uiState.value.permissions)
    }

    /** An `UNSUPPORTED` row leaves **both** numbers, not just the numerator. */
    @Test
    fun `should leave the unsupported ones out of both numbers`() = runTest {
        val entries = PermissionCatalog.entriesFor(sdkInt = 36)
        val allUnsupported = FakePermissionStatusReader(fallback = PermissionStatus.UNSUPPORTED)
        val viewModel = createViewModel(permissionStatusReader = allUnsupported)

        assertEquals(14, entries.size)
        assertEquals(PermissionSummary(granted = 0, total = 0), viewModel.uiState.value.permissions)
    }

    @Test
    fun `should recount when the rider comes back from the permissions screen`() = runTest {
        val reader = FakePermissionStatusReader(fallback = PermissionStatus.DENIED)
        val viewModel = createViewModel(permissionStatusReader = reader)
        assertEquals(
            PermissionSummary(granted = 0, total = 14),
            viewModel.uiState.value.permissions
        )

        reader.fallback = PermissionStatus.GRANTED
        viewModel.sendIntent(SettingsUiIntent.RefreshPermissions)

        assertEquals(
            PermissionSummary(granted = 14, total = 14),
            viewModel.uiState.value.permissions
        )
    }

    @Test
    fun `should ask to open the permissions screen`() = runTest {
        val viewModel = createViewModel()

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.OpenPermissions)

            assertEquals(SettingsUiEvent.NavigateToPermissions, awaitItem())
        }
    }

    @Test
    fun `should ask to open the ride log settings`() = runTest {
        val viewModel = createViewModel()

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.OpenRideLog)

            assertEquals(SettingsUiEvent.NavigateToRideLog, awaitItem())
        }
    }

    @Test
    fun `should ask to open the cluster menu screen`() = runTest {
        val viewModel = createViewModel()

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.OpenRootMenu)

            assertEquals(SettingsUiEvent.NavigateToRootMenu, awaitItem())
        }
    }

    /** Three granted, one impossible, nine still to go: 3 of 12 out of a thirteen-row catalogue. */
    private fun readerWithThreeOfThirteenGranted() = FakePermissionStatusReader(
        statuses = mapOf(
            PermissionId.BLUETOOTH to PermissionStatus.GRANTED,
            PermissionId.BLUETOOTH_ENABLED to PermissionStatus.GRANTED,
            PermissionId.NOTIFICATION_ACCESS to PermissionStatus.GRANTED,
            PermissionId.ANSWER_CALLS to PermissionStatus.UNSUPPORTED
        ),
        fallback = PermissionStatus.DENIED
    )

    // endregion

    @Test
    fun coldStartCountdownDecrementsAndTriggersPlay() = runTest {
        val fakeAdapter = MockMediaControllerAdapter()
        val viewModel = createViewModel(mediaControllerAdapter = fakeAdapter)

        viewModel.sendIntent(SettingsUiIntent.StartColdStartCountdown)
        testScheduler.runCurrent()
        assertEquals(5, viewModel.uiState.value.coldStartCountdown)
        assertEquals("Adapter must be attached during cold start countdown", 1, fakeAdapter.startCount)

        testScheduler.advanceTimeBy(1.seconds)
        testScheduler.runCurrent()
        assertEquals(4, viewModel.uiState.value.coldStartCountdown)

        testScheduler.advanceTimeBy(4.seconds)
        testScheduler.runCurrent()
        assertEquals(null, viewModel.uiState.value.coldStartCountdown)
        assertEquals(1, fakeAdapter.playCount)
    }

    /**
     * The adapter is a singleton the live session already attached to its own scope. Attaching it
     * again to this screen's scope took it from the session, and leaving Settings cancelled the
     * collectors the cluster's music page reads.
     */
    @Test
    fun coldStartCountdownLeavesTheAdapterToALiveSession() = runTest {
        val fakeAdapter = MockMediaControllerAdapter()
        val sessions = MutableStateFlow<SabSessionState>(
            SabSessionState.Connected(
                vehicle = KnownVehicle(
                    macAddress = "AA:BB:CC:DD:EE:FF",
                    displayName = "Honda Forza 750",
                    vehicleInfo = VehicleInformation(
                        vehicleType = 0x01,
                        displayCapability = byteArrayOf(0x01, 0x02),
                        switchType = SwitchType.TYPE_B,
                        categoryId = 0x01,
                        seriesCode = "RH10",
                        destinationId = DestinationId.EU
                    )
                ),
                session = SecuritySession(macAddress = "AA:BB:CC:DD:EE:FF", aesKey = ByteArray(16))
            )
        )
        val viewModel = createViewModel(
            mediaControllerAdapter = fakeAdapter,
            sabSessions = object : SabSessions { override val state = sessions }
        )

        viewModel.sendIntent(SettingsUiIntent.StartColdStartCountdown)
        testScheduler.runCurrent()
        testScheduler.advanceTimeBy(5.seconds)
        testScheduler.runCurrent()

        assertEquals("the live session owns the adapter", 0, fakeAdapter.startCount)
        assertEquals(1, fakeAdapter.playCount)
    }

    @Test
    fun openingThePickerConnectsAndListsTheRoot() = runTest {
        val browser = FakeMediaLibraryBrowser().apply {
            rootId = "ROOT_AUTO"
            children["ROOT_AUTO"] = listOf(
                MediaLibraryNode("MY_COLLECTION", "Colección", null, isPlayable = false, isBrowsable = true)
            )
        }
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
            ),
            libraryBrowser = browser
        )

        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        assertEquals("com.aspiro.tidal", browser.lastConnectedPackage)
        val picker = viewModel.uiState.value.libraryPicker
        assertNotNull(picker)
        assertEquals(listOf("MY_COLLECTION"), picker!!.nodes.map { it.mediaId })
        assertEquals(listOf("ROOT_AUTO"), picker.stack.map { it.mediaId })
    }

    @Test
    fun browsingAContainerPushesItOntoTheStack() = runTest {
        val browser = FakeMediaLibraryBrowser().apply {
            rootId = "ROOT_AUTO"
            children["ROOT_AUTO"] = listOf(
                MediaLibraryNode("MY_COLLECTION", "Colección", null, isPlayable = false, isBrowsable = true)
            )
            children["MY_COLLECTION"] = listOf(
                MediaLibraryNode("MY_COLLECTION_TRACKS", "Canciones", null, isPlayable = true, isBrowsable = false)
            )
        }
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
            ),
            libraryBrowser = browser
        )
        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        viewModel.sendIntent(SettingsUiIntent.BrowseColdStartNode("MY_COLLECTION", "Colección"))
        testScheduler.runCurrent()

        val picker = viewModel.uiState.value.libraryPicker!!
        assertEquals(listOf("MY_COLLECTION_TRACKS"), picker.nodes.map { it.mediaId })
        assertEquals(listOf("ROOT_AUTO", "MY_COLLECTION"), picker.stack.map { it.mediaId })
    }

    @Test
    fun backFromANestedContainerListsTheParentAgainAndKeepsThePickerOpen() = runTest {
        val browser = FakeMediaLibraryBrowser().apply {
            rootId = "ROOT_AUTO"
            children["ROOT_AUTO"] = listOf(
                MediaLibraryNode("MY_COLLECTION", "Colección", null, isPlayable = false, isBrowsable = true)
            )
            children["MY_COLLECTION"] = listOf(
                MediaLibraryNode("MY_COLLECTION_TRACKS", "Canciones", null, isPlayable = true, isBrowsable = false)
            )
        }
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
            ),
            libraryBrowser = browser
        )
        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()
        viewModel.sendIntent(SettingsUiIntent.BrowseColdStartNode("MY_COLLECTION", "Colección"))
        testScheduler.runCurrent()

        viewModel.sendIntent(SettingsUiIntent.ColdStartPickerBack)
        testScheduler.runCurrent()

        val picker = viewModel.uiState.value.libraryPicker!!
        assertEquals(listOf("MY_COLLECTION"), picker.nodes.map { it.mediaId })
        assertEquals(listOf("ROOT_AUTO"), picker.stack.map { it.mediaId })
        assertFalse(picker.isLoading)
        assertEquals(0, browser.disconnectCount)
    }

    @Test
    fun backAtTheRootDisconnectsAndClosesThePicker() = runTest {
        val browser = FakeMediaLibraryBrowser().apply { rootId = "ROOT_AUTO" }
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
            ),
            libraryBrowser = browser
        )
        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        viewModel.sendIntent(SettingsUiIntent.ColdStartPickerBack)
        testScheduler.runCurrent()

        assertNull(viewModel.uiState.value.libraryPicker)
        assertEquals(1, browser.disconnectCount)
    }

    @Test
    fun pinningWritesTheIdLabelAndPackage() = runTest {
        val settingsRepo = FakeSettingsRepository(
            AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
        )
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            libraryBrowser = FakeMediaLibraryBrowser().apply { rootId = "ROOT_AUTO" }
        )
        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        viewModel.sendIntent(SettingsUiIntent.PinColdStartMedia("MY_COLLECTION_TRACKS", "Canciones"))
        testScheduler.runCurrent()

        assertEquals("MY_COLLECTION_TRACKS", settingsRepo.getSettings().coldStartMediaId)
        assertEquals("Canciones", settingsRepo.getSettings().coldStartMediaLabel)
        assertEquals("com.aspiro.tidal", settingsRepo.getSettings().coldStartMediaPackage)
        assertNull("Pinning closes the picker", viewModel.uiState.value.libraryPicker)
    }

    @Test
    fun aFailedConnectionClosesThePickerAndWritesNothing() = runTest {
        val settingsRepo = FakeSettingsRepository(
            AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
        )
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            libraryBrowser = FakeMediaLibraryBrowser().apply { rootId = null }
        )

        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        assertNull(viewModel.uiState.value.libraryPicker)
        assertNull(settingsRepo.getSettings().coldStartMediaId)
    }

    @Test
    fun aRejectedConnectionMarksThePlayerAsUnbrowsable() = runTest {
        // Spotify answers the bind and then refuses the root ("No root for client com.opensab"),
        // which reaches us as a null from connect. The row has to stop inviting the tap.
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.spotify.music")
            ),
            libraryBrowser = FakeMediaLibraryBrowser().apply { rootId = null }
        )

        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        assertEquals("com.spotify.music", viewModel.uiState.value.libraryUnavailableFor)
    }

    @Test
    fun choosingAnotherPlayerClearsTheUnbrowsableMark() = runTest {
        // The mark belongs to a package, not to the app, so switching favourites must not carry
        // Spotify's refusal over to a player that has never been asked.
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.spotify.music")
            ),
            libraryBrowser = FakeMediaLibraryBrowser().apply { rootId = null }
        )
        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()
        assertEquals("com.spotify.music", viewModel.uiState.value.libraryUnavailableFor)

        viewModel.sendIntent(SettingsUiIntent.SetFavoriteMediaPackage("com.aspiro.tidal"))
        testScheduler.runCurrent()

        assertNull(viewModel.uiState.value.libraryUnavailableFor)
    }

    @Test
    fun aPlayerThatAnswersLeavesNoUnbrowsableMark() = runTest {
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(favoriteMediaPackage = "com.aspiro.tidal")
            ),
            libraryBrowser = FakeMediaLibraryBrowser().apply { rootId = "ROOT_AUTO" }
        )

        viewModel.sendIntent(SettingsUiIntent.OpenColdStartPicker)
        testScheduler.runCurrent()

        assertNull(viewModel.uiState.value.libraryUnavailableFor)
    }

    private fun TestScope.createViewModel(
        settingsRepository: SettingsRepository = FakeSettingsRepository(),
        vehicleRepository: InMemoryVehicleRepository = InMemoryVehicleRepository(),
        favoriteMediaRepository: InMemoryFavoriteMediaRepository = InMemoryFavoriteMediaRepository(),
        keyStore: InMemorySecureKeyStore = InMemorySecureKeyStore(),
        permissionEntries: List<PermissionEntry> = PermissionCatalog.entriesFor(sdkInt = 36),
        permissionStatusReader: PermissionStatusReader = FakePermissionStatusReader(),
        isDebuggable: Boolean = false,
        usage: MutableStateFlow<JournalUsage> = MutableStateFlow(JournalUsage(0, 0)),
        mediaControllerAdapter: MediaControllerAdapter = MockMediaControllerAdapter(),
        libraryBrowser: MediaLibraryBrowser = FakeMediaLibraryBrowser(),
        sabSessions: SabSessions = object : SabSessions {
            override val state = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
        },
        aiDirectory: File = java.nio.file.Files.createTempDirectory("opensab-ai-test").toFile(),
        localModelStore: LocalModelStore = testModelStore(aiDirectory, dispatcher = mainDispatcherRule.testDispatcher),
        localAiEngine: com.opensab.domain.ai.LocalAiEngine = com.opensab.domain.ai.NoOpLocalAiEngine,
        deviceAiHardwareReader: com.opensab.app.source.ai.DeviceAiHardwareReader = com.opensab.app.source.ai.DeviceAiHardwareReader {
            com.opensab.domain.ai.DeviceAiHardware(8_000_000_000L, 20_000_000_000L, isArm64 = true)
        },
        localModelLibrary: LocalModelLibrary = LocalModelLibrary(
            directory = aiDirectory,
            official = localModelStore,
            openStore = { testModelStore(it, dispatcher = mainDispatcherRule.testDispatcher) },
            ioDispatcher = mainDispatcherRule.testDispatcher,
        ),
        localModelCoordinator: LocalModelCoordinator = LocalModelCoordinator(
            library = localModelLibrary,
            importer = LocalModelImporter(localModelLibrary, { throw java.io.IOException() }, { 0L }, { 0L }),
            downloader = LocalModelDownloader(localModelStore, LocalModelDownloader.defaultClient()),
            engine = localAiEngine,
            trialRunner = object : ModelTrialRunner {
                override suspend fun tryModel(candidate: ActiveModelDescriptor, allowed: () -> Boolean) =
                    ModelTrialResult.Failed
            },
            sabSessions = sabSessions,
            settingsRepository = settingsRepository,
        ),
        modelCatalogRepository: com.opensab.domain.ai.ModelCatalogRepository = object : com.opensab.domain.ai.ModelCatalogRepository {
            override suspend fun resolveLatest() = com.opensab.domain.ai.AiModelCatalog.ASSIST_MODEL
        },
        crashAlertController: com.opensab.cluster.safety.CrashAlertController = com.opensab.cluster.safety.CrashAlertController(
            alertScope = backgroundScope,
            smsSender = object : com.opensab.domain.message.SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            clockMillis = { 0L },
            currentSettings = { com.opensab.domain.safety.CrashAlertSettings() },
        ),
        garageWebhookClient: com.opensab.domain.garage.GarageWebhookClient = com.opensab.domain.garage.GarageWebhookClient { _, _ ->
            com.opensab.domain.garage.GarageTriggerResult.Success(200)
        },
        garageSecretStore: com.opensab.domain.garage.GarageSecretStore = com.opensab.domain.garage.InMemoryGarageSecretStore(),
        garagePromptController: com.opensab.cluster.garage.GaragePromptController = com.opensab.cluster.garage.GaragePromptController(
            com.opensab.cluster.garage.garageGate(
                webhookClient = garageWebhookClient,
                secretStore = garageSecretStore,
                cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            )
        ),
        localNetwork: com.opensab.app.source.garage.LocalNetworkAccess = com.opensab.app.source.garage.LocalNetworkAccess { true },
        appUpdateController: com.opensab.app.source.update.AppUpdateController = com.opensab.app.source.update.AppUpdateController(
            repository = object : com.opensab.domain.update.AppUpdateRepository {
                override suspend fun checkForUpdate() = Result.success(null)
            },
            downloader = object : com.opensab.domain.update.AppUpdateDownloader {
                override suspend fun download(
                    release: com.opensab.domain.update.AppReleaseInfo,
                    onProgress: (Long, Long) -> Unit,
                    onVerifying: () -> Unit,
                ) = Result.failure<File>(UnsupportedOperationException())
            },
            settingsRepository = settingsRepository,
            installedVersion = com.opensab.domain.update.AppVersion(1, 0, 2),
            scope = backgroundScope,
            store = com.opensab.domain.update.FakeAppUpdateStore(),
        ),
    ): SettingsViewModel {
        val reader = FakeJournalReader(usage)
        backgroundScope.launch(mainDispatcherRule.testDispatcher) {
            usage.collect { reader.notifyListener(it) }
        }
        return mainDispatcherRule.register(
            SettingsViewModel(
                settingsRepository = settingsRepository,
                vehicleRepository = vehicleRepository,
                favoriteMediaRepository = favoriteMediaRepository,
                keyStore = keyStore,
                mediaAppScanner = FakeMediaAppScanner(mediaApps),
                permissionEntries = permissionEntries,
                permissionStatusReader = permissionStatusReader,
                journalUsage = JournalUsageSource(reader),
                isDebuggable = isDebuggable,
                mediaControllerAdapter = mediaControllerAdapter,
                libraryBrowser = libraryBrowser,
                sabSessions = sabSessions,
                localModelLibrary = localModelLibrary,
                localAiEngine = localAiEngine,
                deviceAiHardwareReader = deviceAiHardwareReader,
                localModelCoordinator = localModelCoordinator,
                modelCatalogRepository = modelCatalogRepository,
                crashAlertController = crashAlertController,
                garageWebhookClient = garageWebhookClient,
                garageSecretStore = garageSecretStore,
                garagePromptController = garagePromptController,
                localNetwork = localNetwork,
                appUpdateController = appUpdateController,
                sosContactEditor = SosContactEditor(settingsRepository, backgroundScope),
            )
        ).also { viewModel ->
            backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.uiState.collect {} }
        }
    }

    /** Its listener fires from the test's [MutableStateFlow], as the real journal fires its own. */
    private class FakeJournalReader(private val source: MutableStateFlow<JournalUsage>) : JournalReader {
        override val usage: JournalUsage get() = source.value
        private var listener: ((JournalUsage) -> Unit)? = null

        override fun setUsageListener(listener: ((JournalUsage) -> Unit)?) {
            this.listener = listener
        }

        fun notifyListener(next: JournalUsage) {
            listener?.invoke(next)
        }

        override fun listSessions(callback: (List<SessionListing>) -> Unit) = callback(emptyList())

        override fun export(request: ExportRequest, callback: (Result<File>) -> Unit) =
            callback(Result.failure(UnsupportedOperationException()))
    }

    private fun knownVehicle() = KnownVehicle(
        macAddress = mac,
        displayName = "Honda Forza 750",
        vehicleInfo = VehicleInformation(
            vehicleType = 0x01,
            displayCapability = byteArrayOf(0x01, 0x02),
            switchType = SwitchType.TYPE_B,
            categoryId = 0x01,
            seriesCode = "RH10",
            destinationId = DestinationId.EU
        )
    )

    @Test
    fun updateMuteActionEmitsNewState() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val viewModel = createViewModel(settingsRepository = settingsRepo)
        viewModel.sendIntent(SettingsUiIntent.UpdateSettings { it.copy(muteAction = MuteAction.MUTE_ALL) })
        assertEquals(MuteAction.MUTE_ALL, viewModel.uiState.value.settings.muteAction)
    }

    @Test
    fun deleteAiModelUnloadsEngineDeletesFileAndDisablesAiSetting() = runTest {
        val root = java.nio.file.Files.createTempDirectory("opensab-ai-del").toFile()
        val store = testModelStore(root, dispatcher = mainDispatcherRule.testDispatcher)
        val zipPayload = ByteArray(32) { 1 }.apply {
            this[0] = 0x50
            this[1] = 0x4B
            this[2] = 0x03
            this[3] = 0x04
        }
        store.importFrom("gemma.task") { java.io.ByteArrayInputStream(zipPayload) }
        val engine = com.opensab.domain.ai.FakeLocalAiEngine(
            initialState = com.opensab.domain.ai.AiModelState.Installed("gemma.task", 32L)
        )
        val settingsRepo = FakeSettingsRepository(
            AppSettings(ai = com.opensab.domain.ai.AiSettings(enabled = true))
        )
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            aiDirectory = root,
            localModelStore = store,
            localAiEngine = engine,
        )
        runCurrent()
        assertTrue(viewModel.uiState.value.aiModelState is com.opensab.domain.ai.AiModelState.Installed)

        viewModel.sendIntent(SettingsUiIntent.DeleteAiModel(ModelSlot.OFFICIAL))
        runCurrent()

        assertEquals(1, engine.unloadRequests)
        assertFalse(settingsRepo.getSettings().ai.enabled)
        assertEquals(com.opensab.domain.ai.AiModelState.NotInstalled, store.state.value)
        root.deleteRecursively()
    }

    // region AI models. The engine and the copy have threads of their own, so these wait in real time.

    private fun withAi(test: suspend TestScope.(LocalAiHarness) -> Unit) = runTest {
        val directory = java.nio.file.Files.createTempDirectory("opensab-ai-ops").toFile()
        LocalAiHarness(directory, FakeSettingsRepository()).use { test(it) }
        directory.deleteRecursively()
    }

    private fun TestScope.screenOf(ai: LocalAiHarness): SettingsViewModel = createViewModel(
        settingsRepository = ai.settings,
        sabSessions = ai.sabSessions,
        localAiEngine = ai.engine,
        localModelLibrary = ai.library,
        localModelCoordinator = ai.coordinator,
    )

    private fun SettingsViewModel.awaitState(what: String, condition: (SettingsUiState) -> Boolean): SettingsUiState =
        kotlinx.coroutines.runBlocking {
            kotlinx.coroutines.withTimeoutOrNull(5_000) { uiState.first(condition) }
        } ?: throw AssertionError("$what never happened")

    private fun SettingsViewModel.nextEvent(): SettingsUiEvent = kotlinx.coroutines.runBlocking {
        kotlinx.coroutines.withTimeout(5_000) { uiEvents.first() }
    }

    private val importPicked = SettingsUiIntent.ImportAiModel("content://picked")

    @Test
    fun aSecondSettingsScreenCannotDeleteDuringACopy() = withAi { ai ->
        val bytes = liteRtLmBytes(fill = 0x01)
        ai.installOfficial(bytes)
        val stream = GatedStream()
        ai.pick(stream)
        val held = ai.HeldTrial { "imported" in it }
        val first = screenOf(ai)
        val second = screenOf(ai)

        first.sendIntent(importPicked)
        stream.reading.reached()
        second.sendIntent(SettingsUiIntent.DeleteAiModel(ModelSlot.OFFICIAL))
        stream.release()
        held.asked.reached()
        second.sendIntent(SettingsUiIntent.DeleteAiModel(ModelSlot.OFFICIAL))
        held.reply.complete("Ok")

        val state = first.awaitState("the import") { it.aiOperation == null && it.aiModels.approved != null }
        assertEquals(ModelSlot.IMPORTED, state.aiModels.active)
        assertTrue(bytes.contentEquals(state.aiModels.official!!.file.readBytes()))
    }

    @Test
    fun aSecondSettingsScreenCanCancelTheCopy() = withAi { ai ->
        val stream = GatedStream()
        ai.pick(stream)
        val first = screenOf(ai)
        val second = screenOf(ai)
        first.sendIntent(importPicked)
        stream.reading.reached()
        for (screen in listOf(first, second)) {
            screen.awaitState("the copy") { it.aiOperation == ModelOperation.IMPORTING }
        }

        second.sendIntent(SettingsUiIntent.CancelAiModelImport)

        for (screen in listOf(first, second)) {
            assertNull(screen.awaitState("the end") { it.aiOperation == null }.aiModels.candidate)
        }
    }

    @Test
    fun importProblemsAreShownUntilTheNextAttempt() = withAi { ai ->
        val viewModel = screenOf(ai)
        ai.pick(ByteArray(64) { 0x42 })
        viewModel.sendIntent(importPicked)
        val failed = viewModel.awaitState("the refusal") { it.aiOperation == null && it.aiImportProblem != null }
        assertEquals(R.string.settings_ai_import_not_a_model, failed.aiImportProblem)

        val stream = GatedStream()
        ai.pick(stream)
        viewModel.sendIntent(importPicked)
        stream.reading.reached()

        assertNull(viewModel.uiState.value.aiImportProblem)
        stream.release()
        assertEquals(SettingsUiEvent.ShowToast(R.string.settings_ai_import_ok), viewModel.nextEvent())
    }

    @Test
    fun aChoiceThatCannotBeSavedIsSaidAndLeavesTheAiOn() = withAi { ai ->
        ai.installOfficial()
        ai.installApproved()
        ai.setAiEnabled(true)
        ai.failToSave()
        val viewModel = screenOf(ai)

        viewModel.sendIntent(SettingsUiIntent.UseAiModel(ModelSlot.OFFICIAL))

        assertEquals(SettingsUiEvent.ShowToast(R.string.settings_ai_change_not_saved), viewModel.nextEvent())
        assertTrue(ai.aiEnabled())
    }

    @Test
    fun cancellingIsHandledWhileTheCopyRuns() = withAi { ai ->
        val stream = GatedStream()
        ai.pick(stream)
        val viewModel = screenOf(ai)
        viewModel.sendIntent(importPicked)
        stream.reading.reached()

        viewModel.sendIntent(SettingsUiIntent.CancelAiModelImport)

        val state = viewModel.awaitState("the end") { it.aiOperation == null }
        assertNull(state.aiModels.candidate)
        assertNull(state.aiImportProblem)
    }

    @Test
    fun aConnectedBikeBlocksModelChanges() = withAi { ai ->
        val viewModel = screenOf(ai)
        val connected = SabSessionState.Connected(knownVehicle(), SecuritySession(mac, ByteArray(16)))
        val connecting = SabSessionState.Connecting(com.opensab.sab.session.ConnectionStep.NEGOTIATING_MTU)
        for ((state, blocked) in listOf(
            connecting to true,
            SabSessionState.Error(java.io.IOException()) to false,
            connected to true,
            SabSessionState.Disconnected to false,
        )) {
            ai.session.value = state
            assertEquals("$state", blocked, viewModel.uiState.value.aiChangesBlocked)
        }
    }

    @Test
    fun eachProblemHasItsText() = withAi { ai ->
        val viewModel = screenOf(ai)
        fun problemAfter(prepare: () -> Unit): Int? {
            prepare()
            viewModel.sendIntent(importPicked)
            return viewModel.awaitState("the refusal") { it.aiOperation == null && it.aiImportProblem != null }.aiImportProblem
        }
        val model = liteRtLmBytes()

        assertEquals(R.string.settings_ai_import_failed, problemAfter { ai.document = { throw java.io.IOException() } })
        assertEquals(R.string.settings_ai_import_not_a_model, problemAfter { ai.pick(ByteArray(64) { 0x42 }) })
        assertEquals(
            R.string.settings_ai_import_incomplete,
            problemAfter { ai.pick(java.io.ByteArrayInputStream(model), size = 200L) },
        )
        assertEquals(
            R.string.settings_ai_import_too_large,
            problemAfter { ai.pick(java.io.ByteArrayInputStream(model), size = 8_000_000_000L) },
        )
        assertEquals(
            R.string.settings_ai_incompatible_storage,
            problemAfter {
                ai.freeBytes = 1_000L
                ai.pick(model)
            },
        )

        viewModel.sendIntent(SettingsUiIntent.AiModelPickerMissing)
        assertEquals(R.string.settings_ai_import_no_picker, viewModel.uiState.value.aiImportProblem)
    }

    @Test
    fun aModelThatWasNotActivatedSaysWhy() {
        fun check(message: Int, prepare: (LocalAiHarness) -> Unit, during: (LocalAiHarness) -> Unit = {}) = withAi { ai ->
            ai.pick()
            prepare(ai)
            val viewModel = screenOf(ai)
            viewModel.sendIntent(importPicked)
            during(ai)
            assertEquals(SettingsUiEvent.ShowToast(message), viewModel.nextEvent())
        }
        check(R.string.settings_ai_import_saved, { ai ->
            ai.session.value = SabSessionState.Connecting(com.opensab.sab.session.ConnectionStep.NEGOTIATING_MTU)
        })
        check(R.string.settings_ai_model_low_memory_desc, { ai -> ai.availableRamBytes = 1_000L })
        check(R.string.settings_ai_import_not_activated, { ai ->
            ai.backend.onPrompt = { _, _ -> java.util.concurrent.CompletableFuture.completedFuture("") }
        })
        lateinit var held: LocalAiHarness.HeldTrial
        check(
            R.string.settings_ai_import_not_activated,
            prepare = { ai -> held = ai.HeldTrial { true } },
            during = { ai ->
                held.asked.reached()
                ai.engine.requestUnload()
            },
        )
        check(R.string.settings_ai_model_unsupported_desc, { ai ->
            ai.backend.onOpen = { throw UnsatisfiedLinkError("no library") }
        })
    }

    @Test
    fun theDocumentNeverReachesTheLog() {
        assertEquals("ImportAiModel", SettingsUiIntent.ImportAiModel("content://secret").toString())
    }

    // endregion

    @Test
    fun simulateAndCancelCrashAlertUpdatesUiStateWithoutSendingSms() = runTest {
        var smsSent = 0
        val controller = com.opensab.cluster.safety.CrashAlertController(
            alertScope = backgroundScope,
            smsSender = object : com.opensab.domain.message.SmsSender {
                override suspend fun send(recipientNumber: String, text: String): Boolean {
                    smsSent++
                    return true
                }
            },
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { com.opensab.domain.safety.CrashAlertSettings(countdownSeconds = 15) },
        )
        val viewModel = createViewModel(
            crashAlertController = controller,
            settingsRepository = FakeSettingsRepository(settingsWithContact),
            permissionStatusReader = FakePermissionStatusReader(fallback = PermissionStatus.GRANTED),
        )

        viewModel.sendIntent(SettingsUiIntent.SimulateCrashAlert)
        runCurrent()
        assertEquals(
            com.opensab.cluster.safety.CrashAlertState.Countdown(15, isSimulation = true),
            viewModel.uiState.value.crashAlertState,
        )

        viewModel.sendIntent(SettingsUiIntent.CancelCrashAlert(viewModel.uiState.value.crashAlert.runId!!))
        runCurrent()
        assertEquals(
            com.opensab.cluster.safety.CrashAlertState.Idle,
            viewModel.uiState.value.crashAlertState,
        )
        assertEquals(0, smsSent)
    }

    private val settingsWithContact = AppSettings(
        safety = com.opensab.domain.safety.CrashAlertSettings(enabled = true, emergencyContactPhone = "+34600111222")
    )

    @Test
    fun theSafeTestRefusesToPassWhatARealAlertCouldNotDo() = runTest {
        val controller = com.opensab.cluster.safety.CrashAlertController(
            alertScope = backgroundScope,
            smsSender = com.opensab.domain.message.MockSmsSender(),
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { com.opensab.domain.safety.CrashAlertSettings(countdownSeconds = 15) },
        )
        val permissions = FakePermissionStatusReader(fallback = PermissionStatus.GRANTED)
        val settings = FakeSettingsRepository(AppSettings())
        val viewModel = createViewModel(
            crashAlertController = controller,
            settingsRepository = settings,
            permissionStatusReader = permissions,
        )
        val events = mutableListOf<SettingsUiEvent>()
        backgroundScope.launch { viewModel.uiEvents.collect { events += it } }
        runCurrent()

        viewModel.sendIntent(SettingsUiIntent.SimulateCrashAlert)
        runCurrent()
        assertEquals(com.opensab.cluster.safety.CrashAlertState.Idle, controller.state.value)

        settings.updateSettings { it.copy(safety = settingsWithContact.safety.copy(emergencyContactPhone = "+")) }
        runCurrent()
        assertEquals(
            R.string.settings_hub_safety_no_contact,
            with(viewModel.uiState.value) { safetySummary(this.settings.safety.enabled, sosProblems, sosLocationGaps) },
        )
        viewModel.sendIntent(SettingsUiIntent.SimulateCrashAlert)
        runCurrent()
        assertEquals(com.opensab.cluster.safety.CrashAlertState.Idle, controller.state.value)

        settings.updateSettings { settingsWithContact }
        // Revoked behind the screen's back: the test reads it again.
        permissions.fallback = PermissionStatus.DENIED
        viewModel.sendIntent(SettingsUiIntent.SimulateCrashAlert)
        runCurrent()
        assertEquals(com.opensab.cluster.safety.CrashAlertState.Idle, controller.state.value)

        assertEquals(
            listOf<SettingsUiEvent>(
                SettingsUiEvent.ShowToast(R.string.settings_safety_test_no_contact),
                SettingsUiEvent.ShowToast(R.string.settings_safety_test_no_contact),
                SettingsUiEvent.ShowToast(R.string.settings_safety_test_no_sms),
            ),
            events,
        )
    }

    @Test
    fun theSmsPermissionIsReadWithTheRest() = runTest {
        val permissions = FakePermissionStatusReader(
            statuses = mapOf(PermissionId.SEND_SMS to PermissionStatus.GRANTED),
        )
        val viewModel = createViewModel(permissionStatusReader = permissions)
        assertTrue(viewModel.uiState.value.smsAllowed)

        permissions.statuses = emptyMap()
        viewModel.sendIntent(SettingsUiIntent.RefreshPermissions)
        runCurrent()
        assertFalse(viewModel.uiState.value.smsAllowed)
    }

    @Test
    fun theBatteryLimitIsReadWithTheRestAndStopsNothing() = runTest {
        val permissions = FakePermissionStatusReader(statuses = mapOf(PermissionId.SEND_SMS to PermissionStatus.GRANTED))
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(settingsWithContact),
            permissionStatusReader = permissions,
        )
        runCurrent()
        assertTrue(viewModel.uiState.value.batteryRestricted)
        assertEquals(emptyList<com.opensab.domain.safety.SosProblem>(), viewModel.uiState.value.sosProblems)

        permissions.statuses += mapOf(PermissionId.BATTERY_UNRESTRICTED to PermissionStatus.GRANTED)
        viewModel.sendIntent(SettingsUiIntent.RefreshPermissions)
        runCurrent()
        assertFalse(viewModel.uiState.value.batteryRestricted)
    }

    @Test
    fun answeringIsBlockedUntilTheRiderAllowsIt() = runTest {
        val permissions = FakePermissionStatusReader(
            statuses = mapOf(
                PermissionId.ANSWER_CALLS to PermissionStatus.DENIED,
                PermissionId.DRAW_OVERLAYS to PermissionStatus.DENIED
            )
        )
        val viewModel = createViewModel(permissionStatusReader = permissions)
        runCurrent()
        assertTrue(viewModel.uiState.value.answeringBlocked)

        permissions.statuses += mapOf(PermissionId.ANSWER_CALLS to PermissionStatus.GRANTED)
        viewModel.sendIntent(SettingsUiIntent.RefreshPermissions)
        runCurrent()
        assertFalse(viewModel.uiState.value.answeringBlocked)
    }

    @Test
    fun whatTheSosWouldNotSayIsReadAgainOnTheWayBackAndNeverStopsTheTest() = runTest {
        val controller = com.opensab.cluster.safety.CrashAlertController(
            alertScope = backgroundScope,
            smsSender = com.opensab.domain.message.MockSmsSender(),
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settingsWithContact.safety },
        )
        val permissions = FakePermissionStatusReader(statuses = mapOf(PermissionId.SEND_SMS to PermissionStatus.GRANTED))
        val viewModel = createViewModel(
            crashAlertController = controller,
            settingsRepository = FakeSettingsRepository(settingsWithContact),
            permissionStatusReader = permissions,
        )
        runCurrent()
        assertEquals(listOf(SosLocationGap.NOT_ALLOWED, SosLocationGap.TURNED_OFF), viewModel.uiState.value.sosLocationGaps)
        assertEquals(emptyList<com.opensab.domain.safety.SosProblem>(), viewModel.uiState.value.sosProblems)

        permissions.statuses += mapOf(
            PermissionId.LOCATION_WEATHER to PermissionStatus.GRANTED,
            PermissionId.LOCATION_SERVICES to PermissionStatus.GRANTED,
        )
        viewModel.sendIntent(SettingsUiIntent.RefreshPermissions)
        runCurrent()
        assertEquals(listOf(SosLocationGap.APPROXIMATE), viewModel.uiState.value.sosLocationGaps)

        viewModel.sendIntent(SettingsUiIntent.SimulateCrashAlert)
        runCurrent()
        assertTrue(controller.state.value is com.opensab.cluster.safety.CrashAlertState.Countdown)

        permissions.statuses += mapOf(PermissionId.LOCATION_RIDES to PermissionStatus.GRANTED)
        viewModel.sendIntent(SettingsUiIntent.RefreshPermissions)
        runCurrent()
        assertEquals(emptyList<SosLocationGap>(), viewModel.uiState.value.sosLocationGaps)
    }

    @Test
    fun saveTestAndDeleteGarageActionPersistsSettingsAndEncryptedToken() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        var testedToken: String? = null
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            garageWebhookClient = { _, token ->
                testedToken = token
                com.opensab.domain.garage.GarageTriggerResult.Success(200)
            },
            garageSecretStore = secretStore,
        )
        val action = com.opensab.domain.garage.GarageAction(
            id = "home-1",
            name = "Casa",
            url = "https://ha.local/api/webhook/garage",
        )

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(action, "secret-xyz"))
            runCurrent()
            assertEquals(SettingsUiEvent.ShowToast(R.string.settings_garage_saved_toast), awaitItem())
            assertEquals(listOf(action), settingsRepo.getSettings().garage.actions)
            assertEquals("secret-xyz", secretStore.getToken("home-1", action.url))

            viewModel.sendIntent(SettingsUiIntent.TestGarageAction(action))
            runCurrent()
            assertEquals(SettingsUiEvent.ShowToast(R.string.settings_garage_test_success), awaitItem())
            assertEquals("secret-xyz", testedToken)

            viewModel.sendIntent(SettingsUiIntent.DeleteGarageAction("home-1"))
            runCurrent()
            assertEquals(SettingsUiEvent.ShowToast(R.string.settings_garage_deleted_toast), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(settingsRepo.getSettings().garage.actions.isEmpty())
        assertNull(secretStore.getToken("home-1", action.url))
    }

    @Test
    fun editingGarageActionUpdatesInPlaceAndResetToDefaultsPurgesGarageTokens() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            garageSecretStore = secretStore,
        )
        val first = com.opensab.domain.garage.GarageAction(id = "g1", name = "Gate", url = "https://ha.local/1")
        val second = com.opensab.domain.garage.GarageAction(id = "g2", name = "Door", url = "https://ha.local/2")

        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(first, "tok-1"))
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(second, "tok-2"))
        runCurrent()

        val editedFirst = first.copy(name = "Main Gate")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(editedFirst, null))
        runCurrent()

        assertEquals(
            "Editing an existing action must preserve list order",
            listOf("g1", "g2"),
            settingsRepo.getSettings().garage.actions.map { it.id },
        )
        assertEquals("Main Gate", settingsRepo.getSettings().garage.actions.first().name)
        assertEquals("tok-1", secretStore.getToken("g1", editedFirst.url))

        viewModel.sendIntent(SettingsUiIntent.ResetSettingsToDefaults)
        runCurrent()
        assertTrue(settingsRepo.getSettings().garage.actions.isEmpty())
        assertNull("Resetting settings must purge stored garage tokens", secretStore.getToken("g1", first.url))
        assertNull("Resetting settings must purge stored garage tokens", secretStore.getToken("g2", second.url))
    }

    @Test
    fun concurrentGarageTestCancelsPreviousAndClearsTestingStateCleanly() = runTest {
        val gate1 = kotlinx.coroutines.CompletableDeferred<com.opensab.domain.garage.GarageTriggerResult>()
        val gate2 = kotlinx.coroutines.CompletableDeferred<com.opensab.domain.garage.GarageTriggerResult>()
        val a1 = com.opensab.domain.garage.GarageAction(id = "g1", name = "Gate 1", url = "https://ha.local/1")
        val a2 = com.opensab.domain.garage.GarageAction(id = "g2", name = "Gate 2", url = "https://ha.local/2")
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(garage = com.opensab.domain.garage.GarageSettings(actions = listOf(a1, a2)))
            ),
            garageWebhookClient = { action, _ ->
                if (action.id == "g1") gate1.await() else gate2.await()
            },
        )

        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(a1))
        runCurrent()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)

        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(a2))
        runCurrent()
        assertEquals("g2", viewModel.uiState.value.garageTestingActionId)

        // Completing the cancelled first gate must not prematurely clear testing state for g2.
        gate1.complete(com.opensab.domain.garage.GarageTriggerResult.Success(200))
        runCurrent()
        assertEquals("g2", viewModel.uiState.value.garageTestingActionId)

        gate2.complete(com.opensab.domain.garage.GarageTriggerResult.Success(200))
        runCurrent()
        assertNull(viewModel.uiState.value.garageTestingActionId)
    }

    @Test
    fun overlappingGarageTestForSameActionIdDoesNotClearActiveTestingState() = runTest {
        val firstStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val firstUnwindGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val secondGate = kotlinx.coroutines.CompletableDeferred<com.opensab.domain.garage.GarageTriggerResult>()
        var invocation = 0
        val sameAction = com.opensab.domain.garage.GarageAction(id = "g1", name = "Gate 1", url = "https://ha.local/1")
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(garage = com.opensab.domain.garage.GarageSettings(actions = listOf(sameAction)))
            ),
            garageWebhookClient = { _, _ ->
                if (++invocation == 1) {
                    firstStarted.complete(Unit)
                    try {
                        kotlinx.coroutines.awaitCancellation()
                    } finally {
                        // Simulate cancellation unwinding on another thread after the second run starts.
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            firstUnwindGate.await()
                        }
                    }
                } else {
                    secondGate.await()
                }
            },
        )

        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(sameAction))
        runCurrent()
        firstStarted.await()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)

        // Second click on the exact same action ID cancels the first run and starts a new one.
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(sameAction))
        runCurrent()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)

        // Now let the cancelled first run finish unwinding its finally block: it must NOT clear run 2's state.
        firstUnwindGate.complete(Unit)
        runCurrent()
        assertEquals(
            "Cancelled first run for the same action ID must not clear the second run's testing state",
            "g1",
            viewModel.uiState.value.garageTestingActionId,
        )

        secondGate.complete(com.opensab.domain.garage.GarageTriggerResult.Success(200))
        runCurrent()
        assertNull(viewModel.uiState.value.garageTestingActionId)
    }

    @Test
    fun saveGarageActionToStringRedactsBearerToken() {
        val action = com.opensab.domain.garage.GarageAction(
            id = "g1",
            name = "Home",
            url = "https://ha.local/webhook",
        )
        val withSecret = SettingsUiIntent.SaveGarageAction(action, "super-secret").toString()
        val withoutSecret = SettingsUiIntent.SaveGarageAction(action, null).toString()

        assertFalse("toString must never leak bearerToken: $withSecret", withSecret.contains("super-secret"))
        assertTrue("Expected <redacted> marker in $withSecret", withSecret.contains("<redacted>"))
        assertTrue("Expected null marker in $withoutSecret", withoutSecret.contains("bearerToken=null"))
    }

    @Test
    fun editingGarageActionWithDifferentOriginWithoutNewTokenRemovesStoredToken() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            garageSecretStore = secretStore,
        )
        val original = com.opensab.domain.garage.GarageAction(
            id = "g1",
            name = "Home",
            url = "https://ha.local:443/api/webhook/open",
        )
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(original, "tok-original"))
        runCurrent()
        assertEquals("tok-original", secretStore.getToken("g1", original.url))

        // Same normalized origin (default port omitted, uppercase host, different path) keeps token.
        val sameOriginEdit = original.copy(url = "HTTPS://HA.LOCAL/api/webhook/close")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(sameOriginEdit, null))
        runCurrent()
        assertEquals("tok-original", secretStore.getToken("g1", sameOriginEdit.url))

        // Different host without a new token MUST remove the stored token.
        val differentHostEdit = sameOriginEdit.copy(url = "https://attacker.example/api/webhook/close")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(differentHostEdit, null))
        runCurrent()
        assertNull("Token must be purged for old origin", secretStore.getToken("g1", sameOriginEdit.url))
        assertNull("Token must be absent for new origin", secretStore.getToken("g1", differentHostEdit.url))

        // Saving a new token for the new origin stores it, then changing port purges it again.
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(differentHostEdit, "tok-new"))
        runCurrent()
        assertEquals("tok-new", secretStore.getToken("g1", differentHostEdit.url))

        val differentPortEdit = differentHostEdit.copy(url = "https://attacker.example:8443/api/webhook/close")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(differentPortEdit, "   "))
        runCurrent()
        assertNull("Token must be purged for previous origin", secretStore.getToken("g1", differentHostEdit.url))
        assertNull("Token must be absent for new port origin", secretStore.getToken("g1", differentPortEdit.url))
    }

    @Test
    fun savingDeletingAndResettingGarageActionsDismissesPendingPromptAndCancelsActiveTest() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        var gate = kotlinx.coroutines.CompletableDeferred<com.opensab.domain.garage.GarageTriggerResult>()
        val promptController = com.opensab.cluster.garage.GaragePromptController(
            com.opensab.cluster.garage.garageGate(
                webhookClient = { _, _ -> com.opensab.domain.garage.GarageTriggerResult.Success(200) },
                secretStore = secretStore,
                cuePlayer = com.opensab.domain.audio.NoCuePlayer,
                scope = backgroundScope,
            )
        )
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            garageWebhookClient = { _, _ -> gate.await() },
            garageSecretStore = secretStore,
            garagePromptController = promptController,
        )
        val action = com.opensab.domain.garage.GarageAction(id = "g1", name = "Gate", url = "https://ha.local/1")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(action, "tok-1"))
        runCurrent()

        // 1. Edit cancels active test and dismisses pending prompt.
        promptController.present(action)
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(action))
        runCurrent()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)
        assertNotNull(promptController.activePrompt.value)

        val edited = action.copy(name = "Edited")
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(edited, null))
        runCurrent()
        assertNull(viewModel.uiState.value.garageTestingActionId)
        assertNull(promptController.activePrompt.value)

        // 2. Delete cancels active test and dismisses pending prompt.
        gate = kotlinx.coroutines.CompletableDeferred()
        promptController.present(edited)
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(edited))
        runCurrent()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)
        assertNotNull(promptController.activePrompt.value)

        viewModel.sendIntent(SettingsUiIntent.DeleteGarageAction("g1"))
        runCurrent()
        assertNull(viewModel.uiState.value.garageTestingActionId)
        assertNull(promptController.activePrompt.value)

        // 3. Reset cancels active test and dismisses pending prompt.
        gate = kotlinx.coroutines.CompletableDeferred()
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(action, "tok-1"))
        runCurrent()
        promptController.present(action)
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(action))
        runCurrent()
        assertEquals("g1", viewModel.uiState.value.garageTestingActionId)
        assertNotNull(promptController.activePrompt.value)

        viewModel.sendIntent(SettingsUiIntent.ResetSettingsToDefaults)
        runCurrent()
        assertNull(viewModel.uiState.value.garageTestingActionId)
        assertNull(promptController.activePrompt.value)
    }

    @Test
    fun aCancelPressedOnAnEarlierAlertDoesNotReachTheCurrentOne() = runTest {
        val controller = com.opensab.cluster.safety.CrashAlertController(
            alertScope = backgroundScope,
            smsSender = com.opensab.domain.message.MockSmsSender(),
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { com.opensab.domain.safety.CrashAlertSettings(countdownSeconds = 15) },
        )
        val viewModel = createViewModel(crashAlertController = controller)
        for (simulation in listOf(true, false)) {
            controller.startCountdown(isSimulation = simulation)
            runCurrent()
            val old = viewModel.uiState.value.crashAlert.runId!!
            controller.cancelShown()
            controller.startCountdown(isSimulation = simulation)
            runCurrent()

            viewModel.sendIntent(
                if (simulation) SettingsUiIntent.CancelSimulatedCrashAlert(old) else SettingsUiIntent.CancelCrashAlert(old)
            )
            runCurrent()

            assertEquals(
                com.opensab.cluster.safety.CrashAlertState.Countdown(15, isSimulation = simulation),
                viewModel.uiState.value.crashAlertState,
            )
            controller.cancelShown()
        }
    }

    /** Intents wait for each other, and some of them wait for the network or the disk. */
    @Test
    fun cancellingAnAlertDoesNotWaitForWhateverTheScreenIsDoing() = runTest {
        val controller = com.opensab.cluster.safety.CrashAlertController(
            alertScope = backgroundScope,
            smsSender = com.opensab.domain.message.MockSmsSender(),
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { settingsWithContact.safety },
        )
        val delegate = FakeSettingsRepository()
        val stuck = object : SettingsRepository by delegate {
            override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) =
                kotlinx.coroutines.awaitCancellation()
        }
        val viewModel = createViewModel(crashAlertController = controller, settingsRepository = stuck)
        controller.startCountdown()
        runCurrent()
        val drawn = viewModel.uiState.value.crashAlert.runId!!
        viewModel.sendIntent(SettingsUiIntent.UpdateSettings { it })
        runCurrent()

        viewModel.sendIntent(SettingsUiIntent.CancelCrashAlert(drawn))
        runCurrent()

        assertEquals(com.opensab.cluster.safety.CrashAlertState.Idle, controller.state.value)
    }

    @Test
    fun aProfileChangesOnlyWhatItsDialogShowed() = runTest {
        val mount = AppSettings(keepScreenOnWhileRiding = true, voiceVerbosity = VoiceVerbosity.STANDARD)
        val repository = HeldSettings(mount)
        val viewModel = createViewModel(settingsRepository = repository)
        repository.hold()
        viewModel.sendIntent(SettingsUiIntent.UpdateSettings { it.copy(keepScreenOnWhileRiding = false) })
        runCurrent()
        val shown = viewModel.uiState.value.settings
        assertTrue("the screen has not heard yet", shown.keepScreenOnWhileRiding)
        viewModel.sendIntent(SettingsUiIntent.ApplyRidingProfile(RidingProfile.MOUNT, shown))
        repository.release()
        runCurrent()
        assertFalse("it said nothing would change", viewModel.uiState.value.settings.keepScreenOnWhileRiding)
        assertEquals(RidingProfile.MOUNT, viewModel.uiState.value.settings.ridingProfile)
    }

    @Test
    fun whatChangesWithTheDialogOpenIsLeftAsTheRiderPutIt() = runTest {
        val repository = HeldSettings(AppSettings(voiceVerbosity = VoiceVerbosity.NONE))
        val viewModel = createViewModel(settingsRepository = repository)
        runCurrent()
        val shown = viewModel.uiState.value.settings
        viewModel.sendIntent(SettingsUiIntent.UpdateSettings { it.copy(voiceVerbosity = VoiceVerbosity.STANDARD) })
        viewModel.sendIntent(SettingsUiIntent.ApplyRidingProfile(RidingProfile.POCKET, shown))
        runCurrent()
        val settings = repository.getSettings()
        assertEquals("it was shown as staying silent", VoiceVerbosity.STANDARD, settings.voiceVerbosity)
        assertFalse("the rest was shown and is as it was", settings.keepScreenOnWhileRiding)
    }

    @Test
    fun cancelSimulatedCrashAlertDoesNotCancelRealCrashAlert() = runTest {
        val controller = com.opensab.cluster.safety.CrashAlertController(
            alertScope = backgroundScope,
            smsSender = object : com.opensab.domain.message.SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = com.opensab.domain.audio.NoCuePlayer,
            clockMillis = { testScheduler.currentTime },
            currentSettings = { com.opensab.domain.safety.CrashAlertSettings(countdownSeconds = 15) },
        )
        val viewModel = createViewModel(crashAlertController = controller)

        controller.startCountdown(isSimulation = false)
        runCurrent()
        assertEquals(
            com.opensab.cluster.safety.CrashAlertState.Countdown(15, isSimulation = false),
            viewModel.uiState.value.crashAlertState,
        )

        viewModel.sendIntent(SettingsUiIntent.CancelSimulatedCrashAlert(viewModel.uiState.value.crashAlert.runId!!))
        runCurrent()
        assertEquals(
            com.opensab.cluster.safety.CrashAlertState.Countdown(15, isSimulation = false),
            viewModel.uiState.value.crashAlertState,
        )

        viewModel.sendIntent(SettingsUiIntent.CancelCrashAlert(viewModel.uiState.value.crashAlert.runId!!))
        runCurrent()
        assertEquals(
            com.opensab.cluster.safety.CrashAlertState.Idle,
            viewModel.uiState.value.crashAlertState,
        )
    }

    @Test
    fun suspendedOrFailedOriginChangeSaveNeverExposesNewTokenToConcurrentConfirmOnOldOrigin() = runTest {
        val delegate = FakeSettingsRepository()
        var blockNextUpdate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var failNextUpdate = false
        val controlledRepo = object : SettingsRepository {
            override val settingsFlow = delegate.settingsFlow
            override suspend fun getSettings() = delegate.getSettings()
            override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) {
                blockNextUpdate?.let { gate ->
                    blockNextUpdate = null
                    gate.await()
                }
                if (failNextUpdate) {
                    failNextUpdate = false
                    throw java.io.IOException("Simulated settings persistence failure")
                }
                delegate.updateSettings(transform)
            }
            override suspend fun resetToDefaults() = delegate.resetToDefaults()
        }

        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        val webhookCalls = mutableListOf<Pair<String, String?>>()
        val promptController = com.opensab.cluster.garage.GaragePromptController(
            com.opensab.cluster.garage.garageGate(
                webhookClient = { action, token ->
                    webhookCalls += action.url to token
                    com.opensab.domain.garage.GarageTriggerResult.Success(200)
                },
                secretStore = secretStore,
                cuePlayer = com.opensab.domain.audio.NoCuePlayer,
                scope = backgroundScope,
                isActionStillValid = { prompted ->
                    val garage = controlledRepo.getSettings().garage
                    garage.enabled && garage.actions.any { it == prompted }
                },
            )
        )

        val viewModel = createViewModel(
            settingsRepository = controlledRepo,
            garageSecretStore = secretStore,
            garagePromptController = promptController,
        )
        val originAAction = com.opensab.domain.garage.GarageAction(
            id = "g1",
            name = "Gate",
            url = "https://origin-a.local/hook",
        )
        val originBAction = originAAction.copy(url = "https://origin-b.local/hook")

        viewModel.sendIntent(SettingsUiIntent.UpdateSettings { it.copy(garage = it.garage.copy(enabled = true)) })
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(originAAction, "tok-A"))
        runCurrent()
        assertEquals("tok-A", secretStore.getToken("g1", originAAction.url))

        // Present prompt for origin A, then start saving origin B + tok-B while updateSettings suspends & fails.
        promptController.present(originAAction)
        assertNotNull(promptController.activePrompt.value)

        val saveGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        blockNextUpdate = saveGate
        failNextUpdate = true
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(originBAction, "tok-B"))
        runCurrent()

        // Pending prompt must ALREADY be dismissed before settings save completes, and tok-B must NOT be written yet.
        assertNull("Pending prompt must be dismissed before settings save completes", promptController.activePrompt.value)
        assertNull("New origin token must not be written before settings persist", secretStore.getToken("g1", originBAction.url))

        // Even if a prompt for A fires concurrently during the suspended save, it can never see tok-B.
        promptController.present(originAAction)
        promptController.confirm()
        runCurrent()
        assertTrue(
            "Concurrent confirm on origin A must never receive origin B's token",
            webhookCalls.none { (_, token) -> token == "tok-B" },
        )

        // Now fail the suspended settings save: tok-B must never be stored and origin A's token remains intact.
        saveGate.complete(Unit)
        runCurrent()
        assertNull("Failed settings save must never write origin B's token", secretStore.getToken("g1", originBAction.url))
        assertEquals("Failed settings save must leave origin A's token intact", "tok-A", secretStore.getToken("g1", originAAction.url))
        assertEquals(originAAction.url, controlledRepo.getSettings().garage.actions.single().url)

        // Succeeding save removes origin A's token and writes origin B's token.
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(originBAction, "tok-B"))
        runCurrent()
        assertNull("Successful origin change must remove old origin's token", secretStore.getToken("g1", originAAction.url))
        assertEquals("tok-B", secretStore.getToken("g1", originBAction.url))
    }

    @Test
    fun staleTestGarageActionWithOldUrlAfterUpdateDoesNotSendNewTokenToOldOrigin() = runTest {
        val settingsRepo = FakeSettingsRepository()
        val secretStore = com.opensab.domain.garage.InMemoryGarageSecretStore()
        val sentRequests = mutableListOf<Pair<String, String?>>()
        val viewModel = createViewModel(
            settingsRepository = settingsRepo,
            garageWebhookClient = { action, token ->
                sentRequests += action.url to token
                com.opensab.domain.garage.GarageTriggerResult.Success(200)
            },
            garageSecretStore = secretStore,
        )
        val originAAction = com.opensab.domain.garage.GarageAction(
            id = "g1",
            name = "Gate",
            url = "https://origin-a.local/hook",
        )
        val originBAction = originAAction.copy(url = "https://origin-b.local/hook")

        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(originAAction, "tok-A"))
        viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(originBAction, "tok-B"))
        runCurrent()

        // Stale click carrying old URL A arrives after action was updated to B.
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(originAAction))
        runCurrent()

        assertTrue("Stale TestGarageAction with old URL must not fire webhook: $sentRequests", sentRequests.isEmpty())
        assertNull(viewModel.uiState.value.garageTestingActionId)

        // Testing with the current saved action B works and sends tok-B to B.
        viewModel.sendIntent(SettingsUiIntent.TestGarageAction(originBAction))
        runCurrent()
        assertEquals(listOf(originBAction.url to "tok-B"), sentRequests)
    }

    @Test
    fun garageIntentsNeverPrintTheUrlOrCoordinatesBecauseFailedIntentsAreLogged() {
        val action = com.opensab.domain.garage.GarageAction(
            id = "g1",
            name = "Gate",
            url = "http://my-house.lan:8123/hook",
            geofence = com.opensab.domain.garage.GarageGeofence(42.5, -8.5),
        )
        for (intent in listOf(SettingsUiIntent.SaveGarageAction(action, null), SettingsUiIntent.TestGarageAction(action))) {
            val text = intent.toString()
            assertTrue(text, text.contains("g1"))
            assertFalse(text, text.contains("my-house") || text.contains("42.5"))
        }
    }

    @Test
    fun savingALocalGarageActionAsksForLocalNetworkOnlyWhenItIsMissing() = runTest {
        var allowed = false
        val viewModel = createViewModel(localNetwork = { allowed })
        val saved = SettingsUiEvent.ShowToast(R.string.settings_garage_saved_toast)
        val local = com.opensab.domain.garage.GarageAction(id = "g1", name = "Gate", url = "http://ha.local:8123/hook")
        val remote = local.copy(id = "g2", url = "https://example.com/hook")

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(local, null))
            assertEquals(saved, awaitItem())
            assertEquals(SettingsUiEvent.RequestLocalNetwork, awaitItem())

            viewModel.sendIntent(SettingsUiIntent.LocalNetworkRequestFinished)
            assertEquals(SettingsUiEvent.ShowToast(R.string.settings_garage_local_network_denied), awaitItem())

            viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(remote, null))
            assertEquals(saved, awaitItem())
            allowed = true
            viewModel.sendIntent(SettingsUiIntent.SaveGarageAction(local, null))
            assertEquals(saved, awaitItem())
            runCurrent()
            expectNoEvents()
        }
    }

    @Test
    fun testingALocalGarageActionAsksForLocalNetworkAndRunsOnceGranted() = runTest {
        var allowed = false
        var sent = 0
        val action = com.opensab.domain.garage.GarageAction(id = "g1", name = "Gate", url = "https://home.example.com/hook")
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(garage = com.opensab.domain.garage.GarageSettings(actions = listOf(action)))
            ),
            garageWebhookClient = { _, _ ->
                if (allowed) {
                    sent++
                    com.opensab.domain.garage.GarageTriggerResult.Success(200)
                } else {
                    com.opensab.domain.garage.GarageTriggerResult.Failure(
                        com.opensab.domain.garage.GarageFailureReason.LOCAL_NETWORK_DENIED
                    )
                }
            },
            localNetwork = { allowed },
        )

        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.TestGarageAction(action))
            assertEquals(SettingsUiEvent.RequestLocalNetwork, awaitItem())
            assertEquals(0, sent)

            allowed = true
            viewModel.sendIntent(SettingsUiIntent.LocalNetworkRequestFinished)
            assertEquals(SettingsUiEvent.ShowToast(R.string.settings_garage_test_success), awaitItem())

            // A second result has no test left to run.
            viewModel.sendIntent(SettingsUiIntent.LocalNetworkRequestFinished)
            runCurrent()
            expectNoEvents()
            assertEquals(1, sent)
        }
    }

    @Test
    fun garageTestWithALostAnswerTellsTheRiderToCheckTheDoor() = runTest {
        val action = com.opensab.domain.garage.GarageAction(id = "g1", name = "Gate", url = "https://example.com/hook")
        val viewModel = createViewModel(
            settingsRepository = FakeSettingsRepository(
                AppSettings(garage = com.opensab.domain.garage.GarageSettings(actions = listOf(action)))
            ),
            garageWebhookClient = { _, _ ->
                com.opensab.domain.garage.GarageTriggerResult.Failure(
                    com.opensab.domain.garage.GarageFailureReason.ANSWER_LOST
                )
            },
        )
        viewModel.uiEvents.test {
            viewModel.sendIntent(SettingsUiIntent.TestGarageAction(action))
            assertEquals(SettingsUiEvent.ShowToast(R.string.settings_garage_test_uncertain), awaitItem())
        }
    }
}
