package com.opensab.cluster

import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.logging.Log
import com.opensab.sab.protocol.projection.RequestIdGenerator
import com.opensab.sab.session.LiveSessionLink
import com.opensab.sab.session.LiveSessionLinkHolder
import com.opensab.sab.session.coroutines.runCatchingCancellable
import com.opensab.sab.session.input.InputDispatcher
import com.opensab.sab.session.input.SabModeWatchdog
import com.opensab.sab.session.input.ScreenGrant
import com.opensab.sab.session.projection.ProjectionRejectedException
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicReference

interface ClusterHandoverCoordinator {
    suspend fun requestClusterHandover(): Result<Unit>

    /**
     * Asks for the screen to show the call [callId], once for each and never again. Nobody pressed
     * anything for it, so it tells the rider nothing, whatever comes of it.
     */
    suspend fun requestForCall(callId: Long): Result<Unit> = Result.success(Unit)
}

class DefaultClusterHandoverCoordinator(
    private val liveLinkHolder: LiveSessionLinkHolder,
    private val inputDispatcher: InputDispatcher,
    private val requestIdGenerator: RequestIdGenerator,
    private val sabModeWatchdog: SabModeWatchdog,
    private val projectionMirror: ProjectionMirror
) : ClusterHandoverCoordinator {

    private val latest = AtomicReference<Any?>()

    /** The last calls that asked. They outlive the session: a recovered one must not ask again for the same. */
    private val askedFor = LinkedHashSet<Long>()

    private fun liveLink(): Result<LiveSessionLink> {
        val link = liveLinkHolder.current
        if (link == null) {
            Log.w("Cannot request the cluster screen with no live session")
            return Result.failure(IllegalStateException("No active session to request the screen from"))
        }
        if (link.session.isClosed || link.session.connected == null) {
            Log.w("Cannot request handover on a closed or incomplete session")
            return Result.failure(IllegalStateException("Session is closed or not connected"))
        }
        return Result.success(link)
    }

    override suspend fun requestForCall(callId: Long): Result<Unit> {
        val link = liveLink().getOrElse { return Result.failure(it) }
        val isPending = (projectionMirror.state.value as? MirrorState.ClusterOwnsScreen)?.handoverPending == true
        if (isPending || inputDispatcher.screenGrant.value != ScreenGrant.NONE || !isFirstFor(callId)) {
            return Result.success(Unit)
        }
        val session = link.session
        val attempt = session.scope.async {
            Log.i("Asking for the cluster screen for a call")
            runCatchingCancellable {
                inputDispatcher.requestSabMode(link.transport, requestIdGenerator.nextId()).getOrThrow()
            }.onSuccess { watchQuietly(link) }
                .onFailure { Log.w(it, "The cluster did not take the request made for a call") }
        }
        return try {
            attempt.await()
        } finally {
            attempt.cancel()
        }
    }

    /** Only for the log. Whoever is waiting already has a verdict to give, and keeps its turn. */
    private fun watchQuietly(link: LiveSessionLink) {
        val before = link.watchdogJob.get()
        if (before?.isActive == true) return
        val job = sabModeWatchdog.start(
            inputDispatcher.currentMode,
            link.session.scope,
            hasGranted = { inputDispatcher.screenGrant.value != ScreenGrant.NONE }
        ) {}
        if (!link.watchdogJob.compareAndSet(before, job)) job.cancel()
    }

    private fun isFirstFor(callId: Long): Boolean = synchronized(askedFor) {
        askedFor.add(callId).also { if (askedFor.size > REMEMBERED_CALLS) askedFor.remove(askedFor.first()) }
    }

    override suspend fun requestClusterHandover(): Result<Unit> {
        val link = liveLink().getOrElse { return Result.failure(it) }
        val session = link.session
        val transport = link.transport

        val attempt = session.scope.async {
            check(liveLinkHolder.current === link && !session.isClosed) { "Session replaced" }
            val token = Any()
            latest.set(token)
            fun current() = latest.get() === token && liveLinkHolder.current === link &&
                !session.isClosed && inputDispatcher.screenGrant.value == ScreenGrant.NONE

            link.watchdogJob.getAndSet(null)?.cancel()
            projectionMirror.markHandoverRequested()
            session.onCloseOnce("handover-cleanup") {
                if (liveLinkHolder.current === link) projectionMirror.clearPendingHandover()
            }
            var watching = false
            var failure: Throwable? = null
            try {
                val requested = runCatchingCancellable {
                    inputDispatcher.requestSabMode(transport, requestIdGenerator.nextId()).getOrThrow()
                }.onFailure { Log.w(it, "REQUEST_SAB_MODE write did not succeed") }
                ensureActive()
                failure = requested.exceptionOrNull()
                if (requested.isSuccess && current()) {
                    val job = sabModeWatchdog.start(inputDispatcher.currentMode, session.scope) {
                        if (current()) projectionMirror.publishGrantOverdue()
                    }
                    link.watchdogJob.set(job)
                    watching = true
                }
                requested
            } finally {
                if (!watching && current()) {
                    when (failure) {
                        null -> projectionMirror.clearPendingHandover()
                        is ProjectionRejectedException -> projectionMirror.publishHandoverDenied()
                        else -> projectionMirror.publishHandoverUnanswered()
                    }
                }
            }
        }
        return try {
            attempt.await()
        } finally {
            attempt.cancel()
        }
    }

    private companion object {
        const val REMEMBERED_CALLS = 16
    }
}
