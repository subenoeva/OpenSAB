package com.opensab.app.ui.garage

import com.opensab.cluster.garage.GarageExecutionGate
import com.opensab.cluster.garage.garageGate
import com.opensab.cluster.safety.CrashAlertState
import com.opensab.domain.call.CallInfo
import com.opensab.domain.garage.GarageAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** With nothing set up and nothing in the way, unless the test says so. */
internal fun garageTouch(
    gate: GarageExecutionGate = garageGate(),
    actions: StateFlow<List<GarageAction>> = MutableStateFlow(emptyList()),
    alert: StateFlow<CrashAlertState> = MutableStateFlow(CrashAlertState.Idle),
    call: StateFlow<CallInfo?> = MutableStateFlow(null),
) = GarageTouch(gate, actions, alert, call)
