package com.opensab.cluster

import com.opensab.domain.audio.AudioFocus
import com.opensab.domain.audio.AudioFocusKind
import com.opensab.domain.audio.AudioFocusLease
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechSynthesizer
import com.opensab.domain.speech.SpeechTextResolver
import com.opensab.domain.speech.SpeechToken
import com.opensab.logging.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Says a script out loud, one phrase after another, and nothing else.
 *
 * **Single owner of the voice while a page is mounted.** [BaseStateManager] holds the only job that
 * calls this; it cancels that job when the mounted page changes and calls [stop] on its own `stop()`.
 * Nobody else may call [SpeechSynthesizer.speak] while a page is up, or one speaker would have two
 * owners.
 *
 * **Single owner of the ducking, too.** One lease covers the whole script, not one per phrase, and
 * it outlives the script by [releaseDebounce]: the carousel says one phrase per move, and asking
 * for the focus and giving it back on each would make the music pump under a fast scroll. A script
 * that starts inside the window keeps the lease it finds.
 *
 * **The information first and the help after.** In [VoiceVerbosity.ADVANCED] the whole script is
 * followed by what the buttons do, as utterances of their own, so [skipHelp] can cut them without
 * touching the information: turning the volume up must not silence the message being read.
 *
 * With [readMenusAloud] false a script that names a menu entry is not said at all, at any level.
 *
 * With [inCall] true nothing is said and the lease goes back at once: over SCO the helmet
 * microphone would carry the narration into the conversation. A ringing call does not count.
 *
 * **No phrase waits for ever.** The engine may take one and never answer, so each has a limit to
 * start and, from then on, another to end that grows with its length. Past it the phrase is cut,
 * counts as not heard, and the script goes on.
 *
 * **The help is true while it sounds.** [pageChanged] cuts help that stopped being true, and the new
 * one is said once the page has settled.
 *
 * **One phrase, one language.** The words and the voice of each come from the same [SpeechTextResolver.now],
 * so a language chosen halfway is heard from the next phrase on.
 *
 * Nothing here catches anything. A cancelled utterance is the rider pressing BACK, and the
 * `CancellationException` has to reach the job that launched it.
 *
 * @param sessionScope where the deferred release runs, owned by the graph. It must outlive any one
 *   script, because the release is scheduled from the `finally` of a script being cancelled.
 */
