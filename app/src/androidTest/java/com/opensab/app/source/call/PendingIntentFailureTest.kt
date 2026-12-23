package com.opensab.app.source.call

import android.app.PendingIntent
import com.opensab.domain.call.PendingIntentCallCommands
import org.junit.Assert.assertFalse
import org.junit.Test

class PendingIntentFailureTest {
    @Test
    fun canceledPendingIntentReturnsFalse() {
        val commands = PendingIntentCallCommands(null, "decline", null) {
            throw PendingIntent.CanceledException()
        }
        assertFalse(commands.reject())
    }
}
