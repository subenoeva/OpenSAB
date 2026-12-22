package com.opensab.cluster

import com.opensab.domain.ride.RideRecorder
import com.opensab.domain.ride.RideSessionInfo
import com.opensab.cluster.indicators.IndicatorTranslator
import com.opensab.domain.music.MusicManager
import com.opensab.domain.music.shouldAutoPause
import com.opensab.logging.DeviceAlias
import com.opensab.logging.Log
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
 */
class AutoResumeMusicParticipant(
    private val musicManager: MusicManager,
    private val enabled: suspend () -> Boolean
) : SessionParticipant {
    override val name: String = "auto-resume"

    override fun onSessionStarted(session: SabSession) {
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
 */
class AutoPauseMusicParticipant(
    private val musicManager: MusicManager,
    private val enabled: Flow<Boolean>,
) : SessionParticipant {
    override val name: String = "auto-pause"

    @Volatile
    private var armed: Boolean = false

    override fun onSessionStarted(session: SabSession) {
        armed = false
        session.scope.launch {
            enabled.collect { armed = it }
        }
    }

    override fun onSessionClosing(session: SabSession) {
        if (shouldAutoPause(armed, musicManager.currentState.value.status)) {
            Log.i("Auto-pausing playback on disconnect")
            musicManager.pause()
        }
        armed = false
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
