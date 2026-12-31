package com.opensab.cluster

import com.opensab.domain.call.CallManager
import com.opensab.domain.ride.RideRecorder
import com.opensab.domain.ride.RideSessionInfo
import com.opensab.cluster.indicators.IndicatorTranslator
import com.opensab.domain.music.MusicManager
import com.opensab.domain.music.PauseHandle
import com.opensab.domain.music.shouldAutoPause
import com.opensab.logging.DeviceAlias
import com.opensab.logging.Log
import com.opensab.sab.session.InterruptionOutcome
import com.opensab.sab.session.SabSession
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.SessionParticipant
import com.opensab.sab.session.coroutines.runCatchingCancellable
import com.opensab.sab.session.input.InputDispatcher
import com.opensab.sab.session.vehicle.VehicleRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** The projection engine, the one participant whose start needs more than the session's scope. */
class EngineParticipant(
    private val engine: BaseStateManager,
    private val input: InputDispatcher
) : SessionParticipant {
    override val name: String = "engine"

    override fun onSessionStarted(session: SabSession) {
        engine.start(input, session.scope)
    }

    override fun onSessionClosing(session: SabSession) {
        engine.stop()
    }
}

/** A phone-side source whose whole lifecycle is `start(scope)` / `stop()`. */
class StartStopParticipant(
    override val name: String,
    private val start: (CoroutineScope) -> Unit,
    private val stop: () -> Unit
) : SessionParticipant {
    override fun onSessionStarted(session: SabSession) {
        start(session.scope)
    }

    override fun onSessionClosing(session: SabSession) {
        stop()
    }
}

/**
 * The calls of the phone. A link that is lost and may come back does not end them: whoever rings goes on
 * being the same call for the session that follows, which shows and asks for nothing twice.
 */
class CallParticipant(private val calls: CallManager) : SessionParticipant {
    override val name: String = "call"

    /** The end of a recovery comes on any thread. */
    private val lock = Any()
    private var detached = false

    override fun onSessionStarted(session: SabSession) = synchronized(lock) {
        if (detached && session.isRecovery) calls.resume(session.scope) else calls.start(session.scope)
        detached = false
    }

    override fun onSessionClosing(session: SabSession) = synchronized(lock) {
        detached = session.recoveryExpected
        if (detached) calls.detach() else calls.stop()
    }

    override fun onInterruption(outcome: InterruptionOutcome): Unit = synchronized(lock) {
        if (outcome != InterruptionOutcome.ENDED || !detached) return
        detached = false
        calls.stop()
    }
}

/**
 * The status bar, lit on the cluster side from what the sources expose. Started after the sources,
 * so each translator reads a state its source has already settled — the live calls the call bus
 * hands a late collector included. No close action: the collectors die with [SabSession.scope]
 * and `ActiveIndicatorsPublisher.forget()` leaves the mask at zero for the next session.
 */
class IndicatorsParticipant(
    private val translators: List<IndicatorTranslator>
) : SessionParticipant {
    override val name: String = "indicators"

    override fun onSessionStarted(session: SabSession) {
        translators.forEach { it.start(session.scope) }
    }

    override fun onSessionClosing(session: SabSession) = Unit
}

/**
 * Saves the motorcycle a session just paired with, so it is offered on the next launch. Only a
 * session the scanner opened has a vehicle worth
 * saving — the receiver only ever reconnects one already known — so this is the one participant
 * that reads [SabSession.origin] before doing anything.
 *
 * Runs on [SabSession.scope] rather than blocking [onSessionStarted]: the write can outlive the
 * screen that triggered it exactly the way the rest of the session does.
 */
class KnownVehicleParticipant(
    private val vehicleRepository: VehicleRepository
) : SessionParticipant {
    override val name: String = "known-vehicle"

    override fun onSessionStarted(session: SabSession) {
        if (session.origin != SessionOrigin.SCANNER) return
        val vehicle = session.connected?.vehicle ?: return
        session.scope.launch {
            runCatchingCancellable { vehicleRepository.saveVehicle(vehicle) }
                .onFailure { Log.e(it, "Could not persist the paired vehicle ${DeviceAlias.of(vehicle.macAddress)}") }
        }
    }

    override fun onSessionClosing(session: SabSession) = Unit
}

