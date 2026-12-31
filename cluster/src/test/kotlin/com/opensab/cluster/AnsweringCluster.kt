package com.opensab.cluster

import com.opensab.sab.protocol.projection.ProjectionFrame
import com.opensab.sab.protocol.projection.Receipt
import com.opensab.sab.session.projection.ProjectionRejectedException
import com.opensab.sab.session.projection.RecordingScreenProjector
import com.opensab.sab.session.projection.ScreenProjector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A cluster that accepts, rejects or keeps every base frame waiting until told otherwise. */
internal class AnsweringCluster(
    private val recording: RecordingScreenProjector = RecordingScreenProjector()
) : ScreenProjector by recording {

    enum class Answer { ACCEPT, REJECT, NONE_YET }

    var answer = Answer.ACCEPT
    private var waiting = CompletableDeferred<Unit>()

    /** One command at a time, as on the ControlPoint: a page written over a dismissal waits. */
    private val wire = Mutex()

    /** First content line of the last frame accepted: what the rider is reading. */
    var reads: String? = null
        private set

    /** Base frames written, answered or not. */
    var written = 0
        private set

    fun acceptWaiting() {
        answer = Answer.ACCEPT
        acceptOne()
    }

    /** Accepts the frame that is waiting and, unlike [acceptWaiting], keeps the next ones waiting. */
    fun acceptOne() {
        waiting.complete(Unit)
        waiting = CompletableDeferred()
    }

    /** Set to keep the popup up: the dismissal is written and gets no answer until completed. */
    var dismissal: CompletableDeferred<Result<Unit>>? = null
    var dismissals = 0
        private set

    override suspend fun clearPopUp(): Result<Receipt> = wire.withLock {
        dismissals++
        dismissal?.await()?.exceptionOrNull()?.let { Result.failure(it) } ?: recording.clearPopUp()
    }

    override suspend fun updateBaseScreen(frame: ProjectionFrame): Result<Receipt> = wire.withLock {
        written++
        if (answer == Answer.NONE_YET) waiting.await()
        if (answer == Answer.REJECT) return@withLock Result.failure(ProjectionRejectedException(0x0C))
        reads = when (frame) {
            is ProjectionFrame.LiveScreen -> frame.contentTextLine1
            is ProjectionFrame.MenuScreen -> frame.contentTextLine1
            else -> null
        }
        recording.updateBaseScreen(frame)
    }
}
