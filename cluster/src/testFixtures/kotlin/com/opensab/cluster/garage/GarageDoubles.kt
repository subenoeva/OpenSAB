package com.opensab.cluster.garage

import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.garage.GarageTriggerResult
import com.opensab.domain.garage.InMemoryGarageSecretStore

/** For graphs that need a runner to be wired but never fire anything. */
fun inertGarageRunner(): GarageActionRunner = GarageActionRunner(
    webhookClient = { _, _ -> GarageTriggerResult.Success(200) },
    secretStore = InMemoryGarageSecretStore(),
    cuePlayer = NoCuePlayer,
    isActionStillValid = { true }
)
