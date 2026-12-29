package com.opensab.app.e2e

import com.opensab.app.ui.MainDispatcherRule
import com.opensab.app.ui.dashboard.DashboardUiIntent
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageSettings
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.settings.HoldDownAction
import com.opensab.domain.settings.RootMenuEntry
import com.opensab.sab.protocol.assignment.FunctionId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The garage from the handlebar, from the stored settings to the bytes the cluster receives. */
@OptIn(ExperimentalCoroutinesApi::class)
class GarageOnDemandE2eTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val testScope = TestScope(UnconfinedTestDispatcher())

    private val door = GarageAction(id = "door", name = "Front door", url = "https://ha.local/door")
    private val gate = GarageAction(id = "gate", name = "Street gate", url = "https://ha.local/gate")

    private suspend fun TestScope.connected(
        garage: GarageSettings,
        holdDown: HoldDownAction = HoldDownAction.MUTE
    ): SessionHarness {
        val harness = SessionHarness(backgroundScope)
        harness.settings.updateSettings { it.copy(garage = garage, holdDownAction = holdDown) }
        harness.connect().getOrThrow()
        harness.handOverScreen()
        return harness
    }

    private suspend fun TestScope.press(harness: SessionHarness, vararg keys: FunctionId) = keys.forEach {
        harness.btu.press(it)
        runCurrent()
    }

    private fun SessionHarness.shows(text: String) = btu.baseFrames().last().payload.containsAscii(text)

    private fun SessionHarness.trail() = engine.stack.snapshot().map { it.name }

    @Test
    fun `the rider picks the second webhook, fires it once and sees how it went`() = testScope.runTest {
        val harness = connected(GarageSettings(actions = listOf(door, gate), inRootMenu = true))
        val answer = CompletableDeferred<GarageTriggerResult>()
        harness.garageAnswer = { answer.await() }

        press(harness, *Array(RootMenuEntry.GARAGE.ordinal) { FunctionId.NEXT })
        assertTrue(harness.shows("Garage"))
        press(harness, FunctionId.SELECT, FunctionId.NEXT)
        assertTrue(harness.shows("Street gate"))
        assertTrue(harness.garageRequests.isEmpty())

        press(harness, FunctionId.SELECT, FunctionId.SELECT)
        val sending = harness.btu.baseFrames().last().payload

        // Leaving and coming back does not open a way to send it twice.
        press(harness, FunctionId.BACK, FunctionId.SELECT, FunctionId.SELECT)
        assertEquals(listOf(gate), harness.garageRequests)

        answer.complete(GarageTriggerResult.Success(200))
        runCurrent()
        assertTrue(harness.shows("Street gate"))
        assertFalse("the result has to look different from sending", sending.contentEquals(harness.btu.baseFrames().last().payload))

        advanceTimeBy(3_000)
        runCurrent()
        press(harness, FunctionId.SELECT)
        assertEquals(listOf(gate, gate), harness.garageRequests)
    }

    @Test
    fun `webhooks without the switch leave the carousel as it was`() = testScope.runTest {
        val harness = connected(GarageSettings(enabled = true, actions = listOf(door)))

        press(harness, *Array(8) { FunctionId.NEXT })

        assertFalse(harness.shows("Garage"))
    }

    @Test
    fun `holding down opens the garage without firing it`() = testScope.runTest {
        val harness = connected(GarageSettings(actions = listOf(door)), HoldDownAction.GARAGE)

        press(harness, FunctionId.VOLUME_MUTE, FunctionId.VOLUME_MUTE)

        assertEquals(listOf("RootMenu", "GarageMenu"), harness.trail())
        assertTrue(harness.garageRequests.isEmpty())
    }

    @Test
    fun `holding down swaps music and navigation`() = testScope.runTest {
        val harness = connected(GarageSettings(), HoldDownAction.SWITCH_MUSIC_NAVIGATION)

        press(harness, FunctionId.VOLUME_MUTE)
        val first = harness.trail()
        press(harness, FunctionId.VOLUME_MUTE)
        val second = harness.trail()

        assertTrue("$first", first.last().startsWith("Music"))
        assertEquals(listOf("RootMenu", "NavMenu"), second)
    }

    /** With the garage left out of the menu of the cluster, which says nothing about the phone. */
    @Test
    fun `the phone opens the door once, and not with the next session`() = runTest(mainDispatcherRule.testDispatcher) {
        val harness = connected(GarageSettings(actions = listOf(door), inRootMenu = false))
        val dashboard = harness.dashboardViewModel()
        backgroundScope.launch { dashboard.uiState.collect {} }
        runCurrent()
        val held = requireNotNull(dashboard.uiState.value.garage?.offer)
        assertTrue(harness.garageRequests.isEmpty())

        repeat(2) { dashboard.sendIntent(DashboardUiIntent.ConfirmGarage(held)) }
        runCurrent()
        assertEquals(listOf(door), harness.garageRequests)

        advanceTimeBy(3_000L)
        val before = requireNotNull(dashboard.uiState.value.garage?.offer)
        harness.garageGate.close()
        runCurrent()
        assertEquals(null, dashboard.uiState.value.garage)
        harness.garageGate.open(backgroundScope)
        runCurrent()
        dashboard.sendIntent(DashboardUiIntent.ConfirmGarage(before))
        runCurrent()
        assertEquals(1, harness.garageRequests.size)
    }
}
