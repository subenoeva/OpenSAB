package com.opensab.cluster.call

import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The calls that are up and the rider has sent away, by [CallInfo.id]. It outlives the session: a
 * recovered one finds the same call still on and must not bring it back to the screen.
 */
class BackgroundedCalls {

    private val _ids = MutableStateFlow(emptyList<Long>())
    val ids: StateFlow<List<Long>> = _ids.asStateFlow()

    fun send(call: CallInfo) = _ids.update { if (call.id in it) it else (it + call.id).takeLast(REMEMBERED_CALLS) }

    /** A call that rings is never one of them: it has to be answered. */
    operator fun contains(call: CallInfo?): Boolean =
        call?.status == CallStatus.ACTIVE && call.id in _ids.value

    private companion object {
        const val REMEMBERED_CALLS = 16
    }
}
