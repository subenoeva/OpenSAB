package com.opensab.cluster.garage

import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageFailureReason
import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.GarageWebhookClient
import com.opensab.logging.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Visual state of an active garage prompt on the motorcycle cluster. */
enum class GaragePromptStatus {
    WAITING_CONFIRM,
    SENDING,
    SUCCEEDED,
    FAILED,

    /** The request went out and no answer came back: only the rider can tell whether the door moved. */
    UNCERTAIN,
}

/** [promptId] tells one prompt from the next, even for the same door. */
data class GaragePromptState(
    val action: GarageAction,
    val status: GaragePromptStatus = GaragePromptStatus.WAITING_CONFIRM,
    val promptId: Long = 0L,
)

/**
 * Single owner of the live garage-prompt lifecycle during a session.
 *
 * **Owner:** [GarageGeofenceParticipant] binds and unbinds the session [CoroutineScope];
 * [GaragePromptPageProvider] reads [activePrompt] and delegates handlebar confirmation/dismissal
 * here. All state and scope transitions are serialized under [lock].
 *
 * An unanswered prompt lives for [promptLifetimeMillis] at most. [clockMillis] must be monotonic and,
 * on a phone, keep counting while the CPU sleeps: [confirm] checks it, because coroutine delays pause
 * in deep sleep and the expiry job alone could leave an old prompt armed.
 */
class GaragePromptController(
    private val webhookClient: GarageWebhookClient,
    private val secretStore: GarageSecretStore,
    private val cuePlayer: CuePlayer,
    private val isActionStillValid: suspend (GarageAction) -> Boolean = { true },
    private val resultDisplayMillis: Long = DEFAULT_RESULT_DISPLAY_MILLIS,
    private val promptLifetimeMillis: Long = DEFAULT_PROMPT_LIFETIME_MILLIS,
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val _activePrompt = MutableStateFlow<GaragePromptState?>(null)
    val activePrompt: StateFlow<GaragePromptState?> = _activePrompt.asStateFlow()

    private val lock = Any()
    private var activeRunId: Long = 0L
    private var sessionScope: CoroutineScope? = null
    private var triggerJob: Job? = null
    private var presentedAtMillis: Long = 0L
    private var lastPromptId: Long = 0L

    fun attach(scope: CoroutineScope) {
        synchronized(lock) {
            sessionScope = scope
        }
    }

    fun detach() {
        val jobToCancel = synchronized(lock) {
            ++activeRunId
            val job = triggerJob
            triggerJob = null
            _activePrompt.value = null
            sessionScope = null
            job
        }
        jobToCancel?.cancel()
    }

    fun present(action: GarageAction) {
        synchronized(lock) {
            val scope = sessionScope ?: return
            if (!scope.isActive) return
            if (_activePrompt.value != null) return
            val prompt = GaragePromptState(action, GaragePromptStatus.WAITING_CONFIRM, ++lastPromptId)
            presentedAtMillis = clockMillis()
            _activePrompt.value = prompt
            scope.launch { expire(prompt) }
        }
        Log.i("Presenting garage prompt for action=%s", action.id)
    }

    /** Short waits instead of one long delay, so a phone waking from deep sleep notices promptly. */
    private suspend fun expire(prompt: GaragePromptState) {
        var waited = 0L
        while (waited < promptLifetimeMillis) {
            val step = minOf(EXPIRY_CHECK_MILLIS, promptLifetimeMillis - waited)
            delay(step)
            waited += step
            synchronized(lock) {
                if (_activePrompt.value !== prompt) return
                if (waited >= promptLifetimeMillis || isExpired()) {
                    _activePrompt.value = null
                    Log.i("Garage prompt for action=%s expired unanswered", prompt.action.id)
                    return
                }
            }
        }
    }

    private fun isExpired(): Boolean = clockMillis() - presentedAtMillis >= promptLifetimeMillis

    /** Removes the unanswered prompt for [action]. A request the rider already confirmed goes on. */
    fun withdraw(action: GarageAction) {
        synchronized(lock) {
            val current = _activePrompt.value ?: return
            if (current.action != action || current.status != GaragePromptStatus.WAITING_CONFIRM) return
            _activePrompt.value = null
        }
        Log.i("Garage prompt for action=%s withdrawn: rider left the zone", action.id)
    }

    fun confirm() {
        var jobToCancel: Job? = null
        var jobToStart: Job? = null
        synchronized(lock) {
            val current = _activePrompt.value ?: return
            if (current.status != GaragePromptStatus.WAITING_CONFIRM) return
            val scope = sessionScope ?: return
            if (!scope.isActive || isExpired()) {
                _activePrompt.value = null
                return
            }

            val runId = ++activeRunId
            jobToCancel = triggerJob
            _activePrompt.value = current.copy(status = GaragePromptStatus.SENDING)
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (!isActionStillValid(current.action)) {
                        Log.i("Garage action id=%s changed or removed before trigger; dismissing prompt", current.action.id)
                        return@launch
                    }
                    val token = secretStore.getToken(current.action.id, current.action.url)
                    if (!isActionStillValid(current.action)) {
                        Log.i("Garage action id=%s invalidated before webhook trigger; dismissing prompt", current.action.id)
                        return@launch
                    }
                    val result = webhookClient.trigger(current.action, token)
                    when (result) {
                        is GarageTriggerResult.Success -> {
                            Log.i("Garage webhook succeeded (HTTP %d)", result.httpCode)
                            if (!updatePromptIfCurrent(runId, current.copy(status = GaragePromptStatus.SUCCEEDED))) {
                                return@launch
                            }
                            cuePlayer.play(Cue.SUCCESS)
                        }
                        is GarageTriggerResult.Failure -> {
                            Log.w("Garage webhook failed: %s (HTTP %s)", result.reason, result.httpCode ?: "-")
                            val status = if (result.reason == GarageFailureReason.ANSWER_LOST) {
                                GaragePromptStatus.UNCERTAIN
                            } else {
                                GaragePromptStatus.FAILED
                            }
                            if (!updatePromptIfCurrent(runId, current.copy(status = status))) {
                                return@launch
                            }
                            cuePlayer.play(Cue.FAILURE)
                        }
                    }
                    delay(resultDisplayMillis)
                } finally {
                    resetIfCurrent(runId)
                }
            }
            triggerJob = job
            job.invokeOnCompletion { resetIfCurrent(runId) }
            jobToStart = job
        }
        jobToCancel?.cancel()
        jobToStart?.start()
    }

    fun dismiss() {
        val jobToCancel = synchronized(lock) {
            ++activeRunId
            val job = triggerJob
            triggerJob = null
            _activePrompt.value = null
            job
        }
        jobToCancel?.cancel()
    }

    private fun updatePromptIfCurrent(runId: Long, next: GaragePromptState): Boolean = synchronized(lock) {
        if (activeRunId != runId) return false
        _activePrompt.value = next
        true
    }

    private fun resetIfCurrent(runId: Long) {
        synchronized(lock) {
            if (activeRunId == runId) {
                triggerJob = null
                _activePrompt.value = null
            }
        }
    }

    companion object {
        const val DEFAULT_RESULT_DISPLAY_MILLIS = 2_500L
        const val DEFAULT_PROMPT_LIFETIME_MILLIS = 90_000L
        private const val EXPIRY_CHECK_MILLIS = 5_000L
    }
}
