package com.opensab.app.ui.dashboard

import com.opensab.app.R
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorItem
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorState
import com.opensab.domain.call.CallStatus
import com.opensab.domain.nav.ManeuverType
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.projection.PopUpPriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class MirrorSummaryTest {

    private val connected = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1)

    private fun projecting(name: String, content: MirrorContent, title: String? = "Alice") = MirrorState.Projecting(
        MirrorPage(name, title, listOf("Alice", PHONE), ColorId.BLUE, emptyList(), content)
    )

    private fun summary(mirror: MirrorState) = mirrorSummaryOf(connected, mirror)

    private fun page(mirror: MirrorState) = summary(mirror) as MirrorSummary.Page

    @Test
    fun withoutALinkThereIsNothingToSum() {
        val music = projecting("MusicPage", MirrorContent.Music("Song", "Band", null, playing = true))
        for (session in listOf(
            SabSessionState.Disconnected,
            SabSessionState.Connecting(ConnectionStep.WAITING_TO_RETRY),
            SabSessionState.Error(IllegalStateException()),
        )) {
            assertNull(mirrorSummaryOf(session, music))
        }
    }

    @Test
    fun aLinkWithNoPageYetIsPreparingAndABusyClusterSaysSo() {
        val busy = MirrorState.ClusterOwnsScreen(grantOverdue = true)

        assertEquals(MirrorSummary.Preparing, summary(MirrorState.Idle))
        assertEquals(MirrorSummary.DashScreen(busy), summary(busy))
    }

    @Test
    fun musicSaysWhatIsPlayingAndNamesTheSectionWhenNothingIs() {
        val playing = page(projecting("MusicPage", MirrorContent.Music("Song", "Band", null, playing = true)))
        val empty = page(projecting("MusicPage", MirrorContent.Music("", "", null, playing = false)))

        assertEquals(SummaryText.Source("Song"), playing.title)
        assertEquals(SummaryText.Source("Band"), playing.detail)
        assertEquals(SummaryText.App(R.string.cluster_header_music), empty.title)
        assertNull(empty.detail)
    }

    @Test
    fun aRouteWithoutADistanceHasNoLooseSeparator() {
        val turn = MirrorContent.Navigation(ManeuverType.entries.first(), "", "Turn left", "High Street", eta = null)

        assertEquals(SummaryText.Source("Turn left"), page(projecting("NavigationPage", turn)).title)
        assertEquals(
            SummaryText.Source("200 m · Turn left"),
            page(projecting("NavigationPage", turn.copy(distance = "200 m"))).title
        )
    }

    /** The phone may be lying on a table: who it is and what they say stays on the motorcycle. */
    @Test
    fun callsMessagesAndNoticesAreNamedByWhatTheyAre() {
        val people = MirrorContent.Items(listOf(MirrorItem("Alice", listOf(PHONE), accent = ColorId.BLUE, subject = 1)), 0)
        val private = CallStatus.entries.map { projecting("CallPage", MirrorContent.Call("Alice", PHONE, it)) } +
            projecting("MessagePage", MirrorContent.Message("Alice", "App", PHONE)) +
            projecting("CallMenu", people) +
            projecting("MessageContactSelectPage", people) +
            projecting("MessageComposePage", MirrorContent.Listening) +
            projecting("CallDialPage", MirrorContent.Busy) +
            PopUpPriority.entries.map {
                projecting("MusicPage", MirrorContent.Lines).copy(popUp = MirrorPopUp("p", "Alice $PHONE", it, emptyList()))
            }

        for (mirror in private) {
            val shown = page(mirror).toString()
            assertFalse(shown, shown.contains("Alice") || shown.contains(PHONE))
        }
    }

    @Test
    fun theMenuSaysWhichEntryIsUnderTheCursor() {
        val entries = MirrorContent.Items(listOf("Music", "Weather").map { MirrorItem(it, accent = ColorId.BLUE, subject = it) }, 1)

        assertEquals(SummaryText.Source("Weather"), page(projecting("RootMenu", entries)).detail)
    }

    private companion object {
        const val PHONE = "600000009"
    }
}
