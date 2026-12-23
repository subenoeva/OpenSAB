package com.opensab.sab.protocol.projection

enum class ReceiptError { LENGTH, COMMAND }

// A malformed packet is an ordinary result at the Swift boundary.
// Preserve the wire byte even when the Android enum normalizes it to UNKNOWN.
class ReceiptResult private constructor(
    val receipt: Receipt?,
    val rawStatus: Int?,
    val error: ReceiptError?
) {
    companion object {
        fun decode(payload: ByteArray): ReceiptResult = try {
            val receipt = ReceiptParser.parse(payload)
            ReceiptResult(receipt, payload[2].toInt() and 0xFF, null)
        } catch (_: IllegalArgumentException) {
            ReceiptResult(null, null, if (payload.size in 3..4) ReceiptError.COMMAND else ReceiptError.LENGTH)
        }
    }
}
