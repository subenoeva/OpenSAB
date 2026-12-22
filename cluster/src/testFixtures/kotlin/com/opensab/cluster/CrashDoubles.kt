package com.opensab.cluster

import com.opensab.cluster.safety.CrashAlertController

/** A rider who cancels the alert there is right now, whichever it is. Production has no such way in. */
fun CrashAlertController.cancelShown(simulationOnly: Boolean = false): Boolean =
    alert.value.runId?.let { cancelIfCurrent(it, simulationOnly) } ?: false
