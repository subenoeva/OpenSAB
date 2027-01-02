package com.opensab.cluster.message

import com.opensab.cluster.CuingPage
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.ResumeBehavior
import com.opensab.cluster.SpeakingPage
import com.opensab.cluster.WorkingPage
import com.opensab.cluster.cueEmitter
import com.opensab.cluster.listHelp
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.redrawOn
import com.opensab.cluster.speakFaces
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.domain.audio.Cue
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.PhoneKind
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.domain.music.VolumeSource
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.logging.Log
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.session.projection.PopUpFunction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration

/**
 * What the rider is about to send: a contact and a phrase, each by its place in its list. A place
 * means nothing without the list, so the phrases travel along as Settings had them.
 */
internal data class QuickMessageChoice(val contact: Int, val phrase: Int, val offered: List<String>) {
    override fun toString(): String = "QuickMessageChoice(contact=$contact, phrase=$phrase, offered=${offered.size})"

    /** Cut to the line that shows it: the rider confirms what they read, so nothing else is sent. */
    val text: String get() = fitLine(offered[phrase])
}

/** The faces of [QuickMessagePageProvider]. */
internal sealed interface QuickMessageState {

    data class ChoosingContact(val contact: Int) : QuickMessageState

    data class ChoosingPhrase(val choice: QuickMessageChoice) : QuickMessageState

    /** Recipient and text on screen. The only face a send can start from. */
    data class Confirming(val choice: QuickMessageChoice) : QuickMessageState

    /** Not a data class: each confirmation is its own attempt, and an attempt starts once. */
    class Sending(val choice: QuickMessageChoice) : QuickMessageState {
        private val started = AtomicBoolean()
        fun tryStart(): Boolean = started.compareAndSet(false, true)
    }

    data object Sent : QuickMessageState

    /** The phone reported a failure, so reviewing it again cannot duplicate it. */
    data class NotSent(val choice: QuickMessageChoice) : QuickMessageState

    /** It was handed to the phone and nothing confirmed it: it may have arrived. */
    data class Unconfirmed(val choice: QuickMessageChoice) : QuickMessageState
}

/**
 * A predefined message to a favorite contact, with no dictation: contact, phrase, confirmation.
 *
 * SELECT advances one step and BACK undoes one. A message leaves only from the confirmation, and an
 * attempt whose outcome is unknown offers no resend: the rider has to choose the phrase again.
 *
 * When the phrases change in Settings, the rider is asked for one again; without phrases the page leaves.
 *
 * The page is retained when a call covers it, unlike the dictation pages: there is no microphone to
 * reopen, and an interrupted send must still show how it ended.
 */
