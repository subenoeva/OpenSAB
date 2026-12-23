package com.opensab.cluster.garage

import com.opensab.domain.garage.GarageAction
import com.opensab.logging.Log
import kotlinx.coroutines.flow.StateFlow

/**
 * The proximity prompt: at most one at a time, for [promptLifetimeMillis] if nobody answers it.
 *
 * [GarageGeofenceParticipant] presents and withdraws it and [GaragePromptPageProvider] confirms it.
 * What is shown and what gets sent is the business of the [gate].
 */
class GaragePromptController(
    private val gate: GarageExecutionGate,
    private val promptLifetimeMillis: Long = DEFAULT_PROMPT_LIFETIME_MILLIS,
) {
    val activePrompt: StateFlow<GaragePresentation?> = gate.shownOn(GarageRoute.PROMPT)

    /** Does nothing while another prompt is up: the rider may be about to answer it. */
    fun present(action: GarageAction) {
        if (activePrompt.value != null) return
        gate.present(GarageRoute.PROMPT, action, promptLifetimeMillis) ?: return
        Log.i("Presenting garage prompt for action=%s", action.id)
    }

    /** Removes the unanswered prompt for [action]. A request the rider already confirmed goes on. */
    fun withdraw(action: GarageAction) {
        val prompt = activePrompt.value?.takeIf { it.action == action } ?: return
        if (gate.withdraw(prompt.reference)) Log.i("Garage prompt for action=%s withdrawn: rider left the zone", action.id)
    }

    fun confirm() {
        activePrompt.value?.let { gate.submit(it.reference) }
    }

    fun dismiss() = gate.dismiss(GarageRoute.PROMPT)

    companion object {
        const val DEFAULT_PROMPT_LIFETIME_MILLIS = 90_000L
    }
}