class PageVoice(
    private val resolver: SpeechTextResolver,
    private val synthesizer: SpeechSynthesizer,
    private val audioFocus: AudioFocus,
    private val verbosity: () -> VoiceVerbosity,
    val inCall: Flow<Boolean>,
    private val releaseDebounce: Duration = RELEASE_DEBOUNCE,
    private val readMenusAloud: () -> Boolean = { true },
    private val sessionScope: CoroutineScope
) {
    /** Guards the lease and its release timer; nothing reads or writes them outside it. */
    private val leaseMutex = Mutex()
    private var activeLease: AudioFocusLease? = null
    private var releaseJob: Job? = null

    /** Only the latest script may release the shared lease. */
    private var generation = 0L

    /** The help of a script, waiting for its turn or being said. */
    private class Help(val job: Job, val onHeard: () -> Unit) {
        /** Whether some phrase of it was already said whole. */
        @Volatile
        var said = false

        /** The start of the phrase the engine has now. Each phrase has its own, so no other can complete it. */
        @Volatile
        var phrase: CompletableDeferred<Unit>? = null

        val sounded: Boolean get() = said || phrase?.isCompleted == true
    }

    @Volatile
    private var help: Help? = null

    /** Moves whenever the page may have something else to say. A state, so no change is missed. */
    private val pageChanges = MutableStateFlow(0L)

    /** What the page shows has changed: help that is no longer true must not go on. */
    fun pageChanged() = pageChanges.update { it + 1 }

    /**
     * Suspends until the whole script has been said, or until the caller is cancelled.
     *
     * @param withHelp false when the rider has already been told what the buttons do here.
     * @param helpNow brings the help of a request up to date, when it is said and on [pageChanged].
     * @param onHelpHeard called when the help was said whole, or when the rider pressed something
     *   while it was being said. Not when it never started, the engine refusing it included, nor
     *   when a call or the page cut it, nor when the script had none.
     */
    suspend fun say(
        script: List<SpeechRequest>,
        withHelp: Boolean = true,
        helpNow: (SpeechRequest) -> SpeechRequest = { it },
        onHelpHeard: () -> Unit = {}
    ) {
        val currentVerbosity = verbosity()
        if (currentVerbosity == VoiceVerbosity.NONE) return
        // The help of a menu goes with it: alone, nobody would know what it is talking about.
        if (script.any { it.isMenuEntry } && !readMenusAloud()) return
        val helping = withHelp && currentVerbosity == VoiceVerbosity.ADVANCED
        // Before asking for the focus: a script that is only help must not duck the music for nothing.
        if (script.none { helping || it.token != SpeechToken.HELP_ONLY }) return

        if (inCall.first()) {
            withContext(NonCancellable) { leaseMutex.withLock { releaseNow() } }
            return
        }

        var leaseGeneration = takeLease()

        var interrupted = false
        var ownHelp: Help? = null
        try {
            coroutineScope {
                val helpJob = launch(start = CoroutineStart.LAZY) {
                    val own = ownHelp ?: return@launch
                    var missed = false
                    for (request in script) {
                        if (inCall.first()) {
                            interrupted = true
                            return@launch
                        }
                        // Fixed while a phrase lasts, so another language never cuts it: only what it says does.
                        var words = resolver.now()
                        var text = words.help(helpNow(request))
                        var settle = SETTLE
                        while (!text.isNullOrBlank()) {
                            val said = sayWhileTrue(text, words.locale, own) { words.help(helpNow(request)) }
                            if (said != null) {
                                if (said) own.said = true else missed = true
                                break
                            }
                            // Not worth ducking the music for a page that takes its time to settle.
                            leaseMutex.withLock {
                                if (generation == leaseGeneration) scheduleRelease(leaseGeneration)
                            }
                            settled(settle) { words.help(helpNow(request)) }
                            words = resolver.now()
                            text = words.help(helpNow(request))
                            settle *= 2 // so a page that never quite settles is not a string of false starts
                            leaseGeneration = takeLease()
                        }
                    }
                    if (own.said && !missed) onHelpHeard()
                }
                ownHelp = Help(helpJob, onHelpHeard)
                help = ownHelp
                val speech = launch(start = CoroutineStart.LAZY) {
                    for (request in script) {
                        if (inCall.first()) {
                            interrupted = true
                            break
                        }
                        val words = resolver.now()
                        val text = words.resolve(request)
                        if (text.isNotBlank()) utter(text, request.locale ?: words.locale)
                    }
                    if (helping && !interrupted) helpJob.join()
                }
                val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                    if (inCall.firstOrNull { it } == true) {
                        interrupted = true
                        speech.cancel()
                    }
                }
                speech.join()
                helpJob.cancel()
                watcher.cancel()
            }
        } finally {
            if (help === ownHelp) help = null
            // Runs on cancellation too, which is the common path: every move of the cursor cancels
            // the script before. `NonCancellable` so the release is still scheduled while this
            // coroutine is being torn down; the `CancellationException` leaves untouched.
            withContext(NonCancellable) {
                leaseMutex.withLock {
                    if (generation == leaseGeneration) {
                        if (interrupted || inCall.first()) releaseNow() else scheduleRelease(leaseGeneration)
                    }
                }
            }
        }
    }

    /** Says [text] within its limits. True when it was heard whole. */
    private suspend fun utter(
        text: String,
        locale: Locale?,
        started: CompletableDeferred<Unit> = CompletableDeferred()
    ): Boolean {
        var whole = false
        coroutineScope {
            val voice = launch {
                whole = synthesizer.speak(text, locale) { started.complete(Unit) } && started.isCompleted
            }
            val limit = launch {
                if (withTimeoutOrNull(START_LIMIT) { started.await() } != null) {
                    delay(END_MARGIN + END_PER_CHARACTER * text.length)
                }
                Log.w("The engine did not answer in time, letting a phrase go (started=%s)", started.isCompleted)
                voice.cancel()
            }
            voice.join()
            limit.cancel()
        }
        return whole
    }

    /** Like [utter], but null when [textNow] stopped being [text] and the phrase was cut for it. */
    private suspend fun sayWhileTrue(text: String, locale: Locale?, own: Help, textNow: () -> String?): Boolean? {
        var said: Boolean? = null
        val started = CompletableDeferred<Unit>()
        own.phrase = started
        coroutineScope {
            val voice = launch { said = utter(text, locale, started) }
            val watcher = launch {
                pageChanges.first { textNow() != text }
                voice.cancel()
            }
            voice.join()
            watcher.cancel()
        }
        own.phrase = null
        return said
    }

    /** Waits until [textNow] has said the same for [quiet]. */
    private suspend fun settled(quiet: Duration, textNow: () -> String?) {
        while (true) {
            val text = textNow()
            withTimeoutOrNull(quiet) { pageChanges.first { textNow() != text } } ?: return
        }
    }

    /** The rider pressed something: whatever help is pending or being said is no longer needed. */
    fun skipHelp() {
        val skipped = help ?: return
        help = null
        if (skipped.sounded) skipped.onHeard()
        skipped.job.cancel()
    }

    /**
     * Gives the lease back now and cancels any pending release. Called by the engine's `stop()`,
     * which is not suspending: undispatched, so an uncontended lock releases before this returns.
     */
    fun stop() {
        sessionScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                leaseMutex.withLock {
                    releaseNow()
                }
            }
        }
    }

    /** The lease for the latest script, new or kept from the one before. */
    private suspend fun takeLease(): Long = leaseMutex.withLock {
        releaseJob?.cancel()
        releaseJob = null
        if (activeLease == null) {
            activeLease = audioFocus.request(AudioFocusKind.TRANSIENT_MAY_DUCK)
        }
        ++generation
    }

    /** Caller holds [leaseMutex]. */
    private fun scheduleRelease(leaseGeneration: Long) {
        releaseJob?.cancel()
        releaseJob = sessionScope.launch {
            delay(releaseDebounce)
            leaseMutex.withLock {
                if (isActive && generation == leaseGeneration) {
                    activeLease?.abandon()
                    activeLease = null
                }
            }
        }
    }

    /** Caller holds [leaseMutex]. */
    private fun releaseNow() {
        generation++
        releaseJob?.cancel()
        releaseJob = null
        activeLease?.abandon()
        activeLease = null
    }

    private companion object {
        val RELEASE_DEBOUNCE: Duration = 500.milliseconds

        /** Shorter than the debounce, so a single change does not make the music pump. */
        val SETTLE: Duration = 400.milliseconds

        /** Covers a cold start of the engine, which takes a second or two. */
        val START_LIMIT: Duration = 8.seconds

        /** Some four times what a normal voice needs, for slow ones and for languages of few characters. */
        val END_PER_CHARACTER: Duration = 300.milliseconds
        val END_MARGIN: Duration = 5.seconds
    }
}
