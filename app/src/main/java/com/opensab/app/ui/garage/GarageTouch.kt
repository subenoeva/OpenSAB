package com.opensab.app.ui.garage

import com.opensab.cluster.garage.GarageExecutionGate
import com.opensab.cluster.garage.GaragePresentation
import com.opensab.cluster.garage.GarageRoute
import com.opensab.cluster.garage.GarageStatus
import com.opensab.cluster.garage.GarageView
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.garage.GarageAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onCompletion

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
    private data class Around(val open: Boolean, val interrupted: Boolean, val running: GarageView?)
    private data class Rider(val chosen: String? = null, val feedback: GarageFeedback? = null)

    private val rider = MutableStateFlow(Rider())

    /** Kept while nobody looks: what was going then has to be accounted for on the way back. */
    private var sending: GarageView? = null

    private val around: Flow<Around> = combine(gate.isOpen, alert, call, gate.running) { open, alert, call, running ->
        Around(open, isInterruption(alert, call), running)
    }

    /**
     * For the dashboard, or null when it has nothing to offer. Collecting it is what puts the chosen
     * action on offer, and it is taken back when nobody collects any more.
     */
    val panel: Flow<GaragePanel?> =
        combine(around, actions, gate.shownOn(GarageRoute.PROMPT), gate.shownOn(GarageRoute.PHONE), rider) { around, list, prompt, own, _ ->
            follow(around)
            val prompted = prompt?.takeIf { it.status == GarageStatus.READY }
            val chosen = list.singleOrNull() ?: list.firstOrNull { it.id == rider.value.chosen }
            // One thing at a time: the prompt goes first, and nothing is on offer while a request is going.
            val wanted = chosen.takeIf { around.open && !around.interrupted && around.running == null && prompted == null }
            offer(wanted, own)
            if (!around.open || around.interrupted || (list.isEmpty() && prompted == null && around.running == null)) {
                return@combine null
            }
            GaragePanel(
                offer = (prompted ?: own?.takeIf { it.status == GarageStatus.READY && it.action == wanted })
                    ?.view?.takeIf { around.running == null },
                choices = if (list.size > 1 && prompted == null) choicesOf(list, chosen) else emptyList(),
                feedback = rider.value.feedback,
            )
        }.distinctUntilChanged().onCompletion { takeBack() }

    /** For riding mode, about what the cluster is showing. Away from a page [onPage] there is nothing to tell. */
    fun riding(onPage: Flow<Boolean>): Flow<RidingGarage> = combine(around, gate.view, rider, onPage) { around, view, _, here ->
        follow(around)
        if (!here) {
            rider.value = Rider()
            return@combine RidingGarage()
        }
        RidingGarage(
            offer = view?.takeIf { it.status == GarageStatus.READY && around.open && !around.interrupted && around.running == null },
            feedback = rider.value.feedback,
        )
    }.distinctUntilChanged()

    fun choose(id: String) {
        rider.value = Rider(chosen = id)
    }

    /** Sends [offer] if it still can be. What is on screen may be behind, so all of it is asked again. */
    fun confirm(offer: GarageView) {
        if (isInterruption(alert.value, call.value)) return
        rider.value = rider.value.copy(feedback = gate.submit(offer.reference).outcome()?.let { GarageFeedback(offer.name, it) })
    }

    private fun follow(around: Around) {
        if (!around.open) {
            // Another motorcycle, or none: neither the choice nor the result was made there.
            sending = null
            rider.value = Rider()
            return
        }
        val running = around.running
        if (running != null) {
            running.status.outcome()?.let { say(running.name, it) }
            sending = running.takeIf { it.status == GarageStatus.SENDING }
        } else {
            // It left the screen without saying how it went, and unless nothing was sent the door may have moved.
            sending?.let { say(it.name, if (gate.wentUnsent(it.reference)) GarageOutcome.NOT_SENT else GarageOutcome.UNCERTAIN) }
            sending = null
        }
    }

    private fun say(name: String, outcome: GarageOutcome) {
        rider.value = rider.value.copy(feedback = GarageFeedback(name, outcome))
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
        fun isInterruption(alert: CrashAlertState, call: CallInfo?): Boolean =
            alert !is CrashAlertState.Idle || call?.status == CallStatus.RINGING || call?.status == CallStatus.ACTIVE
    }
}
