package com.opensab.cluster.garage

import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageFailureReason
import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.GarageWebhookClient
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SessionOrigin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GarageActionRunnerTest {

    private val door = GarageAction(id = "door", name = "Door", url = "https://ha.local/door")
    private val gate = GarageAction(id = "gate", name = "Gate", url = "https://ha.local/gate")

    private val fired = mutableListOf<Pair<String, String?>>()
    private val cues = mutableListOf<Cue>()
    private val secrets = InMemoryGarageSecretStore().apply { setToken("door", door.url, "tok") }

    private fun TestScope.runner(
        valid: suspend (GarageAction) -> Boolean = { true },
        store: GarageSecretStore = secrets,
        client: GarageWebhookClient = GarageWebhookClient { _, _ -> GarageTriggerResult.Success(200) },
    ) = GarageActionRunner(
        webhookClient = { action, token ->
            fired += action.id to token
            client.trigger(action, token)
        },
        secretStore = store,
        cuePlayer = object : CuePlayer {
            override fun play(cue: Cue) {
                cues += cue
            }
        },
        isActionStillValid = valid,
        resultDisplayMillis = 2_000L,
    )

    private fun TestScope.newSession() = SabSession(
        id = 1,
        macAddress = "AA:BB:CC:DD:EE:FF",
        origin = SessionOrigin.RECEIVER,
        parent = backgroundScope.coroutineContext,
        stallThreshold = null,
        onCloseRequested = { _, _ -> },
    )

    @Test
    fun `it reports sending, then done, then clears`() = runTest {
        val answer = CompletableDeferred<GarageTriggerResult>()
        val runner = runner { _, _ -> answer.await() }
        runner.onSessionStarted(newSession())

        assertTrue(runner.fire(door))
        runCurrent()
        assertEquals(GarageRun(door, GarageRunStatus.SENDING), runner.run.value)

        answer.complete(GarageTriggerResult.Success(200))
        runCurrent()
        assertEquals(GarageRun(door, GarageRunStatus.DONE), runner.run.value)
        assertEquals(listOf(Cue.SUCCESS), cues)
        assertEquals(listOf("door" to "tok"), fired)

        advanceTimeBy(2_001L)
        assertNull(runner.run.value)
    }

    @Test
    fun `a refused webhook reports the failure`() = runTest {
        val runner = runner { _, _ -> GarageTriggerResult.Failure(GarageFailureReason.HTTP_STATUS, 500) }
        runner.onSessionStarted(newSession())

        runner.fire(door)
        runCurrent()

        assertEquals(GarageRunStatus.FAILED, runner.run.value?.status)
        assertEquals(listOf(Cue.FAILURE), cues)
    }

    /** The door may have moved, and "Failed" would invite the rider to send it again. */
    @Test
    fun `a lost answer is not reported as a failure`() = runTest {
        val runner = runner { _, _ -> GarageTriggerResult.Failure(GarageFailureReason.ANSWER_LOST) }
        runner.onSessionStarted(newSession())

        runner.fire(door)
        runCurrent()

        assertEquals(GarageRunStatus.UNCERTAIN, runner.run.value?.status)
        assertEquals(listOf(Cue.FAILURE), cues)
        assertEquals(1, fired.size)
    }

    /** Anything thrown here would otherwise reach the scope the whole session runs on. */
    @Test
    fun `an unexpected exception is a failure, not the end of the session`() = runTest {
        val session = newSession()
        val runner = runner { _, _ -> error("boom") }
        runner.onSessionStarted(session)

        runner.fire(door)
        runCurrent()

        assertEquals(GarageRunStatus.FAILED, runner.run.value?.status)
        assertTrue(session.scope.coroutineContext[kotlinx.coroutines.Job]!!.isActive)
    }

    /** Most garage doors toggle: a bounce that sent it twice would close what it just opened. */
    @Test
    fun `nothing else fires until the result has been shown`() = runTest {
        val runner = runner()
        runner.onSessionStarted(newSession())

        assertTrue(runner.fire(door))
        assertFalse("before the request even starts", runner.fire(door))
        runCurrent()
        assertFalse("while the result is up", runner.fire(door))
        assertFalse("nor another action", runner.fire(gate))
        runCurrent()
        assertEquals(1, fired.size)

        advanceTimeBy(2_001L)
        assertTrue(runner.fire(door))
        runCurrent()
        assertEquals(2, fired.size)
    }

    @Test
    fun `an action edited or deleted meanwhile is never sent`() = runTest {
        val runner = runner(valid = { false })
        runner.onSessionStarted(newSession())

        runner.fire(door)
        runCurrent()

        assertTrue(fired.isEmpty())
        assertEquals(GarageRunStatus.FAILED, runner.run.value?.status)
    }

    /** Reading the token goes through the Keystore, which takes long enough for an edit to land. */
    @Test
    fun `an action edited while its token is read is never sent`() = runTest {
        var current = listOf(door)
        val slow = object : GarageSecretStore by secrets {
            override fun getToken(actionId: String, url: String): String? {
                current = listOf(door.copy(url = "https://ha.local/other"))
                return "tok"
            }
        }
        val runner = runner(valid = { it in current }, store = slow)
        runner.onSessionStarted(newSession())

        runner.fire(door)
        runCurrent()

        assertTrue(fired.isEmpty())
        assertEquals(GarageRunStatus.FAILED, runner.run.value?.status)
    }

    @Test
    fun `a session that closes while the action is being checked sends nothing`() = runTest {
        val saved = CompletableDeferred<Boolean>()
        val runner = runner(valid = { saved.await() })
        val session = newSession()
        runner.onSessionStarted(session)
        runner.fire(door)
        runCurrent()

        // The answer is already on its way when the session closes.
        saved.complete(true)
        runner.onSessionClosing(session)
        runCurrent()

        assertTrue(fired.isEmpty())
        assertNull(runner.run.value)
        assertTrue(cues.isEmpty())
    }

    @Test
    fun `without a session nothing is sent`() = runTest {
        val runner = runner()

        assertFalse(runner.fire(door))
        runCurrent()

        assertTrue(fired.isEmpty())
        assertNull(runner.run.value)
    }

    @Test
    fun `closing the session drops the request and leaves the next one clean`() = runTest {
        val first = CompletableDeferred<GarageTriggerResult>()
        val runner = runner { action, _ ->
            if (action.id == "door") first.await() else GarageTriggerResult.Success(200)
        }
        val session = newSession()
        runner.onSessionStarted(session)
        runner.fire(door)
        runCurrent()

        runner.onSessionClosing(session)
        assertNull(runner.run.value)
        assertFalse(runner.fire(door))

        runner.onSessionStarted(newSession())
        assertTrue(runner.fire(gate))
        first.complete(GarageTriggerResult.Failure(GarageFailureReason.CONNECTION))
        runCurrent()
        assertEquals(GarageRun(gate, GarageRunStatus.DONE), runner.run.value)
    }
}
