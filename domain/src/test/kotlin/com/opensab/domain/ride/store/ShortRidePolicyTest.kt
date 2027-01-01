package com.opensab.domain.ride.store

import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.RideDistanceUnit
import com.opensab.domain.settings.RideMinimumDistance
import com.opensab.domain.settings.RideSettings
import com.opensab.domain.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class ShortRidePolicyTest {

    private val short = RideSettings(minimumDistance = RideMinimumDistance.SHORT)

    @Test
    fun itSaysWhatTheSettingsSayNow() = runTest {
        val settings = FakeSettingsRepository()
        val policy = shortRidePolicy(settings) { false }
        assertEquals(ShortRidePolicy.KeepAll, policy())

        settings.updateSettings { it.copy(rides = short) }
        assertEquals(ShortRidePolicy.AtLeast(5_000.0, 900_000), policy())

        settings.updateSettings { it.copy(rides = short.copy(distanceUnit = RideDistanceUnit.MILES)) }
        assertEquals(4_828.032, (policy() as ShortRidePolicy.AtLeast).minimumMeters, 0.001)

        settings.updateSettings { it.copy(rides = RideSettings()) }
        assertEquals(ShortRidePolicy.KeepAll, policy())
    }

    @Test
    fun aRestoreUnderWaySettlesNothing() = runTest {
        val settings = FakeSettingsRepository(AppSettings(rides = short))
        assertEquals(ShortRidePolicy.Unsettled, shortRidePolicy(settings) { true }())

        val readBefore = settings.readCount
        assertEquals("it began while reading", ShortRidePolicy.Unsettled, shortRidePolicy(settings) { settings.readCount > readBefore }())
    }

    private fun failing(failure: Exception) = object : SettingsRepository by FakeSettingsRepository() {
        override suspend fun getSettings(): AppSettings = throw failure
    }

    @Test
    fun settingsThatCannotBeReadSettleNothing() = runTest {
        assertEquals(ShortRidePolicy.Unsettled, shortRidePolicy(failing(IOException("unreadable"))) { false }())

        try {
            shortRidePolicy(failing(CancellationException("over"))) { false }()
            fail("a cancellation is not an answer")
        } catch (_: CancellationException) {
        }
    }
}
