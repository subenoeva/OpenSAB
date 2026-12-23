package com.opensab.cluster.garage

import com.opensab.cluster.NavigationAction
import com.opensab.cluster.text.ReadyClusterText
import com.opensab.cluster.text.englishReadyText
import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageFailureReason
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.InMemoryGarageSecretStore
import com.opensab.logging.Log
import com.opensab.logging.LogSink
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GaragePromptControllerTest {

    private val action = GarageAction(
        id = "g1",
        name = "Casa",
        url = "https://ha.local/api/webhook/garage",
    )

    private fun recordingCues(played: MutableList<Cue>): CuePlayer = object : CuePlayer {
        override fun play(cue: Cue) {
            played += cue
        }
    }

    @Test
    fun confirmFiresWebhookWithSecretTokenPlaysSuccessCueAndAutoDismisses() = runTest {
        val playedCues = mutableListOf<Cue>()
        val cues = recordingCues(playedCues)
        val secrets = InMemoryGarageSecretStore().apply { setToken("g1", action.url, "tok-123") }
        var seenToken: String? = null
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, token ->
                    seenToken = token
                    GarageTriggerResult.Success(200)
                },
                secretStore = secrets,
                cuePlayer = cues,
                resultDisplayMillis = 2_000L,
                scope = backgroundScope,
            )
        )

        controller.present(action)
        assertEquals(GarageStatus.READY, controller.activePrompt.value?.status)

        controller.confirm()
        runCurrent()

        assertEquals("tok-123", seenToken)
        assertEquals(GarageStatus.DONE, controller.activePrompt.value?.status)
        assertEquals(listOf(Cue.SUCCESS), playedCues)

        advanceTimeBy(2_000L)
        runCurrent()
        assertNull(controller.activePrompt.value)
    }

    @Test
    fun failurePlaysFailureCueAndAutoDismisses() = runTest {
        val playedCues = mutableListOf<Cue>()
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ -> GarageTriggerResult.Failure(GarageFailureReason.TIMEOUT) },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = recordingCues(playedCues),
                resultDisplayMillis = 1_500L,
                scope = backgroundScope,
            )
        )

        controller.present(action)
        controller.confirm()
        runCurrent()

        assertEquals(GarageStatus.NOT_SENT, controller.activePrompt.value?.status)
        assertEquals(listOf(Cue.FAILURE), playedCues)

        advanceTimeBy(1_500L)
        runCurrent()
        assertNull(controller.activePrompt.value)
    }

    @Test
    fun theOfferIsWrittenInTheLanguageOfTheRider() = runTest {
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ -> GarageTriggerResult.Success(200) },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = recordingCues(mutableListOf()),
                scope = backgroundScope,
            )
        )
        val page = GaragePromptPageProvider(controller, ReadyClusterText({ "[$it]" }, backgroundScope))
        runCurrent()
        fun lines() = (page.render(1) as ProjectionFrame.LiveScreen).let { listOf(it.headerText, it.contentTextLine2) }

        controller.present(action)
        assertEquals(listOf("[HEADER_GARAGE]", "[GARAGE_OPEN]"), lines())
        controller.confirm()
        runCurrent()
        assertEquals(listOf("[HEADER_GARAGE]", "[GARAGE_DONE]"), lines())
    }

    @Test
    fun pageProviderRespectsLiveContentIconInvariantAndHandlesInput() = runTest {
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ -> GarageTriggerResult.Success(200) },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = recordingCues(mutableListOf()),
                scope = backgroundScope,
            )
        )
        val page = GaragePromptPageProvider(controller, englishReadyText)

        controller.present(action)
        val waitingFrame = page.render(1) as ProjectionFrame.LiveScreen
        assertEquals("Casa", waitingFrame.contentTextLine1)
        assertEquals(IconId.IC_NONE, waitingFrame.contentIconId)
        assertTrue(waitingFrame.contentTextLine2.orEmpty().isNotEmpty())

        assertEquals(NavigationAction.Pop, page.onInput(FunctionId.BACK))
        assertNull(controller.activePrompt.value)
    }

    @Test
    fun cancellingAttachedScopeWhileSendingClearsActivePrompt() = runTest {
        val gate = CompletableDeferred<GarageTriggerResult>()
        val childScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ -> gate.await() },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = recordingCues(mutableListOf()),
                scope = childScope,
            )
        )

        controller.present(action)
        controller.confirm()
        runCurrent()
        assertEquals(GarageStatus.SENDING, controller.activePrompt.value?.status)

        childScope.cancel()
        runCurrent()
        assertNull(
            "Active prompt must clear when session scope cancels mid-request",
            controller.activePrompt.value,
        )
    }

    @Test
    fun presentOnAlreadyCancelledScopeLeavesActivePromptNull() = runTest {
        val cancelledScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)).apply { cancel() }
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ -> GarageTriggerResult.Success(200) },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = recordingCues(mutableListOf()),
                scope = cancelledScope,
            )
        )

        controller.present(action)
        runCurrent()
        assertNull("Presenting on an already-cancelled scope must leave activePrompt null", controller.activePrompt.value)
    }

    @Test
    fun confirmOnAlreadyCancelledScopeClearsActivePrompt() = runTest {
        val childScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ -> GarageTriggerResult.Success(200) },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = recordingCues(mutableListOf()),
                scope = childScope,
            )
        )
        controller.present(action)
        assertEquals(GarageStatus.READY, controller.activePrompt.value?.status)

        childScope.cancel()
        controller.confirm()
        runCurrent()
        assertNull("Confirming on a cancelled scope must not leave prompt stuck in SENDING", controller.activePrompt.value)
    }

    @Test
    fun logsActualMessageInsteadOfSwallowingItBehindTag() = runTest {
        val logged = mutableListOf<String>()
        val sink = LogSink { _, _, message, _ -> if (message != null) logged += message }
        Log.install(sink)
        try {
            val controller = GaragePromptController(
                garageGate(
                    webhookClient = { _, _ -> GarageTriggerResult.Success(200) },
                    secretStore = InMemoryGarageSecretStore(),
                    cuePlayer = recordingCues(mutableListOf()),
                    scope = backgroundScope,
                )
            )
            controller.present(action)
            controller.confirm()
            runCurrent()

            assertTrue("Expected prompt message in logs, got $logged", logged.any { it.contains("garage", ignoreCase = true) })
            assertFalse("Log message must not be a bare class tag", logged.any { it == "GaragePromptController" })
        } finally {
            Log.uninstall(sink)
        }
    }

    @Test
    fun confirmDismissesStalePromptWithoutFiringWebhookWhenActionNoLongerValid() = runTest {
        var actionStillValid = true
        var tokenReads = 0
        var webhookCalls = 0
        val secrets = object : com.opensab.domain.garage.GarageSecretStore {
            override fun getToken(actionId: String, url: String): String? {
                tokenReads++
                return "tok-secret"
            }
            override fun setToken(actionId: String, url: String, token: String?) = Unit
            override fun replaceTokens(changes: List<com.opensab.domain.garage.TokenChange>) = false
            override fun removeToken(actionId: String, url: String) = Unit
            override fun removeAllForAction(actionId: String) = Unit
        }
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ ->
                    webhookCalls++
                    GarageTriggerResult.Success(200)
                },
                secretStore = secrets,
                cuePlayer = recordingCues(mutableListOf()),
                isActionStillValid = { actionStillValid },
                scope = backgroundScope,
            )
        )

        controller.present(action)
        assertEquals(GarageStatus.READY, controller.activePrompt.value?.status)

        // Simulate the action being deleted or edited before the rider confirms on the handlebar.
        actionStillValid = false
        controller.confirm()
        runCurrent()

        assertEquals("Stale action must never trigger webhook", 0, webhookCalls)
        assertEquals("Stale action must not read stored token", 0, tokenReads)
        assertNull("Stale prompt must clear after failed revalidation", controller.activePrompt.value)
    }

    @Test
    fun confirmReadsTokenBoundToPromptedOriginNeverAnotherOriginsToken() = runTest {
        val secrets = InMemoryGarageSecretStore().apply {
            setToken("g1", "https://origin-b.local/hook", "tok-origin-b")
        }
        var seenToken: String? = "sentinel"
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, token ->
                    seenToken = token
                    GarageTriggerResult.Success(200)
                },
                secretStore = secrets,
                cuePlayer = recordingCues(mutableListOf()),
                scope = backgroundScope,
            )
        )

        val originAAction = action.copy(url = "https://origin-a.local/hook")
        controller.present(originAAction)
        controller.confirm()
        runCurrent()

        assertNull("Confirm on origin A must never read or send origin B's token", seenToken)
    }

    @Test
    fun confirmAbortsIfActionBecomesInvalidBetweenTokenReadAndWebhookTrigger() = runTest {
        var valid = true
        var webhookCalls = 0
        val secrets = object : com.opensab.domain.garage.GarageSecretStore {
            override fun getToken(actionId: String, url: String): String? {
                // Simulate concurrent edit invalidating the action while reading the secret.
                valid = false
                return "tok-a"
            }
            override fun setToken(actionId: String, url: String, token: String?) = Unit
            override fun replaceTokens(changes: List<com.opensab.domain.garage.TokenChange>) = false
            override fun removeToken(actionId: String, url: String) = Unit
            override fun removeAllForAction(actionId: String) = Unit
        }
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ ->
                    webhookCalls++
                    GarageTriggerResult.Success(200)
                },
                secretStore = secrets,
                cuePlayer = recordingCues(mutableListOf()),
                isActionStillValid = { valid },
                scope = backgroundScope,
            )
        )

        controller.present(action)
        controller.confirm()
        runCurrent()

        assertEquals(0, webhookCalls)
        assertNull(controller.activePrompt.value)
    }

    @Test
    fun unansweredPromptExpiresAndLateSelectFiresNothing() = runTest {
        var calls = 0
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ ->
                    calls++
                    GarageTriggerResult.Success(200)
                },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = recordingCues(mutableListOf()),
                scope = backgroundScope,
            )
        )
        val page = GaragePromptPageProvider(controller, englishReadyText)
        controller.present(action)

        advanceTimeBy(89_000L)
        runCurrent()
        assertEquals(GarageStatus.READY, controller.activePrompt.value?.status)

        advanceTimeBy(2_000L)
        runCurrent()
        assertNull(controller.activePrompt.value)

        page.onInput(FunctionId.SELECT)
        runCurrent()
        assertEquals(0, calls)
    }

    @Test
    fun promptThatSleptThroughItsLifetimeCannotBeConfirmed() = runTest {
        var calls = 0
        var clock = 0L
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ ->
                    calls++
                    GarageTriggerResult.Success(200)
                },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = recordingCues(mutableListOf()),
                clockMillis = { clock },
                scope = backgroundScope,
            )
        )
        controller.present(action)

        // Deep sleep: the clock moves on while coroutine delays stand still.
        clock = 10L * 60L * 1_000L
        controller.confirm()
        runCurrent()

        assertEquals(0, calls)
        assertNull(controller.activePrompt.value)
    }

    @Test
    fun expiryOfAnOldPromptNeverRemovesANewerOne() = runTest {
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ -> GarageTriggerResult.Success(200) },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = recordingCues(mutableListOf()),
                scope = backgroundScope,
            )
        )
        controller.present(action)
        advanceTimeBy(60_000L)
        controller.dismiss()
        controller.present(action)

        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(GarageStatus.READY, controller.activePrompt.value?.status)

        advanceTimeBy(31_000L)
        runCurrent()
        assertNull(controller.activePrompt.value)
    }

    @Test
    fun lostAnswerAsksTheRiderToCheckTheDoorAndIsNeverRetried() = runTest {
        var calls = 0
        val controller = GaragePromptController(
            garageGate(
                webhookClient = { _, _ ->
                    calls++
                    GarageTriggerResult.Failure(GarageFailureReason.ANSWER_LOST)
                },
                secretStore = InMemoryGarageSecretStore(),
                cuePlayer = recordingCues(mutableListOf()),
                scope = backgroundScope,
            )
        )
        val page = GaragePromptPageProvider(controller, englishReadyText)
        controller.present(action)
        controller.confirm()
        runCurrent()

        assertEquals(GarageStatus.UNCERTAIN, controller.activePrompt.value?.status)
        assertEquals("Check the door", (page.render(1) as ProjectionFrame.LiveScreen).contentTextLine2)

        page.onInput(FunctionId.SELECT)
        advanceTimeBy(60_000L)
        runCurrent()
        assertEquals(1, calls)
        assertNull(controller.activePrompt.value)
    }
}
