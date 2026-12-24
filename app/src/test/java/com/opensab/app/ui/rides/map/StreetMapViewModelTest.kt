package com.opensab.app.ui.rides.map

import com.opensab.app.ui.MainDispatcherRule
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.RideMapLayer
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class StreetMapViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun `a phone that cannot draw the streets keeps to its own trace`() = runTest {
        val settings = FakeSettingsRepository(AppSettings().let { it.copy(rides = it.rides.copy(streetMap = true, mapLayer = RideMapLayer.SATELLITE)) })

        for (isAvailable in listOf(true, false)) {
            val viewModel = StreetMapViewModel(settings) { isAvailable }
            backgroundScope.launch(mainDispatcherRule.testDispatcher) { viewModel.choice.collect {} }
            assertEquals(MapChoice(isAvailable, RideMapLayer.SATELLITE), viewModel.choice.value)
        }
    }
}
