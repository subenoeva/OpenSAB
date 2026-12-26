package com.opensab.app.ui

import com.opensab.app.ui.navigation.AppRoute
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Reading DataStore is asynchronous, so the initial answer is "I do not know yet": composing
 * `NavDisplay` with `Scan` and correcting afterwards would flash the scan screen on every first run.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppStartViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private var isQuiet = true

    private fun createViewModel(repository: SettingsRepository) =
        mainDispatcherRule.register(AppStartViewModel(repository) { isQuiet })

    /**
     * A repository whose one-shot read hangs until it is let go — which is what reading DataStore
     * looks like from here, and what the in-memory double cannot show: on an unconfined dispatcher
     * a fake answers before the constructor has returned, so it would prove the opposite of this.
     */
    private class GatedSettingsRepository(
        private val settings: AppSettings = AppSettings()
    ) : SettingsRepository {

        private val gate = CompletableDeferred<Unit>()

        override val settingsFlow: Flow<AppSettings> = MutableStateFlow(settings)

        override suspend fun getSettings(): AppSettings {
            gate.await()
            return settings
        }

        override suspend fun updateSettings(transform: (AppSettings) -> AppSettings) = Unit

        override suspend fun resetToDefaults() = Unit

        fun release() {
            gate.complete(Unit)
        }
    }

    @Test
    fun `should not decide a route before the flag is read`() = runTest {
        val repository = GatedSettingsRepository()
        val viewModel = createViewModel(repository)
        runCurrent()

        assertNull("a route guessed before the flag is read is a route that flashes", viewModel.startRoute.value)

        repository.release()
        runCurrent()

        assertEquals(AppRoute.Setup, viewModel.startRoute.value)
    }

    @Test
    fun `should open the setup assistant until it is done with`() = runTest {
        val repository = FakeSettingsRepository(AppSettings(setupSeen = false))
        val viewModel = createViewModel(repository)
        runCurrent()

        assertEquals(AppRoute.Setup, viewModel.startRoute.value)
    }

    /** It opens itself once, whatever was left undone. */
    @Test
    fun `should go straight to the scan screen once the assistant has been seen`() = runTest {
        val repository = FakeSettingsRepository(AppSettings(setupSeen = true))
        val viewModel = createViewModel(repository)
        runCurrent()

        assertEquals(AppRoute.Scan, viewModel.startRoute.value)
    }

    @Test
    fun `should wait for another time with a motorcycle, an alert or a call`() = runTest {
        isQuiet = false
        val repository = FakeSettingsRepository()
        val viewModel = createViewModel(repository)
        runCurrent()

        assertEquals(AppRoute.Scan, viewModel.startRoute.value)
        assertFalse("and it is still to come", repository.getSettings().setupSeen)
    }

    @Test
    fun `should bring back an open assistant only at a quiet moment, whether or not it has been seen`() = runTest {
        for (seen in listOf(false, true)) for (quiet in listOf(false, true)) {
            isQuiet = quiet
            val viewModel = createViewModel(FakeSettingsRepository(AppSettings(setupSeen = seen)))
            runCurrent()
            assertEquals("seen $seen", quiet, viewModel.restoresSetup)

            viewModel.onNavigationRestored()
            assertTrue("a rotation leaves alone what the rider opened since", viewModel.restoresSetup)
        }
    }

    @Test
    fun `should read the flag once per process`() = runTest {
        val repository = FakeSettingsRepository(AppSettings(setupSeen = true))
        createViewModel(repository)
        runCurrent()

        assertEquals(1, repository.readCount)
    }

    /**
     * The flag is captured, not observed: the assistant writes it as it is done, and leaves by itself.
     */
    @Test
    fun `should not move the rider when the flag changes mid session`() = runTest {
        val repository = FakeSettingsRepository(AppSettings(setupSeen = false))
        val viewModel = createViewModel(repository)
        runCurrent()
        assertEquals(AppRoute.Setup, viewModel.startRoute.value)

        repository.set { it.copy(setupSeen = true) }
        runCurrent()

        assertEquals(AppRoute.Setup, viewModel.startRoute.value)
    }
}
