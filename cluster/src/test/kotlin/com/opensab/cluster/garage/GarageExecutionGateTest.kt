package com.opensab.cluster.garage

import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageFailureReason
import com.opensab.domain.garage.GarageGeofence
import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.logging.Log
import com.opensab.logging.LogSink
import com.opensab.sab.session.CloseReason
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.closeForTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GarageExecutionGateTest {

    private val door = GarageAction(id = "door", name = "Door", url = "https://ha.local/door")
    private val street = GarageAction(id = "street", name = "Street", url = "https://ha.local/street")

    private val sent = mutableListOf<Pair<GarageAction, String?>>()
    private val cues = mutableListOf<Cue>()
    private val secrets = InMemoryGarageSecretStore().apply { setToken("door", door.url, "tok") }
    private var saved = listOf(door, street)
    private var now = 0L

    /** What the server answers. Replaced by tests that keep a request in flight. */
    private var answer: suspend (GarageAction) -> GarageTriggerResult = { GarageTriggerResult.Success(200) }

    private fun gate(
        store: GarageSecretStore = secrets,
        valid: suspend (GarageAction) -> Boolean = { it in saved },
    ) = garageGate(
        webhookClient = { action, token ->
            sent += action to token
            answer(action)
        },
        secretStore = store,
        cuePlayer = object : CuePlayer {
            override fun play(cue: Cue) {
                cues += cue
            }
        },
        resultDisplayMillis = 2_000L,
        clockMillis = { now },
        isActionStillValid = valid,
    )

    private fun TestScope.newSession() = SabSession(
        id = 1,
        macAddress = "AA:BB:CC:DD:EE:FF",
        origin = SessionOrigin.RECEIVER,
        parent = backgroundScope.coroutineContext,
        stallThreshold = null,
        onCloseRequested = { _, _ -> },
    )

    private fun TestScope.openGate() = gate().also { it.onSessionStarted(newSession()) }

    private fun GarageExecutionGate.offer(action: GarageAction, route: GarageRoute = GarageRoute.MENU) =
        requireNotNull(present(route, action))

    private fun GarageExecutionGate.statusOn(route: GarageRoute = GarageRoute.MENU) = shownOn(route).value?.status

    @Test
    fun `it reports sending, then done, then clears`() = runTest {
        val pending = CompletableDeferred<GarageTriggerResult>()
        answer = { pending.await() }
        for (route in GarageRoute.entries) {
            sent.clear()
            cues.clear()
            val gate = openGate()

            assertEquals(GarageAdmission.ACCEPTED, gate.submit(gate.offer(door, route)))
            assertEquals(GarageStatus.SENDING, gate.statusOn(route))
            runCurrent()
            assertEquals(listOf(door to "tok"), sent)

            pending.complete(GarageTriggerResult.Success(200))
            runCurrent()
            assertEquals(GarageStatus.DONE, gate.statusOn(route))
            assertEquals(listOf(Cue.SUCCESS), cues)

            advanceTimeBy(2_001L)
            assertNull(gate.statusOn(route))
        }
    }

    // --- One request in flight -----------------------------------------------------------------

    @Test
    fun `the prompt and the menu confirmed at once send one request`() = runTest {
        for ((first, second) in listOf(GarageRoute.PROMPT to GarageRoute.MENU, GarageRoute.MENU to GarageRoute.PROMPT)) {
            sent.clear()
            val pending = CompletableDeferred<GarageTriggerResult>()
            answer = { pending.await() }
            val gate = openGate()
            val one = gate.offer(door, first)
            val other = gate.offer(door, second)

            assertEquals(GarageAdmission.ACCEPTED, gate.submit(one))
            assertEquals(GarageAdmission.BUSY, gate.submit(other))
            assertEquals("asked for twice", GarageAdmission.BUSY, gate.submit(one))
            runCurrent()
            assertEquals(1, sent.size)

            // Nothing was queued, and what is still on screen can be asked for again once the result is gone.
            pending.complete(GarageTriggerResult.Success(200))
            runCurrent()
            assertEquals(1, sent.size)
            assertEquals(GarageStatus.READY, gate.statusOn(second))
            advanceTimeBy(1_999L)
            assertEquals(GarageAdmission.BUSY, gate.submit(other))
            runCurrent()
            assertEquals(1, sent.size)
            advanceTimeBy(2L)
            assertEquals(GarageAdmission.ACCEPTED, gate.submit(other))
            runCurrent()
            assertEquals(2, sent.size)
        }
    }

    /** Most garage doors toggle: a second request for the one that has just moved would close it. */
    @Test
    fun `no route sends an action again while another shows how it went`() = runTest {
        for (first in GarageRoute.entries) for (second in GarageRoute.entries - first) {
            for (result in listOf(GarageTriggerResult.Success(200), GarageTriggerResult.Failure(GarageFailureReason.ANSWER_LOST))) {
                sent.clear()
                answer = { result }
                val gate = openGate()
                gate.submit(gate.offer(door, first))
                runCurrent()
                // Offered with the result already up, which is what a prompt that comes then does.
                assertEquals("$first, $second", GarageAdmission.BUSY, gate.submit(gate.offer(door, second)))
                runCurrent()
                assertEquals(1, sent.size)

                assertEquals("another door is another matter", GarageAdmission.ACCEPTED, gate.submit(gate.offer(street, second)))
                runCurrent()
                assertEquals(listOf(door, street), sent.map { it.first })
            }
        }
    }

    @Test
    fun `a prompt takes back what the phone had on offer and not what it is sending`() = runTest {
        val gate = openGate()
        val held = gate.offer(street, GarageRoute.PHONE)
        gate.offer(door, GarageRoute.PROMPT)
        assertEquals(GarageAdmission.INVALID, gate.submit(held))
        runCurrent()
        assertTrue(sent.isEmpty())

        gate.submit(gate.offer(street, GarageRoute.PHONE))
        gate.offer(door, GarageRoute.PROMPT)
        assertEquals(GarageStatus.SENDING, gate.statusOn(GarageRoute.PHONE))
    }

    /** The finger is still down when the cluster is done: that hold was for a door that has moved since. */
    @Test
    fun `a request from the cluster takes back what the phone had on offer`() = runTest {
        for (route in listOf(GarageRoute.PROMPT, GarageRoute.MENU)) {
            sent.clear()
            val gate = openGate()
            val held = gate.offer(door, GarageRoute.PHONE)
            assertEquals(GarageAdmission.ACCEPTED, gate.submit(gate.offer(door, route)))
            runCurrent()

            assertEquals(GarageStatus.DONE, gate.statusOn(route))
            assertEquals(GarageAdmission.INVALID, gate.submit(held))
            runCurrent()
            assertEquals(1, sent.size)
        }
    }

    @Test
    fun `the cluster cannot send again what the phone has just sent`() = runTest {
        for (route in listOf(GarageRoute.PROMPT, GarageRoute.MENU)) {
            sent.clear()
            val gate = openGate()
            val onCluster = gate.offer(door, route)
            gate.submit(gate.offer(door, GarageRoute.PHONE))
            runCurrent()

            assertEquals(GarageStatus.DONE, gate.statusOn(GarageRoute.PHONE))
            assertEquals(GarageAdmission.BUSY, gate.submit(onCluster))
            runCurrent()
            assertEquals(1, sent.size)

            advanceTimeBy(2_001L)
            assertEquals(GarageAdmission.ACCEPTED, gate.submit(onCluster))
            runCurrent()
        }
    }

    /** Most garage doors toggle: a bounce that sent it twice would close what it just opened. */
    @Test
    fun `a route takes nothing new until its result has been shown`() = runTest {
        val gate = openGate()
        val reference = gate.offer(door)
        gate.submit(reference)
        assertNull("before the request even starts", gate.present(GarageRoute.MENU, door))
        runCurrent()

        assertNull("while the result is up", gate.present(GarageRoute.MENU, street))
        assertEquals(GarageAdmission.BUSY, gate.submit(reference))
        assertEquals(1, sent.size)

        advanceTimeBy(2_001L)
        assertEquals(GarageAdmission.INVALID, gate.submit(reference))
        assertEquals(GarageAdmission.ACCEPTED, gate.submit(gate.offer(door)))
    }

    /** A client that takes its time to give up still has the request out. */
    @Test
    fun `a dismissed request holds its place until the client lets go`() = runTest {
        val pending = CompletableDeferred<GarageTriggerResult>()
        answer = { withContext(NonCancellable) { pending.await() } }
        val gate = openGate()
        gate.submit(gate.offer(door, GarageRoute.PROMPT))
        runCurrent()

        gate.dismiss(GarageRoute.PROMPT)
        runCurrent()
        assertNull(gate.statusOn(GarageRoute.PROMPT))
        val next = gate.offer(street)
        assertEquals(GarageAdmission.BUSY, gate.submit(next))

        pending.complete(GarageTriggerResult.Success(200))
        runCurrent()
        assertTrue("nobody is looking at that result", cues.isEmpty())
        assertEquals(GarageAdmission.ACCEPTED, gate.submit(next))
    }

    @Test
    fun `dismissing one route leaves the request of the other alone`() = runTest {
        val pending = CompletableDeferred<GarageTriggerResult>()
        answer = { pending.await() }
        val gate = openGate()
        gate.offer(street, GarageRoute.PROMPT)
        gate.submit(gate.offer(door))
        runCurrent()

        gate.dismiss(GarageRoute.PROMPT)
        pending.complete(GarageTriggerResult.Success(200))
        runCurrent()

        assertEquals(GarageStatus.DONE, gate.statusOn())
    }

    // --- References ----------------------------------------------------------------------------

    @Test
    fun `showing the same action again makes the earlier reference worthless`() = runTest {
        for (route in GarageRoute.entries) {
            sent.clear()
            val gate = openGate()
            val old = gate.offer(door, route)
            val new = gate.offer(door, route)

            assertNotSame(old, new)
            assertEquals(GarageAdmission.INVALID, gate.submit(old))
            runCurrent()
            assertTrue(sent.isEmpty())
            assertEquals(GarageAdmission.ACCEPTED, gate.submit(new))
            runCurrent()
            assertEquals(1, sent.size)
        }
    }

    @Test
    fun `a replaced or withdrawn prompt cannot be confirmed`() = runTest {
        val gate = openGate()
        val old = gate.offer(door, GarageRoute.PROMPT)
        assertTrue(gate.withdraw(old))
        assertEquals(GarageAdmission.INVALID, gate.submit(old))

        gate.offer(street, GarageRoute.PROMPT)
        assertEquals(GarageAdmission.INVALID, gate.submit(old))
        assertEquals(GarageAdmission.INVALID, gate.submit(GarageReference()))
        runCurrent()

        assertTrue(sent.isEmpty())
        assertEquals("the new one stays", street, gate.shownOn(GarageRoute.PROMPT).value?.action)
    }

    @Test
    fun `a request already asked for cannot be withdrawn`() = runTest {
        val gate = openGate()
        val reference = gate.offer(door)
        gate.submit(reference)

        assertFalse(gate.withdraw(reference))
        runCurrent()

        assertEquals(1, sent.size)
    }

    /** The clock goes on while the phone sleeps, and the job that clears the prompt does not. */
    @Test
    fun `an expired reference sends nothing, however late its job is`() = runTest {
        val gate = openGate()
        val reference = requireNotNull(gate.present(GarageRoute.PROMPT, door, lifetimeMillis = 90_000L))

        now = 90_000L
        assertEquals(GarageAdmission.EXPIRED, gate.submit(reference))
        assertEquals("it stays expired", GarageAdmission.EXPIRED, gate.submit(reference))
        runCurrent()

        assertTrue(sent.isEmpty())
        assertNull(gate.statusOn(GarageRoute.PROMPT))
    }

    /** Checking what is saved takes time, and the reference can run out in the middle of it. */
    @Test
    fun `a reference that expires while it is being checked is not sent and goes away`() = runTest {
        for (route in GarageRoute.entries) {
            now = 0L
            val checked = CompletableDeferred<Boolean>()
            val gate = gate(valid = { checked.await() })
            gate.onSessionStarted(newSession())
            val reference = requireNotNull(gate.present(route, door, lifetimeMillis = 100L))
            assertEquals(GarageAdmission.ACCEPTED, gate.submit(reference))
            runCurrent()

            now = 101L
            checked.complete(true)
            runCurrent()

            assertTrue("$route", sent.isEmpty())
            assertNull("$route", gate.statusOn(route))
            assertEquals(GarageAdmission.EXPIRED, gate.submit(reference))
        }
    }

    // --- What is saved -------------------------------------------------------------------------

    @Test
    fun `an action edited or deleted after it was shown is never sent`() = runTest {
        for (route in GarageRoute.entries) for (after in listOf(
            listOf(door.copy(url = "https://ha.local/other"), street),
            listOf(door.copy(body = "other"), street),
            listOf(street)
        )) {
            saved = listOf(door, street)
            val gate = openGate()
            val reference = gate.offer(door, route)

            saved = after
            assertEquals(GarageAdmission.ACCEPTED, gate.submit(reference))
            runCurrent()

            assertTrue("$route, $after", sent.isEmpty())
            // The prompt goes away. On the page the rider asked for it and has to be told.
            assertEquals(GarageStatus.INVALID.takeIf { route != GarageRoute.PROMPT }, gate.statusOn(route))
        }
    }

    /** Reading the token goes through the Keystore, which takes long enough for an edit to land. */
    @Test
    fun `an action edited while its token is read is never sent`() = runTest {
        val gate = gate(store = object : GarageSecretStore by secrets {
            override fun getToken(actionId: String, url: String): String? {
                saved = listOf(door.copy(url = "https://ha.local/other"))
                return "tok"
            }
        })
        gate.onSessionStarted(newSession())

        gate.submit(gate.offer(door))
        runCurrent()

        assertTrue(sent.isEmpty())
        assertEquals(GarageStatus.INVALID, gate.statusOn())
    }

    // --- Session -------------------------------------------------------------------------------

    @Test
    fun `without a session nothing is shown or sent`() = runTest {
        val gate = gate()
        assertNull(gate.present(GarageRoute.MENU, door))
        assertEquals(GarageAdmission.NO_SESSION, gate.submit(GarageReference()))

        val session = newSession()
        gate.onSessionStarted(session)
        val old = gate.offer(door)
        gate.onSessionClosing(session)
        assertNull(gate.statusOn())
        assertEquals(GarageAdmission.NO_SESSION, gate.submit(old))

        gate.onSessionStarted(newSession())
        gate.offer(door)
        assertEquals("from the session before", GarageAdmission.INVALID, gate.submit(old))
        runCurrent()
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a session that closes while the action is being checked sends nothing`() = runTest {
        val checked = CompletableDeferred<Boolean>()
        val gate = gate(valid = { checked.await() })
        val session = newSession()
        gate.onSessionStarted(session)
        gate.submit(gate.offer(door))
        runCurrent()

        // The answer is already on its way when the session closes.
        checked.complete(true)
        gate.onSessionClosing(session)
        runCurrent()

        assertTrue(sent.isEmpty())
        assertNull(gate.statusOn())
        assertTrue(cues.isEmpty())
    }

    /** The next session starts clean, but not on top of a request that is still out. */
    @Test
    fun `a session that closes with a request in flight does not let the next one send over it`() = runTest {
        val pending = CompletableDeferred<GarageTriggerResult>()
        answer = { withContext(NonCancellable) { pending.await() } }
        val gate = gate()
        val session = newSession()
        gate.onSessionStarted(session)
        gate.submit(gate.offer(door))
        runCurrent()

        gate.onSessionClosing(session)
        assertNull(gate.statusOn())
        gate.onSessionStarted(newSession())
        val next = gate.offer(street)
        assertEquals(GarageAdmission.BUSY, gate.submit(next))
        runCurrent()
        assertEquals(1, sent.size)

        pending.complete(GarageTriggerResult.Success(200))
        runCurrent()
        assertEquals("the late answer is not about this one", GarageStatus.READY, gate.statusOn())
        assertEquals(GarageAdmission.ACCEPTED, gate.submit(next))
        runCurrent()
        assertEquals(listOf(door, street), sent.map { it.first })
    }

    /** Closing waits for what runs in the session, and this can take as long as the network does. */
    @Test
    fun `closing the session does not wait for a request that is still out`() = runTest {
        val pending = CompletableDeferred<GarageTriggerResult>()
        answer = { withContext(NonCancellable) { pending.await() } }
        val session = newSession()
        val gate = gate()
        gate.onSessionStarted(session)
        session.onClose("gate") { gate.onSessionClosing(session) }
        gate.submit(gate.offer(door))
        runCurrent()

        val before = currentTime
        session.closeForTest(CloseReason.DISCONNECT)

        assertEquals(before, currentTime)
        gate.onSessionStarted(newSession())
        assertEquals("but the request keeps its place", GarageAdmission.BUSY, gate.submit(gate.offer(door)))
        pending.complete(GarageTriggerResult.Success(200))
    }

    /** A session cancelled from above is not over until its children are, and nobody has closed the gate. */
    @Test
    fun `a cancelled session that is still waiting for a child sends nothing`() = runTest {
        for (route in GarageRoute.entries) {
            val session = newSession()
            val child = CompletableDeferred<Unit>()
            session.scope.launch {
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { child.await() }
                }
            }
            val checked = CompletableDeferred<Boolean>()
            val gate = gate(valid = { checked.await() })
            gate.onSessionStarted(session)
            gate.submit(gate.offer(door, route))
            runCurrent()

            session.scope.cancel()
            assertFalse(session.scope.isActive)
            checked.complete(true)
            runCurrent()

            assertTrue("$route", sent.isEmpty())
            assertNull("$route", gate.statusOn(route))
            child.complete(Unit)
        }
    }

    // --- How it went ---------------------------------------------------------------------------

    @Test
    fun `what was never sent, what was refused and what nobody knows are told apart`() = runTest {
        for (reason in GarageFailureReason.entries) {
            sent.clear()
            cues.clear()
            answer = { GarageTriggerResult.Failure(reason) }
            val gate = openGate()

            gate.submit(gate.offer(door))
            runCurrent()

            val expected = when (reason) {
                GarageFailureReason.ANSWER_LOST -> GarageStatus.UNCERTAIN
                GarageFailureReason.HTTP_STATUS -> GarageStatus.REFUSED
                else -> GarageStatus.NOT_SENT
            }
            assertEquals("$reason", expected, gate.statusOn())
            assertEquals("$reason", listOf(Cue.FAILURE), cues)
            advanceTimeBy(60_000L)
            assertEquals("$reason is not repeated", 1, sent.size)
        }
    }

    @Test
    fun `a denied local network frees the gate for the next press`() = runTest {
        answer = { GarageTriggerResult.Failure(GarageFailureReason.LOCAL_NETWORK_DENIED) }
        val gate = openGate()
        val other = gate.offer(street)
        val denied = gate.offer(door, GarageRoute.PROMPT)

        gate.submit(denied)
        runCurrent()
        assertEquals(GarageStatus.NOT_SENT, gate.statusOn(GarageRoute.PROMPT))
        assertEquals("that press is spent", GarageAdmission.BUSY, gate.submit(denied))

        assertEquals(GarageAdmission.ACCEPTED, gate.submit(other))
    }

    /** Anything thrown here would otherwise reach the scope the whole session runs on. */
    @Test
    fun `an unexpected exception does not end the session, and says if it may have been sent`() = runTest {
        val session = newSession()
        val broken = object : GarageSecretStore by secrets {
            override fun getToken(actionId: String, url: String): String? = error("boom")
        }
        answer = { error("boom") }

        for ((gate, expected) in listOf(gate() to GarageStatus.UNCERTAIN, gate(broken) to GarageStatus.NOT_SENT)) {
            gate.onSessionStarted(session)
            gate.submit(gate.offer(door))
            runCurrent()
            assertEquals(expected, gate.statusOn())
        }
        assertTrue(session.scope.coroutineContext[Job]!!.isActive)
    }

    // --- What screens and logs get -------------------------------------------------------------

    @Test
    fun `the view follows the prompt before the menu`() = runTest {
        val gate = openGate()
        assertNull(gate.view.first())

        val menu = gate.offer(street)
        assertEquals(GarageView(menu, "Street", null, GarageStatus.READY), gate.view.first())

        val near = door.copy(geofence = GarageGeofence(42.0, -8.0, radiusMeters = 80))
        val prompt = gate.offer(near, GarageRoute.PROMPT)
        assertEquals(GarageView(prompt, "Door", 80, GarageStatus.READY), gate.view.first())
    }

    @Test
    fun `nothing private reaches a log or a toString`() = runTest {
        val logged = mutableListOf<String>()
        val sink = LogSink { _, _, message, error -> logged += "$message $error" }
        Log.install(sink)
        try {
            val secret = GarageAction("door", "SECRET", "https://SECRET.local/x", body = "SECRET", geofence = GarageGeofence(42.123, -8.456))
            secrets.setToken(secret.id, secret.url, "SECRET")
            saved = listOf(secret)
            val gate = openGate()
            for (next in listOf<suspend (GarageAction) -> GarageTriggerResult>({ error("SECRET") }, { GarageTriggerResult.Success(200) })) {
                answer = next
                gate.submit(gate.offer(secret))
                logged += "${gate.shownOn(GarageRoute.MENU).value} ${gate.view.first()}"
                runCurrent()
                advanceTimeBy(2_001L)
            }
            saved = emptyList()
            gate.submit(gate.offer(secret))
            runCurrent()

            assertNotNull(sent.firstOrNull { it.second == "SECRET" })
            assertTrue("$logged", logged.size >= 4)
            assertEquals(emptyList<String>(), logged.filter { "SECRET" in it || "42.123" in it || "8.456" in it })
        } finally {
            Log.uninstall(sink)
        }
    }
}
