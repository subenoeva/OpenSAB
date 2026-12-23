package com.opensab.cluster.safety

import com.opensab.cluster.text.ClusterTextResolver
import com.opensab.cluster.text.ClusterToken
import com.opensab.cluster.text.ReadyClusterText
import com.opensab.cluster.text.englishClusterText
import com.opensab.domain.audio.NoCuePlayer
import com.opensab.domain.message.SmsSender
import com.opensab.domain.safety.CrashAlertSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class CrashCountdownPageTextTest {

    private fun lines(copy: ClusterTextResolver, state: CrashAlertState): List<String?> {
        val controller = CrashAlertController(
            alertScope = CoroutineScope(Job()),
            smsSender = object : SmsSender {
                override suspend fun send(recipientNumber: String, text: String) = error("nothing is sent here")
            },
            cuePlayer = NoCuePlayer,
            currentSettings = { CrashAlertSettings() },
            clockMillis = { 0L },
        )
        val frame = CrashCountdownPageProvider(controller, ReadyClusterText(copy, CoroutineScope(Dispatchers.Unconfined))).frameOf(1, state)
        return listOf(frame.headerText, frame.contentTextLine1, frame.contentTextLine2)
    }

    /** Whatever the alert is doing, with the token of each of its words. */
    private val states = mapOf(
        CrashAlertState.Countdown(12, isSimulation = false) to listOf("SOS", ClusterToken.CRASH_DETECTED, ClusterToken.CRASH_CANCEL to " 12 s"),
        CrashAlertState.SosSending to listOf("SOS", ClusterToken.CRASH_SENDING, ""),
        CrashAlertState.SosSent(isSimulation = false) to listOf("SOS", ClusterToken.CRASH_SENT, "OK"),
        CrashAlertState.SosSent(isSimulation = true) to listOf("SOS", ClusterToken.CRASH_SENT, ClusterToken.CRASH_TEST),
        CrashAlertState.SosFailed to listOf("SOS", ClusterToken.CRASH_FAILED, ""),
        CrashAlertState.SosRetryPending to listOf("SOS", ClusterToken.CRASH_FAILED, ClusterToken.CRASH_RETRYING),
        CrashAlertState.SosUnconfirmed to listOf("SOS", ClusterToken.CRASH_UNCONFIRMED, ""),
        CrashAlertState.Idle to listOf("SOS", ClusterToken.CRASH_DETECTED, ""),
    )

    private fun List<Any>.written(say: (ClusterToken) -> String) = map {
        when (it) {
            is ClusterToken -> say(it)
            is Pair<*, *> -> say(it.first as ClusterToken) + it.second
            else -> it
        }
    }

    @Test
    fun `every word of the alert comes from the language of the rider`() {
        for ((state, expected) in states) {
            val written = expected.written { "[$it]" }
            assertEquals("$state", written, lines({ "[$it]" }, state))
        }
    }

    @Test
    fun `an alert without its words goes up all the same, in English`() {
        for (broken in listOf(
            ClusterTextResolver { throw IllegalStateException("no such string") },
            ClusterTextResolver { throw IOException("unreadable") },
            ClusterTextResolver { throw LinkageError("broken") },
            ClusterTextResolver { " " },
        )) {
            for ((state, expected) in states) {
                val written = expected.written(englishClusterText::resolve)
                assertEquals("$state", written, lines(broken, state))
            }
        }
    }
}
