package com.opensab.cluster

import com.opensab.cluster.mirror.ProjectionMirror
import com.opensab.logging.Log
import com.opensab.sab.protocol.projection.RequestIdGenerator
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
}

class DefaultClusterHandoverCoordinator(
    private val liveLinkHolder: LiveSessionLinkHolder,
    private val inputDispatcher: InputDispatcher,
    private val requestIdGenerator: RequestIdGenerator,
    private val sabModeWatchdog: SabModeWatchdog,
    private val projectionMirror: ProjectionMirror
) : ClusterHandoverCoordinator {

    private val latest = AtomicReference<Any?>()

    override suspend fun requestClusterHandover(): Result<Unit> {
        val link = liveLinkHolder.current
        if (link == null) {
            Log.w("Cannot request the cluster screen with no live session")
            return Result.failure(IllegalStateException("No active session to request the screen from"))
        }
        val session = link.session
        val transport = link.transport

        if (session.isClosed || session.connected == null) {
            Log.w("Cannot request handover on a closed or incomplete session")
            return Result.failure(IllegalStateException("Session is closed or not connected"))
        }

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
}
