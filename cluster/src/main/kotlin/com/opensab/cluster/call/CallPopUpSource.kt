package com.opensab.cluster.call

import com.opensab.cluster.ClusterHandoverCoordinator
import com.opensab.cluster.KeyClaim
import com.opensab.cluster.PopUpBand
import com.opensab.cluster.PopUpPress
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.TelecomAdapter
import com.opensab.domain.settings.InboundCallMode
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.input.HandlebarEvent
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.withoutBidiControls
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.input.ScreenHold
import com.opensab.sab.session.projection.PopUpButton
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
import com.opensab.sab.session.vehicle.VehicleCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.launch

/**
 * An incoming call where the call page cannot be seen: over the native screen, and at any time on a cluster
 * that takes popups and no pages. SELECT answers and BACK turns it down, as on the page. A cluster without
 * popups is asked for its screen instead, once per call.
 *
 * It is the only one that shows and withdraws [PopUpFunction.CALL].
 *
 * @param opening true while the session is still asking for the screen. The page is what a call gets then,
 *   if the cluster grants it.
 */
class CallPopUpSource(
    private val activeCall: StateFlow<CallInfo?>,
    private val mode: Flow<InboundCallMode>,
    private val screenHold: StateFlow<ScreenHold>,
    private val opening: Flow<Boolean>,
    private val capabilities: StateFlow<VehicleCapabilities>,
    private val band: PopUpBand,
    private val telecom: TelecomAdapter,
    private val handover: ClusterHandoverCoordinator,
    private val copy: ClusterTextResolver
) {

    private sealed interface Wanted {
        data object Nothing : Wanted
        data class Screen(val callId: Long) : Wanted
        data class PopUp(val content: PopUpContent, val onPress: PopUpPress) : Wanted
    }

    private class Setting(val alerts: Boolean, val opening: Boolean, val capabilities: VehicleCapabilities)

    /**
     * The last calls the rider answered or turned down here. They outlive the session: a recovered one finds
     * the same call still ringing and must not offer it again.
     */
    private val handled = MutableStateFlow(emptyList<Long>())

    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        stop()
        val answering = Answering(scope)
        job = scope.launch {
            launch { claimKeys() }
            val setting = combine(mode, opening, capabilities) { mode, opening, capabilities ->
                Setting(mode == InboundCallMode.ALERT, opening, capabilities)
            }
            combine(setting, activeCall, screenHold, handled) { now, call, hold, handled ->
                wanted(now, call?.takeIf { it.isRinging && it.id !in handled }, hold.grant, answering)
            }.distinctUntilChanged().collect { wanted ->
                when (wanted) {
                    is Wanted.PopUp -> band.show(PopUpFunction.CALL, wanted.content, wanted.onPress)
                    is Wanted.Screen -> {
                        band.withdraw(PopUpFunction.CALL)
                        // Not here: it waits for the cluster, and the next call must not wait for it.
                        scope.launch { handover.requestForCall(wanted.callId) }
                    }
                    Wanted.Nothing -> band.withdraw(PopUpFunction.CALL)
                }
            }
        }
    }

    fun stop() {
        val running = job ?: return
        running.cancel()
        job = null
        band.claimKeys(PopUpFunction.CALL, null)
        band.withdraw(PopUpFunction.CALL)
    }

    /**
     * On a cluster with no pages the call page is up and nobody sees it, so what it would do with SELECT and
     * BACK is the popup's to do, or nobody's. It holds from one call to the next, with no gap in between.
     */
    private suspend fun claimKeys() =
        combine(mode, capabilities) { mode, capabilities ->
            mode == InboundCallMode.ALERT && capabilities.supportsModals && !capabilities.supportsPages
        }.distinctUntilChanged().collect { hidesPage ->
            val claim = KeyClaim(ANSWERING_KEYS) { activeCall.value?.isRinging == true }.takeIf { hidesPage }
            band.claimKeys(PopUpFunction.CALL, claim)
        }

    private fun wanted(now: Setting, call: CallInfo?, grant: ScreenGrant, answering: Answering): Wanted = when {
        call == null || !now.alerts || now.opening -> Wanted.Nothing
        grant != ScreenGrant.NONE && (now.capabilities.supportsPages || !now.capabilities.supportsModals) -> Wanted.Nothing
        now.capabilities.supportsModals -> Wanted.PopUp(call.toContent(), answering.of(call))
        else -> Wanted.Screen(call.id)
    }

    private fun CallInfo.toContent() = PopUpContent(
        text = listOf(callerName, callerNumber)
            .map { it.withoutBidiControls().trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: copy.resolve(ClusterToken.CALL_INCOMING),
        background = ColorId.GREY_LIGHT,
        left = PopUpButton(IconId.POPUP_HANGUP, ColorId.NEGATIVE),
        right = PopUpButton(IconId.POPUP_CALL, ColorId.POSITIVE)
    )

    /** One [PopUpPress] per call and session, because it is part of which popup this is. */
    private inner class Answering(private val scope: CoroutineScope) {
        private var last: CallPress? = null

        fun of(call: CallInfo): PopUpPress =
            last?.takeIf { it.call.isSameCallAs(call) } ?: CallPress(call, scope).also { last = it }
    }

    private inner class CallPress(val call: CallInfo, private val scope: CoroutineScope) : PopUpPress {
        override fun take(press: HandlebarEvent.ButtonPressed): Boolean {
            val now = activeCall.value
            if (press.functionId !in ANSWERING_KEYS || now == null || !now.isRinging || !now.isSameCallAs(call)) return false
            if (!markHandled(now.id)) return true
            scope.launch {
                if (press.functionId == FunctionId.SELECT) {
                    telecom.acceptCall(now)
                    handover.requestForCall(now.id)
                } else {
                    telecom.rejectCall(now)
                }
            }
            return true
        }
    }

    /** Whether nobody had. */
    private fun markHandled(callId: Long): Boolean =
        callId !in handled.getAndUpdate { if (callId in it) it else (it + callId).takeLast(REMEMBERED_CALLS) }

    private companion object {
        const val REMEMBERED_CALLS = 16
        val ANSWERING_KEYS = setOf(FunctionId.SELECT, FunctionId.BACK)
        val CallInfo.isRinging: Boolean get() = status == CallStatus.RINGING
    }
}
