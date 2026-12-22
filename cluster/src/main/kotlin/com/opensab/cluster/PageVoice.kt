package com.opensab.cluster

import com.opensab.domain.audio.AudioFocus
import com.opensab.domain.audio.AudioFocusKind
import com.opensab.domain.audio.AudioFocusLease
import com.opensab.domain.settings.VoiceVerbosity
import com.opensab.domain.speech.SpeechRequest
import com.opensab.domain.speech.SpeechSynthesizer
import com.opensab.domain.speech.SpeechTextResolver
import com.opensab.domain.speech.SpeechToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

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
 * With [inCall] true nothing is said and the lease goes back at once: over SCO the helmet
 * microphone would carry the narration into the conversation. A ringing call does not count.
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
        @Volatile
        var started = false
    }

    @Volatile
    private var help: Help? = null

    /**
     * Suspends until the whole script has been said, or until the caller is cancelled.
     *
     * @param withHelp false when the rider has already been told what the buttons do here.
     * @param helpNow brings the help of a request up to date, right before it is said.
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
        val helping = withHelp && currentVerbosity == VoiceVerbosity.ADVANCED
        // Before asking for the focus: a script that is only help must not duck the music for nothing.
        if (script.none { helping || it.token != SpeechToken.HELP_ONLY }) return

        if (inCall.first()) {
            withContext(NonCancellable) { leaseMutex.withLock { releaseNow() } }
            return
        }

        val leaseGeneration = leaseMutex.withLock {
            releaseJob?.cancel()
            releaseJob = null
            if (activeLease == null) {
                activeLease = audioFocus.request(AudioFocusKind.TRANSIENT_MAY_DUCK)
            }
            ++generation
        }

        var interrupted = false
        var ownHelp: Help? = null
        try {
            coroutineScope {
                val helpJob = launch(start = CoroutineStart.LAZY) {
                    var refused = false
                    for (request in script) {
                        if (inCall.first()) {
                            interrupted = true
                            return@launch
                        }
                        val text = resolver.help(helpNow(request))
                        if (!text.isNullOrBlank()) {
                            val sounded = AtomicBoolean()
                            synthesizer.speak(text) {
                                sounded.set(true)
                                ownHelp?.started = true
                            }
                            if (!sounded.get()) refused = true
                        }
                    }
                    if (ownHelp?.started == true && !refused) onHelpHeard()
                }
                ownHelp = Help(helpJob, onHelpHeard)
                help = ownHelp
                val speech = launch(start = CoroutineStart.LAZY) {
                    for (request in script) {
                        if (inCall.first()) {
                            interrupted = true
                            break
                        }
                        val text = resolver.resolve(request)
                        if (text.isNotBlank()) synthesizer.speak(text, request.locale)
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

    /** The rider pressed something: whatever help is pending or being said is no longer needed. */
    fun skipHelp() {
        val skipped = help ?: return
        help = null
        if (skipped.started) skipped.onHeard()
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
    }
}
