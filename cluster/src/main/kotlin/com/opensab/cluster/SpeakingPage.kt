package com.opensab.cluster

import com.opensab.domain.speech.SpeechHelp
import com.opensab.domain.speech.SpeechRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow

/**
 * A page that says something out loud while it is mounted.
 *
 * The page names the phrases; it does not speak them. The voice has one owner and it is
 * [BaseStateManager], because it is the only thing here that knows the instant a page stops being
 * mounted — and that instant is the whole contract: leaving the page cuts the sentence in half,
 * which is a normal outcome and not a failure.
 *
 * A page has to have nothing to say to skip this interface. Declaring it and emitting nothing is
 * the same as not declaring it, only harder to read.
 *
 * Speaking flows have two distinct semantics:
 *  - State-derived flow: combines active state flows with distinctUntilChanged / sequence numbers
 *    so mounting or repeating the page speaks the active item or header.
 *  - Event-derived flow: emits announcements once on transitions or inputs without replay, so
 *    resuming does not repeat the past action.
 */
interface SpeakingPage : PageProvider {

    /**
     * Scripts this page wants said, one whole utterance list per emission. A new emission replaces
     * whatever is still being said, so a second one is a repeat and never a queue.
     *
     * **Deliberately without replay.** A script already handed over is not handed over again, so
     * coming back from an interruption resumes the page without starting the forecast from the top
     * — which is what `ResumeBehavior.RETAIN` should mean for a voice, and it falls out of the
     * mechanism instead of being remembered by a flag.
     */
    val speech: Flow<List<SpeechRequest>>

    /**
     * [request] with the help that is true now. The help is said after the information, seconds after
     * the script was written, so it is asked for again right before it sounds: a page whose help
     * depends on something that can change without a new script answers here.
     */
    fun helpNow(request: SpeechRequest): SpeechRequest = request

    /** The rider heard the help of [script]. For a page that has to know whether it still owes it. */
    fun onHelpHeard(script: List<SpeechRequest>) = Unit
}

/**
 * The script of each face of a page that has several. `opened` is true when the face has just come
 * up and false when only its cursor moved, which is when repeating how the list works is noise.
 */
internal fun <S : Any> StateFlow<S>.speakFaces(
    script: (face: S, opened: Boolean) -> List<SpeechRequest>
): Flow<List<SpeechRequest>> = flow {
    var previous: S? = null
    collect { face ->
        val opened = previous?.let { it::class != face::class } ?: true
        previous = face
        emit(script(face, opened))
    }
}

/** What to add to the first row of a list that BACK leaves: one row has nowhere to move. */
internal fun listHelp(count: Int): SpeechRequest =
    SpeechRequest.helpOnly(if (count > 1) SpeechHelp.LIST else SpeechHelp.LEAVE)

/** What to add to the first contact of a list, given what BACK does on it. */
internal fun candidatesHelp(count: Int, listensAgainOnBack: Boolean): SpeechRequest =
    if (listensAgainOnBack) {
        SpeechRequest.helpOnly(if (count > 1) SpeechHelp.VOICE_RESULTS else SpeechHelp.VOICE_RESULT)
    } else {
        listHelp(count)
    }
