package com.opensab.cluster

import com.opensab.cluster.call.DialSeed
import com.opensab.cluster.call.DialState
import com.opensab.cluster.message.MessageComposeState
import com.opensab.cluster.message.MessageContactSelectState
import com.opensab.cluster.message.QuickMessageChoice
import com.opensab.cluster.message.QuickMessageState
import com.opensab.cluster.message.ReplyState
import com.opensab.cluster.nav.NavVoiceState
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.PhoneKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** A page state that reaches a log line must not take a name, a number or the rider's words with it. */
class ClusterLogPrivacyTest {

    @Test
    fun `no page state prints personal data`() {
        val target = CallTarget(NAME, PHONE, PhoneKind.MOBILE)
        val choice = QuickMessageChoice(0, 0, listOf(TEXT))
        val states = listOf(
            DialSeed.Favorites(listOf(target)),
            DialState.Confirming(listOf(target), 0),
            DialState.NoMatch(NAME),
            DialState.Placing(target),
            DialState.NotPlaced(target),
            MessageComposeState.Confirming(TEXT),
            MessageComposeState.Choosing(0, listOf(TEXT), MessageComposeState.Confirming(TEXT)),
            MessageComposeState.Sending(TEXT),
            MessageComposeState.NotSent(TEXT),
            MessageContactSelectState.Confirming(listOf(target), 0),
            MessageContactSelectState.NoMatch(NAME),
            choice,
            QuickMessageState.Confirming(choice),
            ReplyState.Confirming(TEXT),
            ReplyState.Choosing(0, listOf(TEXT), ReplyState.Confirming(TEXT)),
            ReplyState.Sending(TEXT),
            ReplyState.NotSent(TEXT),
            NavVoiceState.Confirming(TEXT),
            NavVoiceState.Launching(TEXT),
            NavVoiceState.AmbiguousQuery(TEXT),
            NavVoiceState.UnlockPhone(TEXT)
        ).map { it.toString() }

        assertEquals(emptyList<String>(), states.filter { state -> SECRETS.any { it in state } })
    }

    private companion object {
        const val NAME = "Laura Costa"
        const val PHONE = "600123456"
        const val TEXT = "Llego tarde a casa"
        val SECRETS = listOf(NAME, PHONE, TEXT)
    }
}