internal class QuickMessagePageProvider(
    private val contacts: List<CallTarget>,
    private val quickMessages: StateFlow<List<String>>,
    private val smsSender: SmsSender,
    private val sentLinger: StateFlow<Duration>,
    private val copy: ClusterTextResolver,
    private val volumeSource: VolumeSource?
) : SpeakingPage, WorkingPage, CuingPage {

    init {
        require(contacts.isNotEmpty()) {
            "the quick message row does not exist without a contact"
        }
    }

    /** What tells each contact apart on the cluster, on the list and on the confirmation alike. */
    private val labels: List<String> = contactLabels(contacts)

    override val name: String = "QuickMessagePage"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    override val hidesIdleStrips: Set<PopUpFunction> = setOf(PopUpFunction.MESSAGE_PREVIEW)

    private val _cues = cueEmitter()

    override val cues: Flow<Cue> = _cues.asSharedFlow()

    private val _state = MutableStateFlow<QuickMessageState>(QuickMessageState.ChoosingContact(0))

    override val invalidations: Flow<Unit> = redrawOn(_state, quickMessages)

    override val speech: Flow<List<SpeechRequest>> = _state.speakFaces { face, opened ->
        when (face) {
            is QuickMessageState.ChoosingContact -> listOfNotNull(
                SpeechRequest(
                    SpeechToken.QUICK_MESSAGE_CONTACT,
                    SpeechArg.Text(labels[face.contact])
                ),
                listHelp(contacts.size).takeIf { opened }
            )
            is QuickMessageState.ChoosingPhrase -> listOfNotNull(
                SpeechRequest(SpeechToken.QUICK_MESSAGE_PHRASE, SpeechArg.Text(face.choice.text)),
                listHelp(face.choice.offered.size).takeIf { opened }
            )
            is QuickMessageState.Confirming -> listOf(
                SpeechRequest(
                    SpeechToken.QUICK_MESSAGE_CONFIRM,
                    SpeechArg.Text(labels[face.choice.contact]),
                    SpeechArg.Text(face.choice.text)
                )
            )
            is QuickMessageState.Sending -> emptyList()
            QuickMessageState.Sent -> listOf(SpeechRequest(SpeechToken.MESSAGE_SENT))
            is QuickMessageState.NotSent -> listOf(SpeechRequest(SpeechToken.QUICK_MESSAGE_NOT_SENT))
            is QuickMessageState.Unconfirmed ->
                listOf(SpeechRequest(SpeechToken.QUICK_MESSAGE_UNCONFIRMED, help = SpeechHelp.LEAVE))
        }
    }

    /** With other phrases in Settings, SELECT on a failed message no longer leads to reviewing it. */
    override fun helpNow(request: SpeechRequest): SpeechRequest {
        val failed = _state.value as? QuickMessageState.NotSent ?: return request
        return if (failed.choice.offered == quickMessages.value) request else request.copy(help = SpeechHelp.LEAVE)
    }

    override suspend fun work(): NavigationAction = coroutineScope {
        val finished = CompletableDeferred<NavigationAction>()
        val runner = launch {
            _state.collectLatest { face ->
                when (face) {
                    is QuickMessageState.Sending ->
                        if (face.tryStart()) {
                            send(face)
                        } else {
                            // Mounted again over a send that was cut off: it may have gone out.
                            _state.value = QuickMessageState.Unconfirmed(face.choice)
                        }

                    QuickMessageState.Sent -> {
                        delay(sentLinger.value)
                        finished.complete(NavigationAction.Reset)
                    }

                    else -> Unit
                }
            }
        }
        val settings = launch {
            combine(_state, quickMessages) { face, offered -> face to offered }.collect { (face, offered) ->
                if (offered.isEmpty() && face.isChoosing) finished.complete(NavigationAction.Pop)
                else askAgainIfChanged(face, offered)
            }
        }
        finished.await().also {
            runner.cancel()
            settings.cancel()
        }
    }

    private val QuickMessageState.isChoosing: Boolean
        get() = this is QuickMessageState.ChoosingContact ||
            this is QuickMessageState.ChoosingPhrase ||
            this is QuickMessageState.Confirming

    private fun askAgainIfChanged(face: QuickMessageState, offered: List<String>) {
        val choice = when (face) {
            is QuickMessageState.ChoosingPhrase -> face.choice
            is QuickMessageState.Confirming -> face.choice
            else -> return
        }
        if (choice.offered != offered) {
            _state.compareAndSet(face, QuickMessageState.ChoosingPhrase(QuickMessageChoice(choice.contact, 0, offered)))
        }
    }

    /**
     * What a press on the confirmation would act on. Once Settings holds other phrases it equals
     * nothing, itself included, so no press can send in the moment before the page asks again.
     */
    private fun subjectOf(choice: QuickMessageChoice): Any =
        if (choice.offered == quickMessages.value) choice else Any()

    private suspend fun send(face: QuickMessageState.Sending) {
        val result = smsSender.send(
            contacts[face.choice.contact].number,
            face.choice.text,
            tryCommit = { true },
            onDispatchRejected = {}
        )
        Log.d("Quick message finished: %s", result)
        _cues.tryEmit(if (result == SmsSendResult.SENT) Cue.SUCCESS else Cue.FAILURE)
        _state.value = when (result) {
            SmsSendResult.SENT -> QuickMessageState.Sent
            SmsSendResult.UNCERTAIN -> QuickMessageState.Unconfirmed(face.choice)
            SmsSendResult.FAILED -> QuickMessageState.NotSent(face.choice)
        }
    }

    override fun render(requestId: Int): ProjectionFrame = when (val face = _state.value) {
        is QuickMessageState.ChoosingContact -> {
            val contact = contacts[face.contact]
            listFrame(
                requestId = requestId,
                index = face.contact,
                lastIndex = contacts.lastIndex,
                line1 = labels[face.contact],
                line2 = copy.resolve(labelFor(contact.kind))
            )
        }

        is QuickMessageState.ChoosingPhrase -> listFrame(
            requestId = requestId,
            index = face.choice.phrase,
            lastIndex = face.choice.offered.lastIndex,
            line1 = face.choice.text
        )

        is QuickMessageState.Confirming -> liveFrame(
            requestId = requestId,
            line = labels[face.choice.contact],
            line2 = face.choice.text,
            contentIconId = IconId.REVIEW,
            leftActionIcon = IconId.LIVE_CANCEL_ONE_BUTTON,
            rightActionIcon = IconId.LIVE_SEND,
            rightActionBgColorId = ColorId.POSITIVE
        )

        is QuickMessageState.Sending ->
            liveFrame(requestId, copy.resolve(ClusterToken.REPLY_SENDING), contentIconId = IconId.LOADING)

        QuickMessageState.Sent ->
            liveFrame(requestId, copy.resolve(ClusterToken.REPLY_SENT), contentIconId = IconId.SEND)

        is QuickMessageState.NotSent -> liveFrame(
            requestId = requestId,
            line = copy.resolve(ClusterToken.REPLY_NOT_SENT),
            contentIconId = IconId.DFU_WARNING,
            leftActionIcon = IconId.LIVE_CANCEL_ONE_BUTTON,
            rightActionIcon = IconId.LIVE_RETRY
        )

        is QuickMessageState.Unconfirmed -> liveFrame(
            requestId = requestId,
            line = copy.resolve(ClusterToken.QUICK_MESSAGE_UNCONFIRMED),
            contentIconId = IconId.DFU_WARNING,
            leftActionIcon = IconId.LIVE_CANCEL_ONE_BUTTON
        )
    }

    private fun liveFrame(
        requestId: Int,
        line: String,
        line2: String = "",
        contentIconId: IconId,
        leftActionIcon: IconId? = null,
        rightActionIcon: IconId? = null,
        rightActionBgColorId: ColorId = ColorId.BLUE_LIGHT
    ): ProjectionFrame = LiveScreenPresets.messageReply(
        requestId = requestId,
        header = copy.resolve(ClusterToken.HEADER_MESSAGES),
        line = line,
        line2 = line2,
        contentIconId = contentIconId,
        leftActionIcon = leftActionIcon,
        rightActionIcon = rightActionIcon,
        rightActionBgColorId = rightActionBgColorId
    )

    /** No icon on either list: the cluster rejects one next to a second line. */
    private fun listFrame(
        requestId: Int,
        index: Int,
        lastIndex: Int,
        line1: String,
        line2: String = ""
    ): ProjectionFrame {
        val upIcon = if (index > 0) IconId.MENU_ARROW_UP else IconId.IC_NONE
        val downIcon = if (index < lastIndex) IconId.MENU_ARROW_DOWN else IconId.IC_NONE
        return ProjectionFrame.MenuScreen(
            requestId = requestId,
            headerBgColorId = ColorId.BLUE,
            headerText = copy.resolve(ClusterToken.HEADER_MESSAGES),
            headerTextColorId = ColorId.PURE_WHITE,
            bodyBgColorId = ColorId.BLUE_LIGHT,
            upActionIconId = upIcon,
            upActionIconTintColorId = ARROW_TINT.takeIf { upIcon != IconId.IC_NONE },
            downActionIconId = downIcon,
            downActionIconTintColorId = ARROW_TINT.takeIf { downIcon != IconId.IC_NONE },
            leftActionIconId = IconId.MENU_ARROW_LEFT,
            leftActionIconTintColorId = ARROW_TINT,
            rightActionIconId = IconId.MENU_ARROW_RIGHT,
            rightActionIconTintColorId = ARROW_TINT,
            contentIconId = IconId.IC_NONE,
            contentIconTintColorId = null,
            contentTextLine1 = line1,
            contentTextColorIdLine1 = ColorId.PURE_WHITE.takeIf { line1.isNotEmpty() },
            contentTextLine2 = line2,
            contentTextColorIdLine2 = ColorId.PURE_WHITE.takeIf { line2.isNotEmpty() }
        )
    }

    private fun labelFor(kind: PhoneKind): ClusterToken = when (kind) {
        PhoneKind.MOBILE -> ClusterToken.PHONE_KIND_MOBILE
        PhoneKind.HOME -> ClusterToken.PHONE_KIND_HOME
        PhoneKind.WORK -> ClusterToken.PHONE_KIND_WORK
        PhoneKind.MAIN -> ClusterToken.PHONE_KIND_MAIN
        PhoneKind.OTHER -> ClusterToken.PHONE_KIND_OTHER
    }

    override fun mirror(): MirrorPage = mirrorPageOf(
        name,
        render(MIRROR_REQUEST_ID),
        actions = stepActions() + verticalActions() + listOf(
            MirrorAction(MirrorActionToken.VOLUME_MUTE, FunctionId.VOLUME_MUTE, MirrorSlot.RIGHT),
            MirrorAction(MirrorActionToken.OPEN_ROOT_MENU, FunctionId.MENU, MirrorSlot.HEADER)
        )
    )

    private fun stepActions(): List<MirrorAction> {
        val back = MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT, subject = step)
        val open = MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY)
        return when (val face = _state.value) {
            is QuickMessageState.ChoosingContact -> listOf(back, open.copy(subject = contacts[face.contact]))
            is QuickMessageState.ChoosingPhrase -> listOf(back, open.copy(subject = face.choice))
            is QuickMessageState.NotSent -> listOf(back, open.copy(subject = face.choice))
            is QuickMessageState.Confirming ->
                listOf(back, open.copy(token = MirrorActionToken.SEND_MESSAGE, subject = subjectOf(face.choice)))
            is QuickMessageState.Unconfirmed -> listOf(back)
            is QuickMessageState.Sending, QuickMessageState.Sent -> emptyList()
        }
    }

    /** For the keys that mean something else on each step under the same name. */
    private val step: Any get() = _state.value::class

    private fun verticalActions(): List<MirrorAction> {
        val inList = _state.value.let {
            it is QuickMessageState.ChoosingContact || it is QuickMessageState.ChoosingPhrase
        }
        return listOf(
            MirrorAction(
                token = if (inList) MirrorActionToken.CAROUSEL_PREVIOUS else MirrorActionToken.VOLUME_UP,
                functionId = FunctionId.PREVIOUS,
                slot = MirrorSlot.UP,
                aliases = setOf(FunctionId.VOLUME_UP),
                subject = step.takeIf { inList }
            ),
            MirrorAction(
                token = if (inList) MirrorActionToken.CAROUSEL_NEXT else MirrorActionToken.VOLUME_DOWN,
                functionId = FunctionId.NEXT,
                slot = MirrorSlot.DOWN,
                aliases = setOf(FunctionId.VOLUME_DOWN),
                subject = step.takeIf { inList }
            )
        )
    }

    override fun onInput(functionId: FunctionId): NavigationAction {
        when (functionId) {
            FunctionId.BACK -> return onBack()
            FunctionId.MENU -> return NavigationAction.Reset
            FunctionId.SELECT -> onSelect()
            FunctionId.PREVIOUS, FunctionId.VOLUME_UP -> moveOrRaise(-1)
            FunctionId.NEXT, FunctionId.VOLUME_DOWN -> moveOrRaise(+1)
            FunctionId.VOLUME_MUTE -> volumeSource?.toggleMute()
            else -> Unit
        }
        return NavigationAction.None
    }

    private fun onSelect() {
        _state.value = when (val face = _state.value) {
            is QuickMessageState.ChoosingContact -> {
                val offered = quickMessages.value.ifEmpty { return }
                QuickMessageState.ChoosingPhrase(QuickMessageChoice(face.contact, 0, offered))
            }
            is QuickMessageState.ChoosingPhrase -> QuickMessageState.Confirming(face.choice)
            is QuickMessageState.Confirming -> QuickMessageState.Sending(face.choice)
            is QuickMessageState.NotSent -> QuickMessageState.Confirming(face.choice)
            is QuickMessageState.Sending,
            QuickMessageState.Sent,
            is QuickMessageState.Unconfirmed -> return
        }
    }

    private fun onBack(): NavigationAction {
        _state.value = when (val face = _state.value) {
            is QuickMessageState.ChoosingContact -> return NavigationAction.Pop
            is QuickMessageState.ChoosingPhrase -> QuickMessageState.ChoosingContact(face.choice.contact)
            is QuickMessageState.Confirming -> QuickMessageState.ChoosingPhrase(face.choice)
            is QuickMessageState.NotSent -> QuickMessageState.ChoosingPhrase(face.choice)
            is QuickMessageState.Unconfirmed -> QuickMessageState.ChoosingPhrase(face.choice)
            is QuickMessageState.Sending, QuickMessageState.Sent -> return NavigationAction.None
        }
        return NavigationAction.None
    }

    private fun moveOrRaise(step: Int) {
        when (val face = _state.value) {
            is QuickMessageState.ChoosingContact ->
                _state.value = face.copy(contact = moved(face.contact, step, contacts.lastIndex))

            is QuickMessageState.ChoosingPhrase -> {
                val phrase = moved(face.choice.phrase, step, face.choice.offered.lastIndex)
                _state.value = face.copy(choice = face.choice.copy(phrase = phrase))
            }

            else -> if (step < 0) volumeSource?.raise() else volumeSource?.lower()
        }
    }

    private fun moved(index: Int, step: Int, lastIndex: Int): Int {
        val target = (index + step).coerceIn(0, lastIndex)
        _cues.tryEmit(if (target == index) Cue.EDGE else Cue.MOVE)
        return target
    }

    private companion object {
        val ARROW_TINT = ColorId.PURE_BLACK
    }
}
