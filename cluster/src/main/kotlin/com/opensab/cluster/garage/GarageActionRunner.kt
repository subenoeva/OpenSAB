package com.opensab.cluster.garage

import com.opensab.domain.audio.Cue
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageFailureReason
import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.GarageWebhookClient
import com.opensab.logging.Log
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SessionParticipant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class GarageRunStatus {
    SENDING,
    DONE,
    FAILED,

    /** The request went out and no answer came back: only the rider can tell whether the door moved. */
    UNCERTAIN
}

/** The action the rider fired and how it is going. */
data class GarageRun(val action: GarageAction, val status: GarageRunStatus)

/**
 * Fires the webhooks the rider asks for from the garage page, one at a time.
 *
 * It belongs to the session and not to the page: a request already sent cannot be taken back, so
 * leaving the page must neither cancel it nor let the rider come back and send it again. Most
 * garage doors toggle, and a second request would close what the first one opened. [run] therefore
 * stays set from the press until the result has been shown, and [fire] refuses everything meanwhile.
 *
 * [isActionStillValid] has to read what is saved and not a copy that may lag behind it. It is asked
 * once per request, right before sending; what is saved after that answer no longer stops it.
 *
 * [fire] and the two session callbacks all run on the session's confined dispatcher.
 */
class GarageActionRunner(
    private val webhookClient: GarageWebhookClient,
    private val secretStore: GarageSecretStore,
    private val cuePlayer: CuePlayer,
    private val isActionStillValid: suspend (GarageAction) -> Boolean,
    private val resultDisplayMillis: Long = DEFAULT_RESULT_DISPLAY_MILLIS,
) : SessionParticipant {

    override val name: String = "garage-actions"

    private val _run = MutableStateFlow<GarageRun?>(null)
    val run: StateFlow<GarageRun?> = _run.asStateFlow()

    private var sessionScope: CoroutineScope? = null
    private var job: Job? = null

    override fun onSessionStarted(session: SabSession) {
        sessionScope = session.scope
    }

    override fun onSessionClosing(session: SabSession) {
        sessionScope = null
        job?.cancel()
        job = null
        _run.value = null
    }

    /** False when nothing was sent: no session, or another run still on screen. */
    fun fire(action: GarageAction): Boolean {
        val scope = sessionScope ?: return false
        if (!_run.compareAndSet(null, GarageRun(action, GarageRunStatus.SENDING))) return false
        job = scope.launch {
            val status = send(action)
            _run.value = GarageRun(action, status)
            cuePlayer.play(if (status == GarageRunStatus.DONE) Cue.SUCCESS else Cue.FAILURE)
            delay(resultDisplayMillis)
            _run.value = null
        }
        return true
    }

    private suspend fun send(action: GarageAction): GarageRunStatus = try {
        val token = secretStore.getToken(action.id, action.url)
        // Asked last, with nothing between the answer and the request. It may suspend, and a session
        // that closes meanwhile cancels it there, so the request is never made.
        if (!isActionStillValid(action)) {
            Log.i("Garage action id=%s changed or removed before it was sent", action.id)
            GarageRunStatus.FAILED
        } else {
            when (val result = webhookClient.trigger(action, token)) {
                is GarageTriggerResult.Success -> GarageRunStatus.DONE
                is GarageTriggerResult.Failure ->
                    if (result.reason == GarageFailureReason.ANSWER_LOST) GarageRunStatus.UNCERTAIN else GarageRunStatus.FAILED
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The type only: a message could carry the webhook URL.
        Log.w("Garage action id=%s failed: %s", action.id, e.javaClass.simpleName)
        GarageRunStatus.FAILED
    }

    private companion object {
        const val DEFAULT_RESULT_DISPLAY_MILLIS = 2_500L
    }
}
