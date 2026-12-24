package com.opensab.sab.protocol.input

import com.opensab.sab.protocol.assignment.FunctionId

/** The iOS wire contract is exactly one byte. Never interpret a receipt as a mode change. */
object InputDecoder {
    fun decode(payload: ByteArray?): FunctionId? {
        if (payload?.size != 1) return null
        return when (val input = FunctionNotificationParser.parse(payload)) {
            is HandlebarEvent.ButtonPressed -> input.functionId
            is HandlebarEvent.ModeChanged ->
                if (input.mode == DashboardMode.SAB_MODE) FunctionId.MODE_SAB else FunctionId.MODE_HU
            is HandlebarEvent.ItemSelected, null -> null
        }
    }
}
