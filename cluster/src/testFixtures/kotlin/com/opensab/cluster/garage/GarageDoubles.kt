package com.opensab.cluster.garage

import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.domain.audio.CuePlayer
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.garage.GarageAction
import com.opensab.domain.garage.GarageSecretStore
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.GarageWebhookClient
import com.opensab.domain.garage.InMemoryGarageSecretStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** A gate where everything shown stays valid. Open for [scope], or closed until the test opens it. */
fun garageGate(
    webhookClient: GarageWebhookClient = GarageWebhookClient { _, _ -> GarageTriggerResult.Success(200) },
    secretStore: GarageSecretStore = InMemoryGarageSecretStore(),
    cuePlayer: CuePlayer = NoCuePlayer,
    scope: CoroutineScope? = null,
    resultDisplayMillis: Long = GarageExecutionGate.DEFAULT_RESULT_DISPLAY_MILLIS,
    clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    isActionStillValid: suspend (GarageAction) -> Boolean = { true },
): GarageExecutionGate = GarageExecutionGate(
    webhookClient = webhookClient,
    secretStore = secretStore,
    cuePlayer = cuePlayer,
    isStillValid = { _, action -> isActionStillValid(action) },
    resultDisplayMillis = resultDisplayMillis,
    clockMillis = clockMillis,
).also { gate -> scope?.let(gate::open) }

/** The menu's side of a gate that sends nothing and writes down what it was asked to send. */
class RecordingGarageMenu {
    val shown = MutableStateFlow<GaragePresentation?>(null)
    val fired = mutableListOf<GarageAction>()

    fun put(action: GarageAction, status: GarageStatus = GarageStatus.READY) {
        shown.value = GaragePresentation(GarageReference(), action, status)
    }

    fun withdraw(reference: GarageReference) {
        if (shown.value?.reference === reference) shown.value = null
    }

    fun submit(reference: GarageReference) {
        val offered = shown.value?.takeIf { it.reference === reference } ?: return
        shown.value = null
        fired += offered.action
    }

    fun page(actions: StateFlow<List<GarageAction>>, copy: ClusterTextResolver): GarageMenuPageProvider =
        GarageMenuPageProvider(actions, shown, present = { put(it) }, withdraw = ::withdraw, submit = ::submit, copy = copy)
}
