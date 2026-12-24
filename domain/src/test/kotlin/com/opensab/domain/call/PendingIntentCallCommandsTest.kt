package com.opensab.domain.call

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which handle each command routes to.
 *
 * Firing one is the single line the suite cannot reach, and that is exactly why the send is
 * injected: everything up to it is testable, and what is left is one call into the platform that
 * only a run on the motorcycle can close.
 *
 * The handles here are strings because `PendingIntent` is final with no public constructor and
 * there is no mocking library on the test classpath — which is why the class is generic over them.
 */
class PendingIntentCallCommandsTest {

    private val fired = mutableListOf<String>()

    private fun commands(
        answer: String? = ANSWER,
        decline: String? = DECLINE,
        hangUp: String? = HANG_UP,
        screens: Set<String> = emptySet()
    ) = PendingIntentCallCommands(
        answerIntent = answer,
        declineIntent = decline,
        hangUpIntent = hangUp,
        opensScreen = { it in screens },
        send = { fired += it }
    )

    @Test
    fun expiredOrDeniedIntentReportsFailure() {
        for (error in listOf(Exception("expired"), SecurityException())) {
            val commands = PendingIntentCallCommands("answer", "reject", "end") { throw error }
            assertEquals(false, commands.answer())
            assertEquals(false, commands.reject())
            assertEquals(false, commands.disconnect())
        }
    }

    @Test
    fun answerFiresTheAnswerIntent() {
        commands().answer()

        assertEquals(listOf(ANSWER), fired)
    }

    @Test
    fun rejectFiresTheDeclineIntent() {
        commands().reject()

        assertEquals(listOf(DECLINE), fired)
    }

    @Test
    fun disconnectFiresTheHangUpIntent() {
        commands().disconnect()

        assertEquals(listOf(HANG_UP), fired)
    }

    @Test
    fun aMissingIntentReportsFailureAndFiresNothing() {
        val commands = commands(answer = null, decline = null, hangUp = null)

        assertEquals(listOf(false, false, false), listOf(commands.answer(), commands.reject(), commands.disconnect()))
        assertEquals(emptyList<String>(), fired)
    }

    @Test
    fun tellsWhetherAnsweringOpensAScreen() {
        assertEquals(true, commands(screens = setOf(ANSWER)).answerOpensScreen)
        assertEquals(false, commands(screens = setOf(DECLINE)).answerOpensScreen)
        assertEquals(false, commands(answer = null, screens = setOf(ANSWER)).answerOpensScreen)
    }

    private companion object {
        const val ANSWER = "android.answerIntent"
        const val DECLINE = "android.declineIntent"
        const val HANG_UP = "android.hangUpIntent"
    }
}
