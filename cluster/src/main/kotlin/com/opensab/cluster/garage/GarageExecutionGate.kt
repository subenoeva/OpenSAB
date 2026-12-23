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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * Where an action is offered. The hold-down shortcut opens the garage page, so it is [MENU] too.
 * [PHONE] is an action the rider picked on the phone, which the cluster is not showing.
 */
enum class GarageRoute { PROMPT, MENU, PHONE }

/** What [GarageExecutionGate.submit] did with a press. Only [ACCEPTED] can lead to a request. */
enum class GarageAdmission {
    ACCEPTED,

    /** Another request is in flight, or this one was already asked for. It is not queued. */
    BUSY,
    EXPIRED,

    /** Replaced, withdrawn, or from another session. */
    INVALID,
    NO_SESSION,
}

/**
 * The only way out for the rider's webhooks during a session: every route shows its action here,
 * gets a [GarageReference] and hands it back to send it.
 *
 * Most garage doors toggle, and a second request would close what the first one opened. So there is
 * one request in flight at most, whatever the route, and it holds its place until the client has
 * really let go of it: neither dismissing the prompt nor closing the session frees it any earlier.
 * A press refused meanwhile is lost, never queued or repeated. A route also keeps its result on
 * screen for [resultDisplayMillis] and takes nothing new until then, and meanwhile no other route can
 * send that same action again.
 *
 * A hold on the phone lasts a second, long enough for the cluster to have sent the same thing and be
 * done. So a request from the cluster takes back what the phone had on offer, and so does a prompt.
 *
 * [isStillValid] has to read what is saved and not a copy that may lag behind it. It is asked before
 * reading the token and again right before sending; what is saved after that no longer stops it.
 *
 * [clockMillis] must be monotonic and, on a phone, keep counting while the CPU sleeps: coroutine
 * delays pause in deep sleep and could leave an old reference armed.
 *
 * Settings withdraw prompts from another thread, so everything that changes is guarded by [lock].
 */
