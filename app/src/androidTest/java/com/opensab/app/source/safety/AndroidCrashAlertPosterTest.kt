package com.opensab.app.source.safety

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.opensab.cluster.safety.AlertRunId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidCrashAlertPosterTest {

    private val poster = AndroidCrashAlertPoster(ApplicationProvider.getApplicationContext())

    @Test
    fun everyAlertHasItsOwnCancelAndKeepsItThroughItsTicks() {
        val first = poster.cancelIntent(AlertRunId("first"), isSimulation = false)

        assertEquals(first, poster.cancelIntent(AlertRunId("first"), isSimulation = false))
        assertNotEquals(first, poster.cancelIntent(AlertRunId("second"), isSimulation = false))
    }
}
