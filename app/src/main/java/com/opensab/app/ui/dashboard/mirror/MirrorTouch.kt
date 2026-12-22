package com.opensab.app.ui.dashboard.mirror

import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorPurpose
import com.opensab.cluster.mirror.MirrorState
import com.opensab.sab.protocol.assignment.FunctionId

/**
 * The action a touch on [functionId] reaches, or null when there is none to reach. A notice hides
 * the page under it, so while one is up only its own actions count.
 */
internal fun MirrorState.Projecting.actionOn(functionId: FunctionId): MirrorAction? =
    (popUp?.actions ?: page.actions).firstOrNull { it.enabled && it.functionId == functionId }

/**
 * What a button is for, to be its `key` in the composition. Drawn for something else it is another
 * button, so a finger that went down on the first lifts on nothing. The page it is on is told apart by
 * [MirrorState.Projecting.mount], which goes around all of them.
 */
internal val MirrorAction.target: Any get() = listOf(token, functionId, subject)

/** Whether a zone can be touched at all: a door waits for the handlebar. */
internal val MirrorAction.isTouchable: Boolean
    get() = enabled && purpose !is MirrorPurpose.TriggerGarage