class GarageExecutionGate(
    private val webhookClient: GarageWebhookClient,
    private val secretStore: GarageSecretStore,
    private val cuePlayer: CuePlayer,
    private val isStillValid: suspend (GarageRoute, GarageAction) -> Boolean,
    private val resultDisplayMillis: Long = DEFAULT_RESULT_DISPLAY_MILLIS,
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) : SessionParticipant {

    private class InFlight(val offered: GaragePresentation, val session: GarageSession?, val job: Job) {
        val reference get() = offered.reference
        var told = false
    }

    override val name: String = "garage-actions"

    private val lock = Any()
    private val shown = GarageRoute.entries.associateWith { MutableStateFlow<GaragePresentation?>(null) }
    private var sessionScope: CoroutineScope? = null
    private var inFlight: InFlight? = null

    private val _session = MutableStateFlow<GarageSession?>(null)

    /** The session there is to offer anything in. Another one each time, even for the same motorcycle. */
    val session: StateFlow<GarageSession?> = _session.asStateFlow()

    private val _result = MutableStateFlow<GarageResult?>(null)

    /**
     * How the last request of this session ended, for whoever was not looking when it was shown. One
     * the rider dismissed counts as [GarageStatus.UNCERTAIN] until the client lets go of it.
     */
    val result: StateFlow<GarageResult?> = _result.asStateFlow()

    /** The request that is going, or showing how it went, whatever route it left by. */
    val running: Flow<GarageView?> = combine(shown.values) { all ->
        all.firstOrNull { it != null && it.status != GarageStatus.READY }?.view
    }.distinctUntilChanged()

    /** What the cluster has in front of the rider. The proximity prompt goes before the menu. */
    val view: Flow<GarageView?> =
        combine(shownOn(GarageRoute.PROMPT), shownOn(GarageRoute.MENU)) { prompt, menu -> (prompt ?: menu)?.view }
            .distinctUntilChanged()

    /** The clock of [GarageResult.atMillis]. */
    fun now(): Long = clockMillis()

    fun shownOn(route: GarageRoute): StateFlow<GaragePresentation?> = shown.getValue(route)

    override fun onSessionStarted(session: SabSession) = open(session.scope)

    override fun onSessionClosing(session: SabSession) = close()

    fun open(scope: CoroutineScope) {
        close()
        synchronized(lock) {
            sessionScope = scope
            _session.value = GarageSession()
        }
    }

    fun close() {
        synchronized(lock) {
            sessionScope = null
            _session.value = null
            _result.value = null
            shown.values.forEach { it.value = null }
            inFlight?.job
        }?.cancel()
    }

    /**
     * Puts [action] on offer in [route] in place of what was there. Null when nothing can be: no
     * session, or a request of that route still going or showing how it went.
     */
    fun present(route: GarageRoute, action: GarageAction, lifetimeMillis: Long? = null): GarageReference? {
        val reference = GarageReference(lifetimeMillis?.let { clockMillis() + it })
        synchronized(lock) {
            val scope = activeScope() ?: return null
            val here = shown.getValue(route)
            if ((here.value?.status ?: GarageStatus.READY) != GarageStatus.READY) return null
            here.value = GaragePresentation(reference, action, GarageStatus.READY)
            if (route == GarageRoute.PROMPT) takeBackFromPhone()
            if (lifetimeMillis != null) scope.launch { expire(reference, lifetimeMillis) }
        }
        return reference
    }

    /** Takes back an offer nobody has answered. False when it is not one: a request goes on. */
    fun withdraw(reference: GarageReference): Boolean = synchronized(lock) {
        (current(reference)?.value?.status == GarageStatus.READY).also { if (it) clear(reference) }
    }

    /** Clears [route] whatever it shows, and cancels its request if it was going. */
    fun dismiss(route: GarageRoute) {
        synchronized(lock) {
            val here = shown.getValue(route)
            val going = inFlight?.takeIf { it.reference === here.value?.reference }
            if (going != null) tell(going, GarageStatus.UNCERTAIN)
            here.value = null
            going?.job
        }?.cancel()
    }

    fun submit(reference: GarageReference): GarageAdmission {
        val session: Job
        val job = synchronized(lock) {
            val scope = activeScope() ?: return GarageAdmission.NO_SESSION
            if (reference.hasExpired()) {
                clear(reference)
                return GarageAdmission.EXPIRED
            }
            val (route, here) = shown.entries.firstOrNull { it.value.value?.reference === reference }
                ?: return GarageAdmission.INVALID
            val offered = here.value?.takeIf { it.status == GarageStatus.READY && inFlight == null }
                ?: return GarageAdmission.BUSY
            if (shown.values.any { it.value?.run { status != GarageStatus.READY && action.id == offered.action.id } == true }) {
                return GarageAdmission.BUSY
            }
            if (route != GarageRoute.PHONE) takeBackFromPhone()
            here.value = offered.copy(status = GarageStatus.SENDING)
            // Not a child of the session, which waits for its children to close: a client that is slow to
            // let go keeps its place here and holds up nobody else.
            CoroutineScope(scope.coroutineContext + Job()).launch(start = CoroutineStart.LAZY) { run(route, offered, scope) }
                .also {
                    inFlight = InFlight(offered, _session.value, it)
                    session = scope.coroutineContext.job
                }
        }
        // For a session that dies without telling: [close] is what normally cancels it.
        val withSession = session.invokeOnCompletion {
            synchronized(lock) { clear(reference) }
            job.cancel()
        }
        // Also when it is cancelled before it starts.
        job.invokeOnCompletion {
            withSession.dispose()
            synchronized(lock) {
                // Cancelled before it could even start.
                inFlight?.takeIf { it.reference === reference && !it.told }?.let { tell(it, GarageStatus.NOT_SENT) }
                release(reference)
                clear(reference)
            }
        }
        job.start()
        return GarageAdmission.ACCEPTED
    }

    private suspend fun run(route: GarageRoute, offered: GaragePresentation, session: CoroutineScope) {
        // It expired or its session ended while it was being checked: it goes away as if nobody had answered it.
        val status = send(route, offered, session)
        // A prompt for something that is no longer so just goes away. On the page the rider asked for it.
        if (status == null || (status == GarageStatus.INVALID && route == GarageRoute.PROMPT)) {
            conclude(offered.reference, GarageStatus.NOT_SENT)
            return
        }
        val stillShown = synchronized(lock) {
            conclude(offered.reference, status)
            release(offered.reference)
            current(offered.reference)?.let { it.value = offered.copy(status = status) } != null
        }
        if (!stillShown) return
        cuePlayer.play(if (status == GarageStatus.DONE) Cue.SUCCESS else Cue.FAILURE)
        delay(resultDisplayMillis)
    }

    private suspend fun send(route: GarageRoute, offered: GaragePresentation, session: CoroutineScope): GarageStatus? {
        val action = offered.action
        var asked = false
        return try {
            if (!isStillValid(route, action)) return changed(action)
            val token = secretStore.getToken(action.id, action.url)
            // Asked last, with nothing between the answer and the request. It may suspend, and a session
            // that closes meanwhile cancels it there, so the request is never made.
            if (!isStillValid(route, action)) return changed(action)
            if (offered.reference.hasExpired()) {
                Log.i("Garage action id=%s expired before it was sent", action.id)
                return null
            }
            // Cancelled but waiting for a child, it has not told anyone yet.
            if (!session.isActive) return null
            asked = true
            when (val result = webhookClient.trigger(action, token)) {
                is GarageTriggerResult.Success -> GarageStatus.DONE
                is GarageTriggerResult.Failure -> statusOf(result.reason)
            }
        } catch (e: CancellationException) {
            conclude(offered.reference, if (asked) GarageStatus.UNCERTAIN else GarageStatus.NOT_SENT)
            throw e
        } catch (e: Exception) {
            // The type only: a message could carry the webhook URL.
            Log.w("Garage action id=%s failed: %s", action.id, e.javaClass.simpleName)
            // Nobody knows how far a client that breaks had got.
            if (asked) GarageStatus.UNCERTAIN else GarageStatus.NOT_SENT
        }
    }

    private fun conclude(reference: GarageReference, status: GarageStatus) = synchronized(lock) {
        inFlight?.takeIf { it.reference === reference }?.let {
            tell(it, status)
            it.told = true
        }
    }

    private fun changed(action: GarageAction): GarageStatus {
        Log.i("Garage action id=%s changed or removed before it was sent", action.id)
        return GarageStatus.INVALID
    }

    private fun statusOf(reason: GarageFailureReason): GarageStatus = when (reason) {
        GarageFailureReason.ANSWER_LOST -> GarageStatus.UNCERTAIN
        GarageFailureReason.HTTP_STATUS -> GarageStatus.REFUSED
        GarageFailureReason.INVALID_URL,
        GarageFailureReason.INVALID_TOKEN,
        GarageFailureReason.CLEARTEXT_NOT_LOCAL,
        GarageFailureReason.LOCAL_NETWORK_DENIED,
        GarageFailureReason.HOST_NOT_FOUND,
        GarageFailureReason.TIMEOUT,
        GarageFailureReason.TLS,
        GarageFailureReason.CONNECTION -> GarageStatus.NOT_SENT
    }

    /** Short waits instead of one long delay, so a phone waking from deep sleep notices promptly. */
    private suspend fun expire(reference: GarageReference, lifetimeMillis: Long) {
        var left = lifetimeMillis
        while (left > 0 && !reference.hasExpired()) {
            val step = minOf(EXPIRY_CHECK_MILLIS, left)
            delay(step)
            left -= step
            if (synchronized(lock) { current(reference) } == null) return
        }
        if (withdraw(reference)) Log.i("Garage prompt expired unanswered")
    }

    private fun GarageReference.hasExpired(): Boolean = expiresAtMillis?.let { clockMillis() >= it } == true

    // The rest is only called with the lock held.

    /** Null, and nothing on offer any more, when there is no session to send in. */
    private fun activeScope(): CoroutineScope? = sessionScope?.takeIf { it.isActive }
        ?: null.also { shown.values.forEach { it.value = null } }

    private fun current(reference: GarageReference): MutableStateFlow<GaragePresentation?>? =
        shown.values.firstOrNull { it.value?.reference === reference }

    /** What it is offering. A request of its own goes on. */
    private fun takeBackFromPhone() {
        val onPhone = shown.getValue(GarageRoute.PHONE)
        if (onPhone.value?.status == GarageStatus.READY) onPhone.value = null
    }

    private fun clear(reference: GarageReference) {
        current(reference)?.value = null
    }

    /** Nothing for a session that is over: whoever is there now did not ask for it. */
    private fun tell(request: InFlight, status: GarageStatus) {
        val session = request.session?.takeIf { it === _session.value } ?: return
        _result.value = GarageResult(request.offered.copy(status = status).view, session, clockMillis())
    }

    private fun release(reference: GarageReference) {
        if (inFlight?.reference === reference) inFlight = null
    }

    companion object {
        const val DEFAULT_RESULT_DISPLAY_MILLIS = 2_500L
        private const val EXPIRY_CHECK_MILLIS = 5_000L
    }
}
