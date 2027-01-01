package com.opensab.app.e2e

import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app, the cluster and the voice, each in its language, from the setting to the wire. */
@OptIn(ExperimentalCoroutinesApi::class)
class LanguageSplitE2eTest {

    private suspend fun TestScope.ride(harness: SessionHarness) {
        harness.connect().getOrThrow()
        harness.handOverScreen()
        runCurrent()
    }

    private val SessionHarness.bases get() = btu.baseFrames().size
    private fun SessionHarness.paints(words: String) = btu.baseFrames().last().payload.containsUtf8(words)

    @Test
    fun `the page follows the app when the cluster does`() = runTest {
        lateinit var harness: SessionHarness
        harness = SessionHarness(
            backgroundScope,
            clusterResolver = ClusterTextResolver { token ->
                if (token != ClusterToken.HEADER_WEATHER) token.name
                else if (harness.appLanguage.state.value.effective == "es") "Tiempo" else "Weather"
            },
        )
        ride(harness)
        assertTrue(harness.paints("Weather"))
        val before = harness.bases

        harness.appLanguage.choose("es")
        runCurrent()

        assertEquals(before + 1, harness.bases)
        assertTrue(harness.paints("Tiempo"))
    }

    @Test
    fun `a cluster with its own language does not hear about the app`() = runTest {
        val harness = SessionHarness(backgroundScope)
        harness.settings.set { it.copy(clusterLanguageTag = "it") }
        ride(harness)
        val before = harness.bases

        harness.appLanguage.choose("es")
        runCurrent()

        assertEquals(before, harness.bases)
    }
}
