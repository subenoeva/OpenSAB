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

/**
 * Live telephony page. While the call rings BACK rejects it and SELECT is the only way to answer. Once it
 * is up BACK and MENU send it away to the root menu, where it goes on, and SELECT hangs it up.
 */
class CallPageProvider(
    private val activeCall: StateFlow<CallInfo?>,
    private val copy: ClusterTextResolver,
    private val telecomAdapter: TelecomAdapter?,
    private val volumeSource: VolumeSource?,
    /** The calls sent away. Whoever claims the screen for this page has to read the same one. */
    private val backgrounded: BackgroundedCalls = BackgroundedCalls()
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

    /** Whether the call is up and the rider has sent it away, even if they are looking at it again. */
    internal val isBackgrounded: Boolean
        get() = activeCall.value in backgrounded

    /** The call this page draws right now. */
    internal val drawnCall: CallInfo? get() = activeCall.value

    override val name: String = "CallPage"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    override fun render(requestId: Int): ProjectionFrame {
        val header = copy.resolve(ClusterToken.HEADER_PHONE)
        val call = activeCall.value ?: return LiveScreenPresets.callStandby(
            requestId = requestId,
            header = header,
            empty = copy.resolve(ClusterToken.EMPTY_CALL)
        )
        val nameOrNumber = call.callerName.ifEmpty { call.callerNumber.ifEmpty { copy.resolve(ClusterToken.CALL_UNKNOWN_NUMBER) } }
        return when (call.status) {
            CallStatus.RINGING -> LiveScreenPresets.callRinging(
                requestId = requestId,
                header = header,
                callerName = nameOrNumber,
                statusText = copy.resolve(
                    when {
                        call.endFailed -> ClusterToken.CALL_END_ON_PHONE
                        call.answerFailed -> ClusterToken.CALL_ANSWER_ON_PHONE
                        else -> ClusterToken.CALL_RINGING
                    }
                )
            )
            CallStatus.ACTIVE -> LiveScreenPresets.call(
                requestId = requestId,
                header = header,
                callerName = nameOrNumber,
                statusText = copy.resolve(if (call.endFailed) ClusterToken.CALL_END_ON_PHONE else ClusterToken.CALL_IN_CALL)
            )
            CallStatus.DISCONNECTED -> LiveScreenPresets.call(
                requestId = requestId,
                header = header,
                callerName = nameOrNumber,
                statusText = copy.resolve(ClusterToken.CALL_ENDED),
                canHangUp = false
            )
            CallStatus.IDLE -> LiveScreenPresets.call(
                requestId = requestId,
                header = header,
                callerName = nameOrNumber,
                statusText = "",
                canHangUp = false
            )
        }
    }

    /**
     * With no live call, `onInput(SELECT)` returns `None` without touching the adapter, so
     * [MirrorActionToken.ACCEPT_CALL] stays declared but disabled — it holds its slot showing that
     * right now it leads nowhere, instead of vanishing and shifting the rest under a glance.
     *
     * Rejecting and hanging up are only requested. The live notification owns withdrawal of the controls.
     * All of them name the call, the way back too: it is that one which is sent away.
     */
    override fun mirror(): MirrorPage {
        val call = activeCall.value
        val status = call?.status
        return mirrorPageOf(
            name,
            render(MIRROR_REQUEST_ID),
            actions = listOf(
                MirrorAction(
                    token = if (status == CallStatus.RINGING) MirrorActionToken.REJECT_CALL else MirrorActionToken.GO_BACK,
                    functionId = FunctionId.BACK,
                    slot = MirrorSlot.LEFT,
                    subject = call?.identity
                ),
                MirrorAction(
                    token = if (status == CallStatus.ACTIVE) MirrorActionToken.HANG_UP else MirrorActionToken.ACCEPT_CALL,
                    functionId = FunctionId.SELECT,
                    slot = MirrorSlot.PRIMARY,
                    enabled = status == CallStatus.RINGING || status == CallStatus.ACTIVE,
                    subject = call?.identity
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
                ?.let { MirrorContent.Call(it.callerName, it.callerNumber, it.status, it.answerFailed, it.endFailed) }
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
                // An order that did not get through is not another call to announce, nor is the same one told by other means.
                val ringing = call.copy(answerFailed = false, endFailed = false, isKnownById = false)
                if (ringing != announcedCall) {
                    announcedCall = ringing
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

    override fun onInput(functionId: FunctionId): NavigationAction = onInput(functionId, drawnCall)

    /** [shown] is the call the rider was looking at when they pressed, as it was then. It may be over by now. */
    internal fun onInput(functionId: FunctionId, shown: CallInfo?): NavigationAction = when (functionId) {
        FunctionId.BACK -> if (shown?.status == CallStatus.ACTIVE) {
            backgrounded.send(shown)
            NavigationAction.Reset
        } else {
            if (shown?.status == CallStatus.RINGING) telecomAdapter?.rejectCall(shown)
            if (isLive) NavigationAction.None else NavigationAction.Pop
        }

        FunctionId.MENU -> {
            if (shown?.status == CallStatus.ACTIVE) backgrounded.send(shown)
            NavigationAction.Reset
        }

        FunctionId.SELECT -> {
            when (shown?.status) {
                CallStatus.RINGING -> telecomAdapter?.acceptCall(shown)
                CallStatus.ACTIVE -> telecomAdapter?.endCall(shown)
                else -> Unit
            }
            NavigationAction.None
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