/**
 * "Auto-Resume Playback". Started right after the music participant, so the adapter is attached when
 * `play()` arrives. `play()` goes through the same funnel as a handlebar Play: while the headless
 * engine is connecting or buffering a second one is ignored, so opening the music page during this
 * cold start waits for it instead of starting another.
 *
 * Owner of the launched coroutine: the session. It runs on [SabSession.scope] and dies with it, so a
 * session that closes first takes the pending play with it. `status` is read after the suspending
 * settings and favourite reads, so it is the freshest; a stray `play()` on an already PLAYING
 * player is harmless.
 *
 * A session that recovers a lost link starts nothing: [AutoPauseMusicParticipant] resumes what it paused.
 */
class AutoResumeMusicParticipant(
    private val musicManager: MusicManager,
    private val enabled: suspend () -> Boolean
) : SessionParticipant {
    override val name: String = "auto-resume"

    override fun onSessionStarted(session: SabSession) {
        if (session.isRecovery) return
        session.scope.launch {
            if (enabled()) {
                Log.i("Auto-resuming the favourite player on connect")
                musicManager.play()
            }
        }
    }

    override fun onSessionClosing(session: SabSession) = Unit
}

/**
 * "Auto-Pause on Disconnect". Registered right after [AutoResumeMusicParticipant] (which itself
 * sits after the music participant), so on reverse-order closing [onSessionClosing] runs while the
 * media controller is still attached and `pause()` reaches the active player.
 *
 * Owner of the launched collector: the session ([SabSession.scope]). Collecting the live flow
 * lets a mid-ride toggle take effect when that same session closes without suspending during close.
 *
 * A link that is lost and may come back pauses nothing until its grace is over. By then the media
 * controller is detached, so the pause goes through a [PauseHandle] taken when the link was lost, and
 * so does the resume: `play()` could open the favourite app instead of the one that was sounding.
 */
class AutoPauseMusicParticipant(
    private val musicManager: MusicManager,
    private val enabled: Flow<Boolean>,
) : SessionParticipant {
    override val name: String = "auto-pause"

    /** What one interruption did to the music. Each one pauses at most once. */
    private class Cut(val armed: Boolean, var player: PauseHandle?) {
        var settled = false

        /** The player this interruption paused, which is the only one it may resume. */
        var paused: PauseHandle? = null
    }

    @Volatile
    private var armed: Boolean = false

    /** The grace can expire while the lost session is still closing, on another thread. */
    private val lock = Any()
    private var cut: Cut? = null

    override fun onSessionStarted(session: SabSession) {
        if (!session.isRecovery) synchronized(lock) { cut = null }
        armed = false
        session.scope.launch {
            enabled.collect { armed = it }
        }
    }

    override fun onSessionClosing(session: SabSession) {
        synchronized(lock) {
            val interrupted = cut
            when {
                session.recoveryExpected -> beginCutLocked()
                interrupted != null -> settleLocked(interrupted)
                shouldAutoPause(armed, musicManager.currentState.value.status) -> {
                    Log.i("Auto-pausing playback on disconnect")
                    musicManager.pause()
                }
            }
        }
        armed = false
    }

    override fun onInterruption(outcome: InterruptionOutcome) = synchronized(lock) {
        when (outcome) {
            InterruptionOutcome.GRACE_EXPIRED -> settleLocked(beginCutLocked())
            InterruptionOutcome.RESTORED -> {
                cut?.paused?.let {
                    Log.i("Resuming the playback that the lost link paused")
                    it.resume()
                }
                cut = null
            }
            InterruptionOutcome.ENDED -> {
                cut?.let(::settleLocked)
                cut = null
            }
        }
    }

    /** The interruption under way, or a new one. The first player found is the one that was sounding. */
    private fun beginCutLocked(): Cut {
        val current = cut ?: Cut(armed, player = null).also { cut = it }
        if (current.player == null) current.player = musicManager.pauseHandle()
        return current
    }

    private fun settleLocked(current: Cut) {
        if (current.settled) return
        current.settled = true
        val player = current.player ?: musicManager.pauseHandle()
        if (!current.armed || player?.isPlaying() != true) return
        Log.i("Auto-pausing playback: the link has not come back")
        player.pause()
        current.paused = player
    }
}

/**
 * The ride log: every session records the ride while it lives. Started last, so it closes first
 * and the sources are still alive for its last event; the recorder hands its close to the ride
 * store without suspending, as a closing participant must.
 */
class RideParticipant(
    private val recorder: RideRecorder,
    private val retention: suspend () -> Unit,
) : SessionParticipant {
    override val name: String = "ride"

    override fun onSessionStarted(session: SabSession) {
        recorder.start(
            session.scope,
            RideSessionInfo(session.id, session.macAddress, session.connected?.vehicle?.displayName),
        )
        session.scope.launch { retention() }
    }

    override fun onSessionClosing(session: SabSession) {
        recorder.stop(reason = null)
    }
}
