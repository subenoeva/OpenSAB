package com.opensab.app.ui.dashboard.mirror

import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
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
 *
 * What answers a call stays under the finger when another one comes in, or when it is answered: the
 * touch is still for the call it was made on. See [drawingFor].
 */
internal val MirrorAction.target: Any get() = if (answersCall) functionId else listOf(token, functionId, subject)

internal val MirrorAction.answersCall: Boolean
    get() = token == MirrorActionToken.ACCEPT_CALL || token == MirrorActionToken.REJECT_CALL ||
        token == MirrorActionToken.HANG_UP

/**
 * The drawing a touch on this button names: [touched], the one the finger went down on, if it answers a
 * call, because the button may have been drawn for another one since. Any other button is given up when
 * that happens, so [latest] says the same, and is not forgotten however long the finger stays.
 */
internal fun MirrorAction.drawingFor(touched: Long, latest: Long): Long = if (answersCall) touched else latest

/** Whether a zone can be touched at all: a door waits for the handlebar. */
internal val MirrorAction.isTouchable: Boolean
    get() = enabled && purpose !is MirrorPurpose.TriggerGarage
