package com.opensab.cluster.message

import com.opensab.cluster.CuingPage
import com.opensab.cluster.LiveScreenPresets
import com.opensab.cluster.NavigationAction
import com.opensab.cluster.ResumeBehavior
import com.opensab.cluster.SpeakingPage
import com.opensab.cluster.WorkingPage
import com.opensab.cluster.cueEmitter
import com.opensab.cluster.mirror.MIRROR_REQUEST_ID
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.mirrorPageOf
import com.opensab.cluster.redrawOn
import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.TextBudget
import com.opensab.domain.audio.Cue
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.PhoneKind
import com.opensab.domain.message.SmsSendResult
import com.opensab.domain.message.SmsSender
import com.opensab.domain.music.VolumeSource
import com.opensab.domain.speech.SpeechArg
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechToken
import com.opensab.logging.Log
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.protocol.projection.IconId
import com.opensab.sab.protocol.projection.ProjectionBuffer
import com.opensab.sab.protocol.projection.ProjectionFrame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration

/** The faces of [QuickMessagePageProvider]. The contact and phrase are indexes into its lists. */
internal sealed interface QuickMessageState {

    data class ChoosingContact(val contact: Int) : QuickMessageState

    data class ChoosingPhrase(val contact: Int, val phrase: Int) : QuickMessageState

    /** Recipient and text on screen. The only face a send can start from. */
    data class Confirming(val contact: Int, val phrase: Int) : QuickMessageState

    /** Not a data class: each confirmation is its own attempt, and an attempt starts once. */
    class Sending(val contact: Int, val phrase: Int) : QuickMessageState {
        private val started = AtomicBoolean()
        fun tryStart(): Boolean = started.compareAndSet(false, true)
    }

    data object Sent : QuickMessageState

    /** The phone reported a failure, so reviewing it again cannot duplicate it. */
    data class NotSent(val contact: Int, val phrase: Int) : QuickMessageState

    /** It was handed to the phone and nothing confirmed it: it may have arrived. */
    data class Unconfirmed(val contact: Int, val phrase: Int) : QuickMessageState
}

/**
 * A predefined message to a favorite contact, with no dictation: contact, phrase, confirmation.
 *
 * SELECT advances one step and BACK undoes one. A message leaves only from the confirmation, and an
 * attempt whose outcome is unknown offers no resend: the rider has to choose the phrase again.
 *
 * The page is retained when a call covers it, unlike the dictation pages: there is no microphone to
 * reopen, and an interrupted send must still show how it ended.
 */
