package com.opensab.sab.session

import com.opensab.sab.protocol.assignment.AssignmentResultParser
import com.opensab.sab.protocol.projection.ReceiptResult

enum class SessionPhase {
    DIAGNOSTIC, AUTHENTICATING, VEHICLE, SUBSCRIBING, ASSIGNING, REQUESTING, WAITING,
    RUNNING, HONDA_MENU, LOST, STOPPED, FAILED
}
enum class OperationKind {
    AUTHENTICATE, READ_PROFILE, SUBSCRIBE_CONTROL, SUBSCRIBE_INPUT, SUBSCRIBE_ASSIGNMENT,
    WRITE_ASSIGNMENT, END_ASSIGNMENT, REQUEST_MODE, WRITE_PAGE, WRITE_POPUP, DISMISS_POPUP
}
enum class ReplyChannel { ASSIGNMENT, CONTROL }
enum class GrantHint { AUTOMATIC, STEERING_PAD, RETRY_AVAILABLE }
enum class SessionError { TRANSPORT, OPERATION_TIMEOUT, WRITE_LIMIT, REJECTED, MISSING_REPLY }
enum class PressResult { INVALID, MODE, IGNORED, BUSY, DELIVERED }

/** Capture with a mirror view. Identity survives neither a page change nor a reconnect. */
class PageConfirmation internal constructor(
    val title: String,
    val cockpit: CockpitSnapshot? = null,
    val popup: String? = null,
    val stand: StandPage? = null,
    val notice: DemoNotice? = null
)

/** An operation is also its completion token. Byte arrays exposed to adapters are copies. */
class SessionOperation internal constructor(val kind: OperationKind, private val packet: ByteArray? = null) {
    val payload: ByteArray? get() = packet?.copyOf()
    internal val channel = when (kind) {
        OperationKind.WRITE_ASSIGNMENT -> ReplyChannel.ASSIGNMENT
        OperationKind.REQUEST_MODE, OperationKind.WRITE_PAGE,
        OperationKind.WRITE_POPUP, OperationKind.DISMISS_POPUP -> ReplyChannel.CONTROL
        else -> null
    }
    internal val id = when (channel) {
        ReplyChannel.ASSIGNMENT -> (packet!![1].unsigned() shl 8) or packet[2].unsigned()
        ReplyChannel.CONTROL -> packet!![1].unsigned()
        null -> 0
    }

    /** Reject mismatched operation, channel and ID before touching the deadline. */
    internal fun match(source: ReplyChannel, data: ByteArray): Answer? {
        if (source != channel || data.firstOrNull() != packet?.firstOrNull()) return null
        return when (source) {
            ReplyChannel.ASSIGNMENT -> {
                val result = try {
                    AssignmentResultParser.parse(data)
                } catch (_: IllegalArgumentException) {
                    return null
                }
                if (id != result.requestId) return null
                Answer(result.status.isAccepted, data[3].unsigned(), result.errorPosition)
            }
            ReplyChannel.CONTROL -> {
                val result = ReceiptResult.decode(data).receipt ?: return null
                if (id != result.requestId) return null
                Answer(result.isSuccess, data[2].unsigned(), result.errorPosition)
            }
        }
    }
}

private fun Byte.unsigned() = toInt() and 0xff
internal class Answer(val accepted: Boolean, val status: Int, val position: Int?)

class SessionFailure internal constructor(
    val reason: SessionError,
    val operation: OperationKind,
    val requestId: Int,
    val status: Int? = null,
    val position: Int? = null
)

/** Schedule once per instance on a monotonic clock. Replaced tokens are inert. */
class SessionTimer internal constructor(val delayMillis: Int)
