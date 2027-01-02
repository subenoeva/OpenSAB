package com.opensab.cluster

import com.opensab.cluster.call.DialSeed
import com.opensab.cluster.call.DialState
import com.opensab.cluster.message.MessageComposeState
import com.opensab.cluster.message.MessageContactSelectState
import com.opensab.cluster.message.QuickMessageChoice
import com.opensab.cluster.message.QuickMessageState
import com.opensab.cluster.message.ReplyState
import com.opensab.cluster.mirror.MirrorAction
import com.opensab.cluster.mirror.MirrorActionToken
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorSlot
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.mirror.MirrorStrip
import com.opensab.cluster.nav.NavVoiceState
import com.opensab.domain.call.CallStatus
import com.opensab.domain.contacts.CallTarget
import com.opensab.domain.contacts.PhoneKind
import com.opensab.domain.nav.ManeuverType
import com.opensab.domain.weather.WeatherConditionType
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.protocol.assignment.FunctionId
import com.opensab.sab.session.projection.PopUpContent
import com.opensab.sab.session.projection.PopUpFunction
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

    /** The phone shows more than the cluster, so its twin carries even more of it. */
    @Test
    fun `nothing drawn on the phone prints personal data`() {
        val target = CallTarget(NAME, PHONE, PhoneKind.MOBILE)
        val entry = MirrorItem(NAME, listOf(PHONE), accent = ColorId.BLUE, subject = PHONE to TEXT)
        val contents = listOf(
            MirrorContent.Items(listOf(entry), 0),
            MirrorContent.Music(TEXT, NAME, TEXT, playing = true),
            MirrorContent.Navigation(ManeuverType.TURN_RIGHT, TEXT, TEXT, STREET, TEXT),
            MirrorContent.Weather(STREET, 20, "C", TEXT, WeatherConditionType.CLEAR, emptyList()),
            MirrorContent.Call(NAME, PHONE, CallStatus.ACTIVE),
            MirrorContent.Message(NAME, "App", TEXT)
        )
        val actions = listOf(target, PHONE, TEXT, Triple(PHONE, 1L, TEXT)).map {
            MirrorAction(MirrorActionToken.OPEN, FunctionId.SELECT, MirrorSlot.PRIMARY, subject = it)
        }
        val drawings = contents.map { content ->
            MirrorState.Projecting(
                page = MirrorPage("Page", NAME, listOf(PHONE, TEXT), ColorId.BLUE, actions, content),
                popUp = MirrorPopUp("p", TEXT, PopUpFunction.VOICE_INPUT, actions),
                strip = MirrorStrip(TEXT, PopUpFunction.MESSAGE_PREVIEW)
            )
        }
        val popUp = PopUpContent(TEXT, ColorId.BLUE)
        val strips = listOf(
            popUp, ShownStrip(PopUpFunction.MESSAGE_PREVIEW, popUp), MirrorStrip(TEXT, PopUpFunction.MESSAGE_PREVIEW)
        )

        val printed = (contents + entry + actions + drawings + strips).map { it.toString() }

        assertEquals(emptyList<String>(), printed.filter { line -> SECRETS.any { it in line } })
    }

    private companion object {
        const val NAME = "Laura Costa"
        const val PHONE = "600123456"
        const val TEXT = "Llego tarde a casa"
        const val STREET = "Calle Mayor 1"
        val SECRETS = listOf(NAME, PHONE, TEXT, STREET)
    }
}
