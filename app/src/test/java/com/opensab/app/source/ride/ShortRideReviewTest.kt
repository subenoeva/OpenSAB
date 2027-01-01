package com.opensab.app.source.ride

import com.opensab.domain.ride.store.RideCommand
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.RideMinimumDistance
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShortRideReviewTest {

    @Test
    fun aNewMinimumIsToldWhoeverSetsIt() = runTest {
        val settings = FakeSettingsRepository()
        settings.updateSettings { it.copy(rides = it.rides.copy(minimumDistance = RideMinimumDistance.SHORT)) }
        val told = mutableListOf<RideCommand>()
        ShortRideReview(settings, { told += it }, backgroundScope).start()
        runCurrent()
        assertEquals("what it was before the app started is not known", listOf(RideCommand.ReviewTrials), told)

        settings.updateSettings { it.copy(rides = it.rides.copy(mergeWindowMinutes = 30), autoConnect = false) }
        runCurrent()
        assertEquals(1, told.size)

        settings.updateSettings { it.copy(rides = it.rides.copy(minimumDistance = RideMinimumDistance.OFF)) }
        runCurrent()
        assertEquals(listOf(RideCommand.ReviewTrials, RideCommand.ReviewTrials), told)
    }
}
