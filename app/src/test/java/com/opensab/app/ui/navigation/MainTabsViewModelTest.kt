package com.opensab.app.ui.navigation

import com.opensab.app.source.ride.IdleRideRecorder
import com.opensab.app.source.update.AppUpdateController
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.app.ui.rides.FakeRideLibrary
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.ride.Fix
import com.opensab.domain.ride.LiveRideStatus
import com.opensab.domain.ride.RideHaltCause
import com.opensab.domain.ride.RideRecorder
import com.opensab.domain.ride.RideSessionInfo
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.update.AppReleaseInfo
import com.opensab.domain.update.AppUpdateDownloader
import com.opensab.domain.update.AppUpdateRepository
import com.opensab.domain.update.AppVersion
import com.opensab.domain.update.FakeAppUpdateStore
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainTabsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun TestScope.watching(settings: FakeSettingsRepository, recorder: RideRecorder = IdleRideRecorder.create()): MainTabsViewModel {
        val sessions = object : SabSessions {
            override val state = MutableStateFlow<SabSessionState>(SabSessionState.Disconnected)
        }
        val crash = CrashAlertController(
            alertScope = backgroundScope,
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = true
            },
            cuePlayer = NoCuePlayer,
            currentSettings = { CrashAlertSettings() },
            clockMillis = { 0L },
        )
        val updates = AppUpdateController(
            repository = object : AppUpdateRepository {
                override suspend fun checkForUpdate() = Result.success(null)
            },
            downloader = object : AppUpdateDownloader {
                override suspend fun download(release: AppReleaseInfo, onProgress: (Long, Long) -> Unit, onVerifying: () -> Unit) =
                    Result.failure<File>(UnsupportedOperationException())
            },
            settingsRepository = settings,
            installedVersion = AppVersion(1, 0, 2),
            scope = backgroundScope,
            store = FakeAppUpdateStore(),
        )
        val viewModel = mainDispatcherRule.register(
            MainTabsViewModel(
                sessions, recorder, settings, updates, FakeRideLibrary(),
            )
        )
        backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.setup.collect {} }
        backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.rideChip.collect {} }
        backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.badges.collect {} }
        runCurrent()
        return viewModel
    }

    @Test
    fun aRideThatStopsReachesTheChip() = runTest {
        val recorder = IdleRideRecorder.create(RideSettings())
        val viewModel = watching(FakeSettingsRepository(), recorder)
        recorder.start(backgroundScope, RideSessionInfo(sessionId = 1, vehicleAddress = null, vehicleName = null))
        runCurrent()
        assertEquals("idle", viewModel.rideChip.value.live?.segmentId)
        assertNull(viewModel.rideChip.value.halted)

        recorder.endAndSave()
        runCurrent()
        assertNull(viewModel.rideChip.value.live)
        assertEquals(RideHaltCause.RIDER, viewModel.rideChip.value.halted?.cause)
    }

    @Test
    fun aPausedRideHasNoRecordingDot() = runTest {
        val fix = Fix(timeMillis = 1_000, latitude = 42.5, longitude = -8.8, horizontalAccuracyMeters = 5.0)
        val recorder = IdleRideRecorder.create(RideSettings(), located = true) { flow { emit(fix); awaitCancellation() } }
        val viewModel = watching(FakeSettingsRepository(), recorder)
        recorder.start(backgroundScope, RideSessionInfo(sessionId = 1, vehicleAddress = null, vehicleName = null))
        runCurrent()
        assertEquals(true, viewModel.badges.value.recording)

        recorder.pause()
        runCurrent()
        assertEquals(false, viewModel.badges.value.recording)
        assertEquals(LiveRideStatus.PAUSED, viewModel.rideChip.value.live?.status)
    }

    @Test
    fun theAssistantIsDueUntilItIsDoneWith() = runTest {
        val settings = FakeSettingsRepository()
        val viewModel = watching(settings)
        assertEquals(SetupProgress(isDue = true, isHalfway = false), viewModel.setup.value)
        settings.updateSettings { it.copy(setupPage = "CALLS") }
        assertEquals("the motorcycle put it aside", SetupProgress(isDue = true, isHalfway = true), viewModel.setup.value)
        settings.updateSettings { it.copy(setupSeen = true) }
        assertEquals("left for later", SetupProgress(isDue = false, isHalfway = true), viewModel.setup.value)
    }
}
