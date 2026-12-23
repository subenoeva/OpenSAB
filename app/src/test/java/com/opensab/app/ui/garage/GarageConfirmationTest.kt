package com.opensab.app.ui.garage

import com.opensab.app.ui.riding.holdRemaining
import com.opensab.cluster.garage.GarageRoute
import com.opensab.cluster.garage.GarageStatus
import com.opensab.cluster.garage.garageGate
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageFailureReason
import com.opensab.domain.garage.GarageGeofence
import com.opensab.domain.garage.GarageTriggerResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GarageConfirmationTest {

    private val door = GarageAction("door", "Door", "https://ha.local/secret", body = "body", geofence = GarageGeofence(1.0, 2.0, 150))
    private val street = GarageAction("street", "Street", "https://ha.local/street")

    private val actions = MutableStateFlow(listOf(door))
    private val alert = MutableStateFlow<CrashAlertState>(CrashAlertState.Idle)
    private val call = MutableStateFlow<CallInfo?>(null)
    private val sent = mutableListOf<GarageAction>()
    private var answer: suspend () -> GarageTriggerResult = { GarageTriggerResult.Success(200) }
    private var saved = emptyList<GarageAction>()
    private var now = 0L

    private val gate = garageGate(
        webhookClient = { action, _ ->
            sent += action
            answer()
        },
        clockMillis = { now },
        isActionStillValid = { it in actions.value || it in saved },
    )
    private val touch = garageTouch(gate, actions, alert, call)

    private var panel: GaragePanel? = null
    private var riding = RidingGarage()
    private lateinit var looking: Job

    private fun TestScope.look() {
        gate.open(newSession())
        watch()
        backgroundScope.launch { touch.riding(onPage = flowOf(true)).collect { riding = it } }
        runCurrent()
    }

    private fun TestScope.watch() {
        looking = backgroundScope.launch { touch.panel.collect { panel = it } }
        runCurrent()
    }

    /** The phone in a pocket: nobody collects, and nothing on the screen moves. */
    private fun TestScope.lookAway() {
        looking.cancel()
        runCurrent()
        panel = null
    }

    private fun TestScope.newSession() = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))

    private val offer get() = requireNotNull(panel?.offer)
    private val outcome get() = panel?.feedback?.outcome

    @Test
    fun `a hold is over at 1000 milliseconds and not at 999`() {
        assertEquals(1L, holdRemaining(downAt = 5_000L, now = 5_999L, holdMillis = GARAGE_HOLD_MILLIS))
        assertEquals(0L, holdRemaining(downAt = 5_000L, now = 6_000L, holdMillis = GARAGE_HOLD_MILLIS))
    }

    @Test
    fun `one hold sends one request and says no more than what is known`() = runTest {
        val pending = CompletableDeferred<GarageTriggerResult>()
        answer = { pending.await() }
        look()
        val held = offer

        touch.confirm(held)
        touch.confirm(held)
        runCurrent()
        assertEquals(listOf(door), sent)
        assertNull("nothing to hold while it goes", panel?.offer)
        assertEquals(GarageOutcome.SENDING, outcome)

        pending.complete(GarageTriggerResult.Success(200))
        runCurrent()
        assertEquals(GarageOutcome.SENT, outcome)

        advanceTimeBy(3_000L)
        assertNotSame("another hold is another offer", held.reference, offer.reference)
        assertEquals("the result outlives the moment the cluster shows it", GarageOutcome.SENT, outcome)
        assertEquals(1, sent.size)
    }

    @Test
    fun `each way it can go wrong has its own words`() = runTest {
        look()
        for ((reason, expected) in listOf(
            GarageFailureReason.HTTP_STATUS to GarageOutcome.REFUSED,
            GarageFailureReason.LOCAL_NETWORK_DENIED to GarageOutcome.NOT_SENT,
            GarageFailureReason.ANSWER_LOST to GarageOutcome.UNCERTAIN,
        )) {
            answer = { GarageTriggerResult.Failure(reason) }
            touch.confirm(offer)
            runCurrent()
            assertEquals(expected, outcome)
            advanceTimeBy(3_000L)
        }
        assertEquals(GarageOutcome.entries.size, GarageOutcome.entries.map { it.labelRes }.toSet().size)
    }

    @Test
    fun `a prompt expires at its last millisecond, held or not`() = runTest {
        for ((moment, sends) in listOf(89_999L to true, 90_000L to false)) {
            sent.clear()
            now = 0L
            gate.close()
            look()
            gate.present(GarageRoute.PROMPT, door, lifetimeMillis = 90_000L)
            runCurrent()
            val held = offer

            now = moment
            touch.confirm(held)
            runCurrent()

            assertEquals(sends, sent.isNotEmpty())
            if (!sends) assertEquals(GarageOutcome.EXPIRED, outcome)
        }
    }

    @Test
    fun `the prompt goes before the action the rider picked`() = runTest {
        look()
        val own = offer
        gate.present(GarageRoute.PROMPT, street)
        runCurrent()

        assertEquals("Street", offer.name)
        touch.confirm(own)
        runCurrent()
        assertTrue(sent.isEmpty())
        assertEquals(GarageOutcome.CHANGED, outcome)
    }

    @Test
    fun `a prompt that comes as the hold ends stops it before the screen hears of it`() = runTest {
        look()
        val held = offer
        gate.present(GarageRoute.PROMPT, street)
        touch.confirm(held)
        runCurrent()
        assertTrue(sent.isEmpty())
        assertEquals("Street", offer.name)
    }

    @Test
    fun `the cluster confirming at the same time sends one`() = runTest {
        for (clusterFirst in listOf(true, false)) {
            sent.clear()
            gate.close()
            look()
            val held = offer
            val onCluster = requireNotNull(gate.present(GarageRoute.MENU, door))

            if (clusterFirst) gate.submit(onCluster) else touch.confirm(held)
            runCurrent()
            if (clusterFirst) touch.confirm(held) else gate.submit(onCluster)
            runCurrent()

            assertEquals(1, sent.size)
            assertEquals(GarageOutcome.SENT, outcome)
        }
    }

    @Test
    fun `it says it is busy with a request nobody is showing any more`() = runTest {
        answer = { withContext(NonCancellable) { CompletableDeferred<GarageTriggerResult>().await() } }
        val prompted = door.copy(name = "Street")
        saved = saved + prompted
        look()
        gate.submit(requireNotNull(gate.present(GarageRoute.PROMPT, prompted)))
        runCurrent()
        gate.dismiss(GarageRoute.PROMPT)
        runCurrent()
        assertEquals("it may have got there", GarageFeedback("Street", GarageOutcome.UNCERTAIN), panel?.feedback)

        touch.confirm(offer)
        runCurrent()
        assertEquals(GarageFeedback("Door", GarageOutcome.BUSY), panel?.feedback)
        assertEquals(1, sent.size)
    }

    @Test
    fun `a prompt that turns out to be no longer so sent nothing and says it`() = runTest {
        look()
        gate.present(GarageRoute.PROMPT, street)
        runCurrent()
        touch.confirm(offer)
        runCurrent()
        assertTrue(sent.isEmpty())
        assertEquals(GarageFeedback("Street", GarageOutcome.NOT_SENT), panel?.feedback)
    }

    @Test
    fun `what was on screen for one motorcycle opens nothing with another`() = runTest {
        actions.value = listOf(door, street)
        look()
        touch.choose("door")
        runCurrent()
        val held = offer

        gate.close()
        runCurrent()
        assertNull(panel)
        touch.confirm(held)

        gate.open(newSession())
        runCurrent()
        touch.confirm(held)
        runCurrent()
        assertTrue(sent.isEmpty())
        assertNull("the choice was for the other one", panel?.offer)
        assertTrue(requireNotNull(panel).choices.none { it.chosen })
    }

    @Test
    fun `neither the result nor the choice reaches a motorcycle that connected while nobody looked`() = runTest {
        actions.value = listOf(door, street)
        gate.open(newSession())
        watch()
        touch.choose("street")
        runCurrent()
        touch.confirm(offer)
        runCurrent()
        assertEquals(GarageOutcome.SENT, outcome)

        lookAway()
        gate.close()
        gate.open(newSession())
        watch()

        assertNull(panel?.feedback)
        assertNull(panel?.offer)
        assertTrue(requireNotNull(panel).choices.none { it.chosen })
    }

    @Test
    fun `what the server answered while nobody looked is what is told`() = runTest {
        gate.open(newSession())
        for ((result, expected) in listOf(
            GarageTriggerResult.Success(200) to GarageOutcome.SENT,
            GarageTriggerResult.Failure(GarageFailureReason.HTTP_STATUS) to GarageOutcome.REFUSED,
            GarageTriggerResult.Failure(GarageFailureReason.ANSWER_LOST) to GarageOutcome.UNCERTAIN,
        )) {
            val pending = CompletableDeferred<GarageTriggerResult>()
            answer = { pending.await() }
            watch()
            touch.confirm(offer)
            runCurrent()
            assertEquals(GarageOutcome.SENDING, outcome)

            lookAway()
            pending.complete(result)
            advanceTimeBy(3_000L)
            watch()
            assertEquals(GarageFeedback("Door", expected), panel?.feedback)
            lookAway()
        }
    }

    @Test
    fun `what is told goes away after a minute, looked at or not`() = runTest {
        gate.open(newSession())
        watch()
        for (result in listOf(GarageTriggerResult.Success(200), GarageTriggerResult.Failure(GarageFailureReason.ANSWER_LOST))) {
            for (away in listOf(false, true)) {
                answer = { result }
                touch.confirm(offer)
                advanceTimeBy(3_000L)
                if (away) lookAway()
                now += 59_999L
                if (away) watch() else advanceTimeBy(6_000L)
                assertNotNull(panel?.feedback)

                if (away) lookAway()
                now += 1L
                if (away) watch() else advanceTimeBy(6_000L)
                assertNull(panel?.feedback)
                assertNotNull("the button stays", panel?.offer)
            }
        }
    }

    @Test
    fun `an alert or a call takes the offer away and refuses the hold it caught`() = runTest {
        look()
        val interruptions = listOf<Pair<() -> Unit, () -> Unit>>(
            { alert.value = CrashAlertState.Countdown(10) } to { alert.value = CrashAlertState.Idle },
            { call.value = CallInfo("Ana", "600000009", status = CallStatus.RINGING) } to { call.value = null },
            { call.value = CallInfo("Ana", "600000009", status = CallStatus.ACTIVE) } to { call.value = null },
        )
        for ((start, end) in interruptions) {
            val held = offer
            start()
            // Before the screen has heard of it.
            touch.confirm(held)
            runCurrent()
            assertNull(panel)
            assertNull(riding.offer)
            end()
            runCurrent()
            touch.confirm(held)
            runCurrent()
            assertTrue(sent.isEmpty())
            assertNotSame(held.reference, offer.reference)
        }
    }

    @Test
    fun `several actions are picked by name and never by default`() = runTest {
        actions.value = listOf(door, street, street.copy(id = "other", name = "street "))
        look()
        assertNull(panel?.offer)
        assertEquals(listOf(null, 2, 3), panel?.choices?.map { it.number })

        touch.choose("street")
        runCurrent()
        assertEquals("Street", offer.name)
        assertEquals(listOf(false, true, false), panel?.choices?.map { it.chosen })

        actions.value = listOf(door, street.copy(url = "https://ha.local/new"), street.copy(id = "other"))
        val held = offer
        touch.confirm(held)
        runCurrent()
        assertTrue("edited under the finger", sent.isEmpty())

        actions.value = listOf(door, street.copy(id = "third"))
        runCurrent()
        assertNull(panel?.offer)
    }

    @Test
    fun `nothing set up is nothing to show, and nobody looking is nothing on offer`() = runTest {
        actions.value = emptyList()
        look()
        assertNull(panel)

        actions.value = listOf(door)
        runCurrent()
        assertNotNull(offer)
        looking.cancel()
        runCurrent()
        assertNull(gate.shownOn(GarageRoute.PHONE).value)
    }

    @Test
    fun `riding mode offers what the cluster shows and not what the dashboard had`() = runTest {
        look()
        assertNull(riding.offer)
        gate.present(GarageRoute.MENU, street)
        runCurrent()
        assertEquals("Street", riding.offer?.name)
        assertEquals(GarageStatus.READY, riding.offer?.status)
    }

    @Test
    fun `nothing private is written down`() = runTest {
        actions.value = listOf(door, street)
        look()
        touch.choose("door")
        runCurrent()
        touch.confirm(offer)
        runCurrent()
        val text = "$panel $riding ${GarageFeedback("Door", GarageOutcome.SENT)}"
        for (private in listOf("ha.local", "body", "Door", "Street")) assertFalse(private, private in text)
    }
}
