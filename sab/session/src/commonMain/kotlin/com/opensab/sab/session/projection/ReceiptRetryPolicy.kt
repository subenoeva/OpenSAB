package com.opensab.sab.session.projection

import com.opensab.sab.protocol.projection.CommandId

/** How many times a frame is written while its Receipt does not come. Once, unless said otherwise. */
class ReceiptRetryPolicy(private val attempts: Map<CommandId, Int> = emptyMap()) {

    fun attemptsFor(command: CommandId): Int = attempts[command] ?: 1

    companion object {
        val NONE = ReceiptRetryPolicy()

        /**
         * Pages and popups only. The indicators are written again by their own refresh, and the
         * SAB_MODE requests by whoever is asking for the screen.
         */
        val RESEND_SCREENS = ReceiptRetryPolicy(mapOf(CommandId.MYSTERY_BOX to 3, CommandId.POP_UP to 3))
    }
}
