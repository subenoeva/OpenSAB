package com.opensab.app.di

import com.opensab.cluster.garage.GarageRoute
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageHttpMethod
import com.opensab.domain.garage.GarageSettings
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.domain.settings.AppSettings
import com.opensab.domain.settings.FakeSettingsRepository
import com.opensab.domain.settings.SettingsRepository
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SessionOrigin
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GarageModuleTest {

    private val door = GarageAction(id = "door", name = "Door", url = "https://ha.local/door")
    private val gate = GarageAction(id = "gate", name = "Gate", url = "https://ha.local/gate")

    /** What reaches the webhook when [stored] is saved and the settings flow still says [door] and [gate]. */
    private suspend fun TestScope.sentWith(
        stored: List<GarageAction>,
        route: GarageRoute,
        promptsOn: Boolean = true
    ): List<GarageAction> {
        val saved = FakeSettingsRepository()
        saved.updateSettings { it.copy(garage = GarageSettings(enabled = promptsOn, actions = stored)) }
        val lagging = object : SettingsRepository by saved {
            override val settingsFlow: Flow<AppSettings> =
                flowOf(AppSettings(garage = GarageSettings(actions = listOf(door, gate))))
        }
        val sent = mutableListOf<GarageAction>()
        val gate = GarageModule.garageExecutionGate(
            { action, _ ->
                sent += action
                GarageTriggerResult.Success(200)
            },
            InMemoryGarageSecretStore(),
            NoCuePlayer,
            lagging,
            clockMillis = { testScheduler.currentTime }
        )
        runCurrent()
        gate.onSessionStarted(
            SabSession(
                id = 1,
                macAddress = "AA:BB:CC:DD:EE:FF",
                origin = SessionOrigin.RECEIVER,
                parent = backgroundScope.coroutineContext,
                stallThreshold = null,
                onCloseRequested = { _, _ -> }
            )
        )
        gate.submit(requireNotNull(gate.present(route, door)))
        runCurrent()
        return sent
    }

    @Test
    fun `a door already saved as something else is not sent even if the flow has not caught up`() = runTest {
        val changes = listOf(
            listOf(door.copy(url = "https://ha.local/other"), gate),
            listOf(door.copy(method = GarageHttpMethod.GET), gate),
            listOf(door.copy(body = "other"), gate),
            listOf(gate)
        )

        for (route in GarageRoute.entries) for (now in changes) {
            assertEquals("$route, $now", emptyList<GarageAction>(), sentWith(now, route))
        }
    }

    /** `garage.enabled` governs only the proximity prompts. */
    @Test
    fun `with the prompts switched off only the menu sends`() = runTest {
        val stored = listOf(door, gate)
        assertEquals(listOf(door), sentWith(stored, GarageRoute.MENU, promptsOn = false))
        assertEquals(emptyList<GarageAction>(), sentWith(stored, GarageRoute.PROMPT, promptsOn = false))
        assertEquals(listOf(door), sentWith(stored, GarageRoute.PROMPT))
    }
}
