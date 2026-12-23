package com.opensab.app.ui.dashboard

import com.opensab.app.R
import com.opensab.app.ui.preview.PreviewMockData
import com.opensab.cluster.mirror.MirrorContent
import com.opensab.cluster.mirror.MirrorDelivery
import com.opensab.cluster.mirror.MirrorPage
import com.opensab.cluster.mirror.MirrorPopUp
import com.opensab.cluster.mirror.MirrorState
import com.opensab.cluster.safety.AlertRunId
import com.opensab.domain.call.CallStatus
import com.opensab.sab.protocol.assignment.ColorId
import com.opensab.sab.session.ConnectionStep
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.projection.PopUpPriority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionPresentationTest {

    private val connected = SabSessionState.Connected(PreviewMockData.sampleVehicle1, PreviewMockData.sampleSession1)

    private fun projecting(
        delivery: MirrorDelivery = MirrorDelivery.Confirmed,
        trail: List<String> = emptyList(),
        content: MirrorContent = MirrorContent.Lines,
        alertRun: AlertRunId? = null,
    ) = MirrorState.Projecting(
        page = MirrorPage("Page", null, emptyList(), ColorId.BLUE, emptyList(), content, alertRun),
        trail = trail,
        delivery = delivery,
    )

    private val deliveries = listOf(
        MirrorDelivery.InFlight, MirrorDelivery.Confirmed, MirrorDelivery.HandoverUnconfirmed,
        MirrorDelivery.Rejected(status = 2, errorPosition = null), MirrorDelivery.TimedOut,
    )

    private val mirrors = listOf(
        MirrorState.Idle,
        MirrorState.ClusterOwnsScreen(),
        MirrorState.ClusterOwnsScreen(handoverPending = true),
        MirrorState.ClusterOwnsScreen(grantOverdue = true),
    ) + deliveries.map { projecting(it) }

    @Test
    fun saysHowToUseTheMenuWhileNothingHasGoneWrong() {
        assertEquals(R.string.riding_dash_screen_body, MirrorState.ClusterOwnsScreen().bodyRes())
        assertEquals(R.string.riding_dash_screen_body, MirrorState.ClusterOwnsScreen(handoverPending = true).bodyRes())
    }

    @Test
    fun suggestsTheDpadOnceAWaitForTheScreenHasRunOut() {
        assertEquals(
            R.string.mirror_state_grant_overdue_body,
            MirrorState.ClusterOwnsScreen(grantOverdue = true).bodyRes()
        )
    }

    /** Asking again after a wait that ran out: the advice was for the previous request. */
    @Test
    fun aNewRequestTakesTheAdviceBack() {
        assertEquals(R.string.mirror_state_refused_body, MirrorState.ClusterOwnsScreen(refused = true).bodyRes())
        assertEquals(R.string.mirror_state_unanswered_body, MirrorState.ClusterOwnsScreen(unanswered = true).bodyRes())
        val askedAgain = MirrorState.ClusterOwnsScreen(handoverPending = true, grantOverdue = true)

        assertEquals(R.string.riding_dash_screen_body, askedAgain.bodyRes())
        assertEquals(R.string.mirror_state_handover_pending, askedAgain.handoverLabelRes())
    }

    @Test
    fun theButtonOffersTheScreenUntilItIsAskedFor() {
        assertEquals(R.string.mirror_state_request_handover, MirrorState.ClusterOwnsScreen().handoverLabelRes())
        assertEquals(
            R.string.mirror_state_request_handover,
            MirrorState.ClusterOwnsScreen(grantOverdue = true).handoverLabelRes()
        )
    }

    /** Only a confirmed frame may look like success, and an unconfirmed handover is not a failure. */
    @Test
    fun eachOfTheFiveDeliveriesSaysWhatItIs() {
        val expected = listOf(
            DeliveryUi(R.string.dashboard_delivery_in_flight, R.string.mirror_delivery_in_flight, DeliveryTone.PENDING),
            DeliveryUi(R.string.dashboard_delivery_confirmed, R.string.mirror_delivery_confirmed, DeliveryTone.SHOWN),
            DeliveryUi(
                R.string.dashboard_delivery_unconfirmed, R.string.mirror_delivery_handover_unconfirmed, DeliveryTone.UNSURE
            ),
            DeliveryUi(R.string.dashboard_delivery_rejected, R.string.mirror_delivery_rejected, DeliveryTone.FAILED),
            DeliveryUi(R.string.dashboard_delivery_timed_out, R.string.mirror_delivery_timed_out, DeliveryTone.FAILED),
        )

        assertEquals(expected, deliveries.map { it.ui() })
    }

    @Test
    fun everyStageOfAConnectionHasItsOwnWords() {
        assertEquals(ConnectionStep.entries.size, ConnectionStep.entries.map { it.labelRes() }.toSet().size)
    }

    /** The mirror can lag behind a link that dropped, and what it kept must not look like an answer. */
    @Test
    fun withoutALinkNothingIsSaidAboutTheLastPage() {
        for (mirror in mirrors) {
            for (session in listOf(SabSessionState.Disconnected, SabSessionState.Error(IllegalStateException()))) {
                assertEquals(
                    SessionStatus(R.string.dashboard_status_disconnected, DeliveryTone.PENDING),
                    sessionStatusOf(session, mirror)
                )
            }
            for (step in ConnectionStep.entries) {
                assertEquals(
                    SessionStatus(step.labelRes(), DeliveryTone.PENDING),
                    sessionStatusOf(SabSessionState.Connecting(step), mirror)
                )
            }
        }
    }

    @Test
    fun aLinkSpeaksOfDeliveriesOnlyWhileAPageIsUp() {
        for (mirror in mirrors) {
            val status = sessionStatusOf(connected, mirror)
            if (mirror is MirrorState.Projecting) {
                assertEquals(mirror.delivery.ui().shortRes, status.textRes)
                assertEquals(mirror.delivery.ui().textRes, status.detail?.textRes)
            } else {
                assertEquals(R.string.dashboard_status_connected, status.textRes)
                assertNull(status.detail)
            }
        }
    }

    @Test
    fun theTrailIsInTheWordsOfTheMenuOrNotAtAll() {
        fun trail(vararg names: String) = sessionStatusOf(connected, projecting(trail = names.toList())).detail?.trail

        assertEquals(
            listOf(R.string.mirror_action_open_root_menu, R.string.cluster_header_music),
            trail("RootMenu", "MusicPage")
        )
        assertEquals(
            "Steps with the same name are one",
            listOf(R.string.mirror_action_open_root_menu, R.string.cluster_header_phone),
            trail("RootMenu", "CallMenu", "CallPage")
        )
        assertEquals("No name of the engine is shown", emptyList<Int>(), trail("RootMenu", "SomethingNew"))
        assertEquals("One step is not a way", emptyList<Int>(), trail("RootMenu"))
    }

    @Test
    fun onlyWhatCannotWaitInterrupts() {
        fun popUp(priority: PopUpPriority) = projecting().copy(popUp = MirrorPopUp("p", "Hi", priority, emptyList()))
        fun call(status: CallStatus) = projecting(content = MirrorContent.Call("Alice", "1", status))

        assertTrue(projecting(alertRun = AlertRunId("a")).isInterruption)
        assertTrue(popUp(PopUpPriority.INCOMING_CALL).isInterruption)
        assertTrue(call(CallStatus.RINGING).isInterruption)
        assertTrue(call(CallStatus.ACTIVE).isInterruption)
        assertFalse(call(CallStatus.DISCONNECTED).isInterruption)
        assertFalse(popUp(PopUpPriority.SYSTEM_NOTIFICATION).isInterruption)
        for (mirror in mirrors) assertFalse(mirror.isInterruption)
    }
}
