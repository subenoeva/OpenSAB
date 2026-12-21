package com.opensab.domain.message

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmsPartsVerdictTest {

    @Test
    fun aSinglePartDecidesByItself() {
        assertEquals(SmsSendResult.SENT, SmsPartsVerdict(1).onPart(0, sent = true))
        assertEquals(SmsSendResult.FAILED, SmsPartsVerdict(1).onPart(0, sent = false))
    }

    @Test
    fun itIsOnlyAFailureWhenEveryPartFailed() {
        val verdict = SmsPartsVerdict(2)
        assertNull("The other part may still leave", verdict.onPart(0, sent = false))
        assertEquals(SmsSendResult.FAILED, verdict.onPart(1, sent = false))
    }

    @Test
    fun aMessageThatLeftInPartIsUncertain() {
        val verdict = SmsPartsVerdict(2)
        assertNull(verdict.onPart(1, sent = true))
        assertEquals(SmsSendResult.UNCERTAIN, verdict.onPart(0, sent = false))
    }

    @Test
    fun aRepeatedReportDoesNotCountForAnotherPart() {
        val verdict = SmsPartsVerdict(2)
        assertNull(verdict.onPart(0, sent = true))
        assertNull(verdict.onPart(0, sent = true))
        assertEquals(SmsSendResult.SENT, verdict.onPart(1, sent = true))
    }

    @Test
    fun aSenderThatOnlySaysNoIsNotTrustedAsAFailureOnceCommitted() = runTest {
        val sender = MockSmsSender(nextResult = false)
        assertEquals(SmsSendResult.UNCERTAIN, sender.send("1", "a", tryCommit = { true }, onDispatchRejected = {}))
        assertEquals(1, sender.sendCount)
        assertEquals(SmsSendResult.FAILED, sender.send("1", "a", tryCommit = { false }, onDispatchRejected = {}))
        assertEquals("A refused commitment sends nothing", 1, sender.sendCount)
    }
}