internal class QuickMessagePageProvider(
    private val contacts: List<CallTarget>,
    phrases: List<String>,
    private val quickMessages: StateFlow<List<String>>,
    private val smsSender: SmsSender,
    private val sentLinger: StateFlow<Duration>,
    private val copy: ClusterTextResolver,
    private val volumeSource: VolumeSource?
) : SpeakingPage, WorkingPage, CuingPage {

    init {
        require(contacts.isNotEmpty() && phrases.isNotEmpty()) {
            "the quick message row does not exist without a contact and a phrase"
        }
    }

    /** The settings the phrases on screen come from. A confirmation is only good while they stand. */
    @Volatile
    private var offered: List<String> = phrases

    /** Cut to the line that shows them: the rider confirms what they read, so nothing else is sent. */
    @Volatile
    private var phrases: List<String> = phrases.map { fitLine(it) }

    /** What tells each contact apart on the cluster, on the list and on the confirmation alike. */
    private val labels: List<String> = uniqueLabels()

    override val name: String = "QuickMessagePage"

    override val onResumeBehavior: ResumeBehavior = ResumeBehavior.RETAIN

    private val _cues = cueEmitter()

    override val cues: Flow<Cue> = _cues.asSharedFlow()

    private val _state = MutableStateFlow<QuickMessageState>(QuickMessageState.ChoosingContact(0))

    override val invalidations: Flow<Unit> = redrawOn(_state)

    override val speech: Flow<List<SpeechRequest>> = _state.map { face ->
        when (face) {
            is QuickMessageState.ChoosingContact -> listOf(
                SpeechRequest(
                    SpeechToken.QUICK_MESSAGE_CONTACT,
                    SpeechArg.Text(labels[face.contact])
                )
            )
            is QuickMessageState.ChoosingPhrase -> listOf(
                SpeechRequest(SpeechToken.QUICK_MESSAGE_PHRASE, SpeechArg.Text(phrases[face.phrase]))
            )
            is QuickMessageState.Confirming -> listOf(
                SpeechRequest(
                    SpeechToken.QUICK_MESSAGE_CONFIRM,
                    SpeechArg.Text(labels[face.contact]),
                    SpeechArg.Text(phrases[face.phrase])
                )
            )
            is QuickMessageState.Sending -> emptyList()
            QuickMessageState.Sent -> listOf(SpeechRequest(SpeechToken.MESSAGE_SENT))
            is QuickMessageState.NotSent -> listOf(SpeechRequest(SpeechToken.QUICK_MESSAGE_NOT_SENT))
            is QuickMessageState.Unconfirmed ->
                listOf(SpeechRequest(SpeechToken.QUICK_MESSAGE_UNCONFIRMED))
        }
    }

    override suspend fun work(): NavigationAction = coroutineScope {
        val finished = CompletableDeferred<Unit>()
        val runner = launch {
            _state.collectLatest { face ->
                when (face) {
                    is QuickMessageState.Sending ->
                        if (face.tryStart()) {
                            send(face)
                        } else {
                            // Mounted again over a send that was cut off: it may have gone out.
                            _state.value = QuickMessageState.Unconfirmed(face.contact, face.phrase)
                        }

                    QuickMessageState.Sent -> {
                        delay(sentLinger.value)
                        finished.complete(Unit)
                    }

                    else -> Unit
                }
            }
        }
        finished.await()
        runner.cancel()
        NavigationAction.Reset
    }

    private suspend fun send(face: QuickMessageState.Sending) {
        val result = smsSender.send(
            contacts[face.contact].number,
            phrases[face.phrase],
            tryCommit = { true },
            onDispatchRejected = {}
        )
        Log.d("Quick message finished: %s", result)
        _cues.tryEmit(if (result == SmsSendResult.SENT) Cue.SUCCESS else Cue.FAILURE)
        _state.value = when (result) {
            SmsSendResult.SENT -> QuickMessageState.Sent
            SmsSendResult.UNCERTAIN -> QuickMessageState.Unconfirmed(face.contact, face.phrase)
            SmsSendResult.FAILED -> QuickMessageState.NotSent(face.contact, face.phrase)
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
            index = face.phrase,
            lastIndex = phrases.lastIndex,
            line1 = phrases[face.phrase]
        )

        is QuickMessageState.Confirming -> liveFrame(
            requestId = requestId,
            line = labels[face.contact],
            line2 = phrases[face.phrase],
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

    /**
     * The names, plus the last digits of the number for those that would read the same, or an ordinal
     * when no digits are free. No two are equal, not even once cut to the line: the engine takes two
     * confirmations that render alike for the same one, and so would the rider.
     */
    private fun uniqueLabels(): List<String> {
        val names = contacts.map { fitLine(it.displayName) }
        val digits = contacts.map { it.number.filter(Char::isDigit) }
        val taken = names.toMutableSet()
        return contacts.indices.map { index ->
            val twins = contacts.indices.filter { it != index && names[it] == names[index] }
            if (twins.isEmpty()) return@map names[index]
            val byNumber = (MIN_DIGITS..minOf(digits[index].length, MAX_DIGITS)).asSequence()
                .filter { length -> twins.none { digits[it].takeLast(length) == digits[index].takeLast(length) } }
                .map { " " + digits[index].takeLast(it) }
            val byOrder = generateSequence(1) { it + 1 }.map { " ($it)" }
            (byNumber + byOrder)
                .map { suffix -> fitLine(names[index], TextBudget.LINE.maxBytes - suffix.length) + suffix }
                .first(taken::add)
        }
    }

    private fun fitLine(text: String, maxBytes: Int = TextBudget.LINE.maxBytes): String =
        ProjectionBuffer.truncateUtf8(text, maxBytes).toString(Charsets.UTF_8)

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
        val back = MirrorAction(MirrorActionToken.GO_BACK, FunctionId.BACK, MirrorSlot.LEFT)
        val open = MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY)
        return when (_state.value) {
            is QuickMessageState.ChoosingContact,
            is QuickMessageState.ChoosingPhrase,
            is QuickMessageState.NotSent -> listOf(back, open)
            is QuickMessageState.Confirming ->
                listOf(back, open.copy(token = MirrorActionToken.SEND_MESSAGE))
            is QuickMessageState.Unconfirmed -> listOf(back)
            is QuickMessageState.Sending, QuickMessageState.Sent -> emptyList()
        }
    }

    private fun verticalActions(): List<MirrorAction> {
        val inList = _state.value.let {
            it is QuickMessageState.ChoosingContact || it is QuickMessageState.ChoosingPhrase
        }
        return listOf(
            MirrorAction(
                token = if (inList) MirrorActionToken.CAROUSEL_PREVIOUS else MirrorActionToken.VOLUME_UP,
                functionId = FunctionId.PREVIOUS,
                slot = MirrorSlot.UP,
                aliases = setOf(FunctionId.VOLUME_UP)
            ),
            MirrorAction(
                token = if (inList) MirrorActionToken.CAROUSEL_NEXT else MirrorActionToken.VOLUME_DOWN,
                functionId = FunctionId.NEXT,
                slot = MirrorSlot.DOWN,
                aliases = setOf(FunctionId.VOLUME_DOWN)
            )
        )
    }

    override fun onInput(functionId: FunctionId): NavigationAction {
        when (functionId) {
            FunctionId.BACK -> return onBack()
            FunctionId.MENU -> return NavigationAction.Reset
            FunctionId.SELECT -> return onSelect()
            FunctionId.PREVIOUS, FunctionId.VOLUME_UP -> moveOrRaise(-1)
            FunctionId.NEXT, FunctionId.VOLUME_DOWN -> moveOrRaise(+1)
            FunctionId.VOLUME_MUTE -> volumeSource?.toggleMute()
            else -> Unit
        }
        return NavigationAction.None
    }

    private fun onSelect(): NavigationAction {
        val shown = _state.value
        if (shown is QuickMessageState.Confirming && quickMessages.value != offered) return askAgain(shown.contact)
        _state.value = when (val face = shown) {
            is QuickMessageState.ChoosingContact -> QuickMessageState.ChoosingPhrase(face.contact, 0)
            is QuickMessageState.ChoosingPhrase -> QuickMessageState.Confirming(face.contact, face.phrase)
            is QuickMessageState.Confirming -> QuickMessageState.Sending(face.contact, face.phrase)
            is QuickMessageState.NotSent -> QuickMessageState.Confirming(face.contact, face.phrase)
            is QuickMessageState.Sending,
            QuickMessageState.Sent,
            is QuickMessageState.Unconfirmed -> face
        }
        return NavigationAction.None
    }

    /** The phrases changed under the confirmation: nothing is sent and the rider picks from the new ones. */
    private fun askAgain(contact: Int): NavigationAction {
        offered = quickMessages.value
        if (offered.isEmpty()) return NavigationAction.Pop
        phrases = offered.map { fitLine(it) }
        _state.value = QuickMessageState.ChoosingPhrase(contact, 0)
        return NavigationAction.None
    }

    private fun onBack(): NavigationAction {
        _state.value = when (val face = _state.value) {
            is QuickMessageState.ChoosingContact -> return NavigationAction.Pop
            is QuickMessageState.ChoosingPhrase -> QuickMessageState.ChoosingContact(face.contact)
            is QuickMessageState.Confirming -> QuickMessageState.ChoosingPhrase(face.contact, face.phrase)
            is QuickMessageState.NotSent -> QuickMessageState.ChoosingPhrase(face.contact, face.phrase)
            is QuickMessageState.Unconfirmed -> QuickMessageState.ChoosingPhrase(face.contact, face.phrase)
            is QuickMessageState.Sending, QuickMessageState.Sent -> return NavigationAction.None
        }
        return NavigationAction.None
    }

    private fun moveOrRaise(step: Int) {
        when (val face = _state.value) {
            is QuickMessageState.ChoosingContact ->
                _state.value = face.copy(contact = moved(face.contact, step, contacts.lastIndex))

            is QuickMessageState.ChoosingPhrase ->
                _state.value = face.copy(phrase = moved(face.phrase, step, phrases.lastIndex))

            else -> if (step < 0) volumeSource?.raise() else volumeSource?.lower()
        }
    }

    private fun moved(index: Int, step: Int, lastIndex: Int): Int {
        val target = (index + step).coerceIn(0, lastIndex)
        _cues.tryEmit(if (target == index) Cue.EDGE else Cue.MOVE)
        return target
    }

    private companion object {
        const val MIN_DIGITS = 4
        const val MAX_DIGITS = 15
        val ARROW_TINT = ColorId.PURE_BLACK
    }
}
