package com.opensab.app.ui.garage

import com.opensab.cluster.garage.GarageExecutionGate
import com.opensab.cluster.garage.GaragePresentation
import com.opensab.cluster.garage.GarageResult
import com.opensab.cluster.garage.GarageRoute
import com.opensab.cluster.garage.GarageSession
import com.opensab.cluster.garage.GarageStatus
import com.opensab.cluster.garage.GarageView
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.garage.GarageAction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.transformLatest

/**
 * The garage as the phone touches it: what there is to hold and what became of it. Everything goes
 * out by the [gate], and the screens get neither the URL nor the body nor the token.
 *
 * One per ViewModel, and only on the main thread. An alert or a call takes the offer away, so a hold
 * that was under way has nothing left to send.
 */
class GarageTouch(
    private val gate: GarageExecutionGate,
    private val actions: StateFlow<List<GarageAction>>,
    private val alert: StateFlow<CrashAlertState>,
    private val call: StateFlow<CallInfo?>,
) {
    private data class Around(val session: GarageSession?, val interrupted: Boolean, val running: GarageView?)

    /** What to say and, unless it is still going, when it stops being news. */
    private data class Told(val feedback: GarageFeedback, val untilMillis: Long?)

    /** A press the gate did not take. It is news until another request ends after [last]. */
    private class Refusal(val feedback: GarageFeedback, val atMillis: Long, val last: GarageResult?)

    /** What the rider did in [session], and nothing in any other. [read] is a result already left behind. */
    private data class Rider(
        val session: GarageSession? = null,
        val chosen: String? = null,
        val refusal: Refusal? = null,
        val read: GarageResult? = null,
    )

    private val rider = MutableStateFlow(Rider())

    private val around: Flow<Around> = combine(gate.session, alert, call, gate.running) { session, alert, call, running ->
        Around(session, isInterruption(alert, call), running)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val feedback: Flow<GarageFeedback?> = combine(gate.session, gate.running, gate.result, rider) { session, running, result, _ ->
        toldOf(session, running, result)
    }.distinctUntilChanged().transformLatest { told ->
        // By the clock and in short waits: a delay alone does not count the time the phone sleeps.
        while (told != null) {
            val left = told.untilMillis?.minus(gate.now())
            if (left != null && left <= 0) break
            emit(told.feedback)
            delay(minOf(left ?: return@transformLatest, FRESH_CHECK_MILLIS))
        }
        emit(null)
    }.distinctUntilChanged()

    private val chosenAndSaid: Flow<Pair<String?, GarageFeedback?>> = combine(rider, feedback) { rider, said -> rider.chosen to said }

    /**
     * For the dashboard, or null when it has nothing to offer. Collecting it is what puts the chosen
     * action on offer, and it is taken back when nobody collects any more.
     */
    val panel: Flow<GaragePanel?> =
        combine(around, actions, gate.shownOn(GarageRoute.PROMPT), gate.shownOn(GarageRoute.PHONE), chosenAndSaid) { around, list, prompt, own, (_, said) ->
            val prompted = prompt?.takeIf { it.status == GarageStatus.READY }
            val chosen = list.singleOrNull() ?: list.firstOrNull { it.id == riderIn(around.session).chosen }
            // One thing at a time: the prompt goes first, and nothing is on offer while a request is going.
            val wanted = chosen.takeIf { around.session != null && !around.interrupted && around.running == null && prompted == null }
            offer(wanted, own)
            if (around.session == null || around.interrupted || (list.isEmpty() && prompted == null && around.running == null)) {
                return@combine null
            }
            GaragePanel(
                offer = (prompted ?: own?.takeIf { it.status == GarageStatus.READY && it.action == wanted })
                    ?.view?.takeIf { around.running == null },
                choices = if (list.size > 1 && prompted == null) choicesOf(list, chosen) else emptyList(),
                feedback = said,
            )
        }.distinctUntilChanged().onCompletion { takeBack() }

    /** For riding mode, about what the cluster is showing. Away from a page [onPage] there is nothing to tell. */
    fun riding(onPage: Flow<Boolean>): Flow<RidingGarage> = combine(around, gate.view, feedback, gate.result, onPage) { around, view, said, result, here ->
        if (!here) {
            rider.value = Rider(around.session, read = result)
            return@combine RidingGarage()
        }
        RidingGarage(
            offer = view?.takeIf { it.status == GarageStatus.READY && around.session != null && !around.interrupted && around.running == null },
            feedback = said,
        )
    }.distinctUntilChanged()

    fun choose(id: String) {
        rider.value = Rider(gate.session.value, chosen = id, read = gate.result.value)
    }

    /** Sends [offer] if it still can be. What is on screen may be behind, so all of it is asked again. */
    fun confirm(offer: GarageView) {
        if (isInterruption(alert.value, call.value)) return
        val session = gate.session.value
        val refused = gate.submit(offer.reference).outcome()
        // With a request on the screen, what the rider needs to know is how that one goes.
        val another = GarageRoute.entries.any { route -> gate.shownOn(route).value?.let { it.status != GarageStatus.READY } == true }
        val refusal = refused?.takeUnless { another }
            ?.let { Refusal(GarageFeedback(offer.name, it), gate.now(), gate.result.value) }
        rider.value = riderIn(session).copy(refusal = refusal)
    }

    /** Whoever is connected now, another motorcycle or the same one later, has chosen and sent nothing yet. */
    private fun riderIn(session: GarageSession?): Rider = rider.value.takeIf { it.session === session } ?: Rider(session)

    private fun toldOf(session: GarageSession?, running: GarageView?, result: GarageResult?): Told? {
        if (session == null) return null
        val rider = riderIn(session)
        val ended = result?.takeIf { it.session === session && it !== rider.read }
        val refusal = rider.refusal?.takeIf { it.last === result }
        return when {
            running?.status == GarageStatus.SENDING -> Told(GarageFeedback(running.name, GarageOutcome.SENDING), null)
            refusal != null -> Told(refusal.feedback, refusal.atMillis + FRESH_MILLIS)
            else -> ended?.view?.status?.outcome()?.let { Told(GarageFeedback(ended.view.name, it), ended.atMillis + FRESH_MILLIS) }
        }
    }

    private fun offer(wanted: GarageAction?, own: GaragePresentation?) {
        val ready = own?.takeIf { it.status == GarageStatus.READY }
        when {
            wanted == null -> ready?.let { gate.withdraw(it.reference) }
            ready?.action != wanted -> gate.present(GarageRoute.PHONE, wanted)
        }
    }

    private fun takeBack() {
        gate.shownOn(GarageRoute.PHONE).value?.let { gate.withdraw(it.reference) }
    }

    private fun choicesOf(list: List<GarageAction>, chosen: GarageAction?): List<GarageChoice> = list.mapIndexed { index, action ->
        val shared = list.count { it.name.trim().equals(action.name.trim(), ignoreCase = true) } > 1
        GarageChoice(action.id, action.name, (index + 1).takeIf { shared }, chosen = action == chosen)
    }

    private companion object {
        /** Later than this, what happened to the door is no longer what the message says. */
        const val FRESH_MILLIS = 60_000L
        const val FRESH_CHECK_MILLIS = 1_000L

        fun isInterruption(alert: CrashAlertState, call: CallInfo?): Boolean =
            alert !is CrashAlertState.Idle || call?.status == CallStatus.RINGING || call?.status == CallStatus.ACTIVE
    }
}
