package com.opensab.app.ui.navigation

import androidx.lifecycle.SavedStateHandle
import com.opensab.app.source.ride.IdleRideRecorder
import com.opensab.app.source.update.AppUpdateController
import com.opensab.app.ui.HeldSettings
import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.rides.FakeRideLibrary
import com.opensab.app.ui.riding.RidingCoordinator
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.cluster.safety.CrashAlertController
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.RidingProfile
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.domain.update.AppReleaseInfo
import com.opensab.domain.update.AppUpdateDownloader
import com.opensab.domain.update.AppUpdateRepository
import com.opensab.domain.update.AppVersion
import com.opensab.domain.update.FakeAppUpdateStore
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** The question about the riding profile, asked over the scan. */
@OptIn(ExperimentalCoroutinesApi::class)
class MainTabsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private fun TestScope.asking(settings: HeldSettings): MainTabsViewModel {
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
                sessions, IdleRideRecorder.create(), settings, updates, FakeRideLibrary(),
                RidingCoordinator(sessions, ProjectionMirror(), settings, crash), SavedStateHandle(),
            )
        )
        backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.profileQuestion.collect {} }
        runCurrent()
        return viewModel
    }

    /** Accepted a profile that could not speak of the automatic opening, so it is asked once more. */
    private val mount = AppSettings(
        permissionsIntroSeen = true, ridingProfile = RidingProfile.MOUNT, ridingProfileAsked = true, voiceVerbosity = VoiceVerbosity.STANDARD,
    )

    @Test
    fun acceptingChangesWhatWasShown() = runTest {
        val settings = HeldSettings(mount)
        val viewModel = asking(settings)
        viewModel.acceptProfile(RidingProfile.MOUNT, viewModel.profileQuestion.value!!)
        assertTrue(settings.getSettings().autoOpenRiding)
        assertNull("and is not asked again", viewModel.profileQuestion.value)
    }

    @Test
    fun whatWasTurnedOffBeforeTheQuestionHeardOfItStaysOff() = runTest {
        val settings = HeldSettings(mount)
        val viewModel = asking(settings)
        settings.hold()
        settings.updateSettings { it.copy(keepScreenOnWhileRiding = false) }
        val shown = viewModel.profileQuestion.value!!
        assertTrue("it has not heard yet", shown.keepScreenOnWhileRiding)
        viewModel.acceptProfile(RidingProfile.MOUNT, shown)
        settings.release()
        assertFalse("it was not shown to change", settings.getSettings().keepScreenOnWhileRiding)
        assertTrue("and this was", settings.getSettings().autoOpenRiding)
    }

    @Test
    fun whatChangesWithTheQuestionOpenIsLeftAsTheRiderPutIt() = runTest {
        val settings = HeldSettings(AppSettings(permissionsIntroSeen = true, voiceVerbosity = VoiceVerbosity.NONE))
        val viewModel = asking(settings)
        val shown = viewModel.profileQuestion.value!!
        settings.updateSettings { it.copy(voiceVerbosity = VoiceVerbosity.ADVANCED) }
        viewModel.acceptProfile(RidingProfile.MOUNT, shown)
        assertEquals("it was shown as staying silent", VoiceVerbosity.ADVANCED, settings.getSettings().voiceVerbosity)
        assertTrue(settings.getSettings().autoOpenRiding)
    }

    @Test
    fun skippingKeepsEverything() = runTest {
        val settings = HeldSettings(mount)
        val viewModel = asking(settings)
        viewModel.skipProfileQuestion()
        assertEquals(mount.copy(autoOpenOffered = true), settings.getSettings())
        assertNull(viewModel.profileQuestion.value)
    }
}
