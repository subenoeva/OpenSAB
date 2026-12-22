package com.opensab.cluster.call

import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.ResumeBehavior
import com.opensab.cluster.SpeakingPage
import com.opensab.cluster.WorkingPage
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.domain.call.CallInfo
import com.opensab.domain.call.CallStatus
import com.opensab.domain.call.TelecomAdapter
import com.opensab.domain.music.VolumeSource
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transform

/** Live telephony page: BACK hangs up or rejects, SELECT is the only way to answer. */
class CallPageProvider(
    private val activeCall: StateFlow<CallInfo?>,
    private val copy: ClusterTextResolver,
    private val telecomAdapter: TelecomAdapter?,
    private val volumeSource: VolumeSource?
) : SpeakingPage, WorkingPage {

    private var seenLive: Boolean = isLive

    internal val isLive: Boolean
        get() = when (activeCall.value?.status) {
            CallStatus.ACTIVE, CallStatus.RINGING -> true
            else -> false
        }

    /** True once a live call this page was mounted for has ended and no live call remains. */
    internal val shouldPopWhenStale: Boolean
        get() = seenLive && !isLive

    override val name: String = "CallPage"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    private class Painted(val call: CallInfo?)

    /** What the last frame for the cluster showed. Null until there has been one. */
    private var painted: Painted? = null

    /**
     * Whether a press is about the call the rider was looking at. A call answered elsewhere, or
     * replaced by another, turns the same button into something nobody asked for.
     */
    private fun isAsPainted(call: CallInfo): Boolean {
        val shown = (painted ?: return true).call ?: return false
        if (shown.status != call.status || shown.callerNumber != call.callerNumber) return false
        return call.callerNumber.isNotEmpty() || shown.callerName == call.callerName
    }

    override fun render(requestId: Int): ProjectionFrame {
        val current = activeCall.value
        if (requestId != MIRROR_REQUEST_ID) painted = Painted(current)
        val header = copy.resolve(ClusterToken.HEADER_PHONE)
        val call = current ?: return LiveScreenPresets.callStandby(
            requestId = requestId,
            header = header,
            empty = copy.resolve(ClusterToken.EMPTY_CALL)
        )
        val nameOrNumber = call.callerName.ifEmpty { call.callerNumber.ifEmpty { header } }
        return when (call.status) {
            CallStatus.RINGING -> LiveScreenPresets.callRinging(
                requestId = requestId,
                header = header,
                callerName = nameOrNumber,
                statusText = copy.resolve(ClusterToken.CALL_RINGING)
            )
            CallStatus.ACTIVE -> LiveScreenPresets.call(
                requestId = requestId,
                header = header,
                callerName = nameOrNumber,
                statusText = copy.resolve(ClusterToken.CALL_IN_CALL)
            )
            CallStatus.DISCONNECTED -> LiveScreenPresets.call(
                requestId = requestId,
                header = header,
                callerName = nameOrNumber,
                statusText = copy.resolve(ClusterToken.CALL_ENDED)
            )
            CallStatus.IDLE -> LiveScreenPresets.call(
                requestId = requestId,
                header = header,
                callerName = nameOrNumber,
                statusText = ""
            )
        }
    }

    /**
     * Outside `RINGING`, `onInput(SELECT)` returns `None` without touching the adapter, so
     * [MirrorActionToken.ACCEPT_CALL] stays declared but disabled — it holds its slot showing that
     * right now it leads nowhere, instead of vanishing and shifting the rest under a glance.
     *
     * BACK requests rejection or hangup. The live notification owns withdrawal of the controls.
     */
    override fun mirror(): MirrorPage {
        val status = activeCall.value?.status
        val backToken = if (status == CallStatus.RINGING) {
            MirrorActionToken.REJECT_CALL
        } else {
            MirrorActionToken.HANG_UP
        }
        return mirrorPageOf(
            name,
            render(MIRROR_REQUEST_ID),
            actions = listOf(
                MirrorAction(
                    token = backToken,
                    functionId = FunctionId.BACK,
                    slot = MirrorSlot.LEFT
                ),
                MirrorAction(
                    token = MirrorActionToken.ACCEPT_CALL,
                    functionId = FunctionId.SELECT,
                    slot = MirrorSlot.PRIMARY,
                    enabled = status == CallStatus.RINGING
                ),
                MirrorAction(
                    token = MirrorActionToken.VOLUME_UP,
                    functionId = FunctionId.PREVIOUS,
                    slot = MirrorSlot.UP,
                    aliases = setOf(FunctionId.VOLUME_UP)
                ),
                MirrorAction(
                    token = MirrorActionToken.VOLUME_DOWN,
                    functionId = FunctionId.NEXT,
                    slot = MirrorSlot.DOWN,
                    aliases = setOf(FunctionId.VOLUME_DOWN)
                ),
                MirrorAction(
                    token = MirrorActionToken.VOLUME_MUTE,
                    functionId = FunctionId.VOLUME_MUTE,
                    slot = MirrorSlot.RIGHT
                ),
                MirrorAction(
                    token = MirrorActionToken.OPEN_ROOT_MENU,
                    functionId = FunctionId.MENU,
                    slot = MirrorSlot.HEADER
                )
            ),
            content = activeCall.value
                ?.let { MirrorContent.Call(it.callerName, it.callerNumber, it.status) }
                ?: MirrorContent.Lines
        )
    }

    private var announcedCall: CallInfo? = null

    /**
     * Announces an incoming call when it starts ringing, deduplicating repetitions while it rings
     * and resetting when the ringing stops.
     */
    override val speech: Flow<List<SpeechRequest>> = activeCall
        .transform { call ->
            if (call?.status == CallStatus.RINGING) {
                if (call != announcedCall) {
                    announcedCall = call
                    val callerName = call.callerName.trim()
                    val callerNumber = call.callerNumber.trim()
                    val digitsOnly = callerNumber.filter { it.isDigit() }
                    val request = when {
                        callerName.isNotEmpty() -> SpeechRequest(SpeechToken.CALL_RINGING, SpeechArg.Text(callerName))
                        digitsOnly.isNotEmpty() -> SpeechRequest(SpeechToken.CALL_RINGING, SpeechArg.Digits(callerNumber))
                        else -> SpeechRequest(SpeechToken.CALL_RINGING_UNKNOWN)
                    }
                    emit(listOf(request))
                }
            } else {
                if (announcedCall != null) emit(emptyList())
                announcedCall = null
            }
        }

    override val invalidations: Flow<Unit> = activeCall
        .drop(1)
        .filter { call ->
            call != null && (call.status == CallStatus.RINGING || call.status == CallStatus.ACTIVE)
        }
        .map {}

    /**
     * When mounted for a live call (including from the carousel in IGNORE mode), pops itself once
     * no live call remains so the rider is never stranded on an empty standby screen.
     */
    override suspend fun work(): NavigationAction {
        if (isLive) seenLive = true
        if (!isLive) return if (seenLive) NavigationAction.Pop else NavigationAction.None
        activeCall.first { call ->
            call == null || (call.status != CallStatus.RINGING && call.status != CallStatus.ACTIVE)
        }
        return NavigationAction.Pop
    }

    override fun onInput(functionId: FunctionId): NavigationAction = when (functionId) {
        FunctionId.BACK -> {
            val call = activeCall.value
            val live = call != null && (call.status == CallStatus.ACTIVE || call.status == CallStatus.RINGING)
            if (live && !isAsPainted(call)) {
                NavigationAction.Invalidate
            } else {
                if (call != null && call.status == CallStatus.ACTIVE) {
                    telecomAdapter?.endCall()
                } else if (call != null && call.status == CallStatus.RINGING) {
                    telecomAdapter?.rejectCall()
                }
                if (isLive) NavigationAction.None else NavigationAction.Pop
            }
        }

        FunctionId.MENU -> NavigationAction.Reset

        FunctionId.SELECT -> {
            val call = activeCall.value
            when {
                call == null || call.status != CallStatus.RINGING -> NavigationAction.None
                !isAsPainted(call) -> NavigationAction.Invalidate
                else -> {
                    telecomAdapter?.acceptCall()
                    NavigationAction.None
                }
            }
        }

        FunctionId.PREVIOUS, FunctionId.VOLUME_UP -> {
            volumeSource?.raise()
            NavigationAction.None
        }

        FunctionId.NEXT, FunctionId.VOLUME_DOWN -> {
            volumeSource?.lower()
            NavigationAction.None
        }

        FunctionId.VOLUME_MUTE -> {
            volumeSource?.toggleMute()
            NavigationAction.None
        }

        else -> NavigationAction.None
    }
}
